extends CanvasLayer
## Меню: главное, создание игры с ботами, поиск игр в сети, графика, пауза.

var main
var root: Control
var bg: ColorRect
var panels := {}
var status_lbl: Label
var name_edit: LineEdit
var bots_box: VBoxContainer
var games_box: VBoxContainer
var ip_edit: LineEdit
var _gfx_back := "main"
var _gfx_widgets := {}
var _in_game := false
var shade: TextureRect
var ip_lbl: Label
var ip_btn: Button
var _ip_shown := false
const ACCENT := Color(0.91, 0.45, 0.17)
const VERSION := "0.1.4"


func _ready() -> void:
	layer = 10
	root = Control.new()
	root.set_anchors_preset(Control.PRESET_FULL_RECT)
	root.theme = _make_theme()
	add_child(root)
	bg = ColorRect.new()
	bg.color = Color(0.03, 0.04, 0.05, 0.0)
	bg.set_anchors_preset(Control.PRESET_FULL_RECT)
	bg.mouse_filter = Control.MOUSE_FILTER_IGNORE
	root.add_child(bg)
	# затемнение слева, как в мобильных выживачах: сцена видна справа
	shade = TextureRect.new()
	var gt := GradientTexture2D.new()
	var gr := Gradient.new()
	gr.set_color(0, Color(0.02, 0.03, 0.04, 0.92))
	gr.set_color(1, Color(0.02, 0.03, 0.04, 0.0))
	gr.add_point(0.45, Color(0.02, 0.03, 0.04, 0.7))
	gt.gradient = gr
	gt.fill_to = Vector2(1, 0)
	shade.texture = gt
	shade.stretch_mode = TextureRect.STRETCH_SCALE
	shade.set_anchors_preset(Control.PRESET_FULL_RECT)
	shade.mouse_filter = Control.MOUSE_FILTER_IGNORE
	root.add_child(shade)

	_build_main()
	_build_host()
	_build_join()
	_build_gfx()
	_build_pause()
	status_lbl = Label.new()
	status_lbl.set_anchors_preset(Control.PRESET_CENTER_BOTTOM)
	status_lbl.position = Vector2(-400, -70)
	status_lbl.size = Vector2(800, 50)
	status_lbl.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	status_lbl.add_theme_color_override("font_color", Color(1, 0.8, 0.5))
	root.add_child(status_lbl)
	Net.games_changed.connect(_refresh_games)
	show_main()


# ---------------------------------------------------------------- построение

func _sb(col: Color, radius := 6, border := Color(0, 0, 0, 0), bw := 0, left := 0) -> StyleBoxFlat:
	var b := StyleBoxFlat.new()
	b.bg_color = col
	b.set_corner_radius_all(radius)
	b.border_color = border
	b.set_border_width_all(bw)
	if left > 0:
		b.border_width_left = left
	b.content_margin_left = 22
	b.content_margin_right = 18
	b.content_margin_top = 8
	b.content_margin_bottom = 8
	return b


func _make_theme() -> Theme:
	var th := Theme.new()
	th.default_font_size = 26
	var normal := _sb(Color(0.07, 0.08, 0.09, 0.85), 4, Color(1, 1, 1, 0.08), 1, 5)
	normal.border_color = Color(1, 1, 1, 0.12)
	var hover := _sb(Color(0.13, 0.14, 0.15, 0.9), 4, ACCENT, 1, 5)
	var pressed := _sb(ACCENT.darkened(0.25), 4, ACCENT, 1, 5)
	var disabled := _sb(Color(0.07, 0.08, 0.09, 0.5), 4)
	for t in ["Button", "OptionButton", "CheckButton"]:
		th.set_stylebox("normal", t, normal)
		th.set_stylebox("hover", t, hover)
		th.set_stylebox("pressed", t, pressed)
		th.set_stylebox("hover_pressed", t, pressed)
		th.set_stylebox("disabled", t, disabled)
		th.set_stylebox("focus", t, StyleBoxEmpty.new())
		th.set_color("font_color", t, Color(0.93, 0.92, 0.9))
		th.set_color("font_hover_color", t, Color(1, 1, 1))
		th.set_color("font_pressed_color", t, Color(1, 1, 1))
		th.set_color("font_disabled_color", t, Color(1, 1, 1, 0.35))
	th.set_constant("h_separation", "Button", 12)
	var le := _sb(Color(0.03, 0.04, 0.05, 0.9), 4, Color(1, 1, 1, 0.18), 1)
	th.set_stylebox("normal", "LineEdit", le)
	th.set_stylebox("focus", "LineEdit", _sb(Color(0.03, 0.04, 0.05, 0.95), 4, ACCENT, 2))
	th.set_stylebox("panel", "PanelContainer", _sb(Color(0.04, 0.05, 0.06, 0.82), 6, Color(1, 1, 1, 0.08), 1))
	var sl := StyleBoxFlat.new()
	sl.bg_color = Color(1, 1, 1, 0.15)
	sl.set_corner_radius_all(3)
	sl.content_margin_top = 3
	sl.content_margin_bottom = 3
	th.set_stylebox("slider", "HSlider", sl)
	var ga := sl.duplicate()
	ga.bg_color = ACCENT
	th.set_stylebox("grabber_area", "HSlider", ga)
	th.set_stylebox("grabber_area_highlight", "HSlider", ga)
	th.set_color("font_color", "Label", Color(0.92, 0.91, 0.88))
	th.set_stylebox("panel", "PopupMenu", _sb(Color(0.06, 0.07, 0.08, 0.98), 4, Color(1, 1, 1, 0.12), 1))
	return th


func _panel(id: String, title: String) -> VBoxContainer:
	var sc := ScrollContainer.new()
	sc.anchor_bottom = 1.0
	sc.offset_left = 50
	sc.offset_top = 30
	sc.offset_right = 730
	sc.offset_bottom = -30
	sc.horizontal_scroll_mode = ScrollContainer.SCROLL_MODE_DISABLED
	root.add_child(sc)
	var card := PanelContainer.new()
	card.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	sc.add_child(card)
	var v := VBoxContainer.new()
	v.add_theme_constant_override("separation", 12)
	card.add_child(v)
	var t := Label.new()
	t.text = title.to_upper()
	t.add_theme_font_size_override("font_size", 36)
	t.add_theme_color_override("font_color", ACCENT)
	v.add_child(t)
	var line := ColorRect.new()
	line.color = Color(1, 1, 1, 0.12)
	line.custom_minimum_size = Vector2(0, 2)
	v.add_child(line)
	panels[id] = sc
	return v


func _btn(parent: Node, text: String, cb: Callable) -> Button:
	var b := Button.new()
	b.text = text
	b.custom_minimum_size = Vector2(0, 68)
	b.pressed.connect(cb)
	parent.add_child(b)
	return b


func _build_main() -> void:
	var page := Control.new()
	page.set_anchors_preset(Control.PRESET_FULL_RECT)
	page.mouse_filter = Control.MOUSE_FILTER_IGNORE
	root.add_child(page)
	panels["main"] = page

	var left := VBoxContainer.new()
	left.position = Vector2(60, 40)
	left.custom_minimum_size = Vector2(440, 0)
	left.add_theme_constant_override("separation", 12)
	page.add_child(left)
	var logo := Label.new()
	logo.text = "НЕДОРАСТ"
	logo.add_theme_font_size_override("font_size", 76)
	logo.add_theme_color_override("font_color", Color(0.97, 0.95, 0.9))
	logo.add_theme_color_override("font_outline_color", Color(0, 0, 0, 0.6))
	logo.add_theme_constant_override("outline_size", 10)
	left.add_child(logo)
	var sub := Label.new()
	sub.text = "ВЫЖИВАНИЕ НА ОСТРОВЕ · LAN"
	sub.add_theme_font_size_override("font_size", 20)
	sub.add_theme_color_override("font_color", ACCENT)
	left.add_child(sub)
	var gap := Control.new()
	gap.custom_minimum_size = Vector2(0, 26)
	left.add_child(gap)

	var play := _btn(left, "ИГРАТЬ", func(): _show("host"))
	play.custom_minimum_size = Vector2(0, 88)
	play.add_theme_font_size_override("font_size", 36)
	play.add_theme_stylebox_override("normal", _sb(ACCENT, 4))
	play.add_theme_stylebox_override("hover", _sb(ACCENT.lightened(0.1), 4))
	play.add_theme_stylebox_override("pressed", _sb(ACCENT.darkened(0.2), 4))
	play.alignment = HORIZONTAL_ALIGNMENT_LEFT
	for item in [["СЕТЕВАЯ ИГРА", func():
			Net.start_listen()
			_show("join")],
		["НАСТРОЙКИ", func():
			_gfx_back = "main"
			_show("gfx")],
		["ВЫХОД", func(): get_tree().quit()]]:
		var b := _btn(left, item[0], item[1])
		b.alignment = HORIZONTAL_ALIGNMENT_LEFT

	# профиль справа сверху
	var prof := PanelContainer.new()
	prof.set_anchors_preset(Control.PRESET_TOP_RIGHT)
	prof.offset_left = -400
	prof.offset_right = -30
	prof.offset_top = 30
	page.add_child(prof)
	var pv := VBoxContainer.new()
	prof.add_child(pv)
	var pl := Label.new()
	pl.text = "ПРОФИЛЬ"
	pl.add_theme_font_size_override("font_size", 18)
	pl.add_theme_color_override("font_color", ACCENT)
	pv.add_child(pl)
	name_edit = LineEdit.new()
	name_edit.placeholder_text = "Твой ник"
	name_edit.custom_minimum_size = Vector2(0, 58)
	name_edit.max_length = 16
	name_edit.text_changed.connect(func(t):
		Settings.player_name = t
		Settings.save_cfg())
	pv.add_child(name_edit)

	var ver := Label.new()
	ver.text = "v%s · игра по Wi‑Fi с друзьями и ботами" % VERSION
	ver.set_anchors_preset(Control.PRESET_BOTTOM_LEFT)
	ver.offset_left = 60
	ver.offset_top = -52
	ver.add_theme_font_size_override("font_size", 18)
	ver.modulate = Color(1, 1, 1, 0.5)
	page.add_child(ver)


func _build_host() -> void:
	var v := _panel("host", "Новая игра")
	var hl := Label.new()
	hl.text = "Ты хост: друзья в этой Wi‑Fi увидят игру в «Сетевая игра»."
	hl.autowrap_mode = TextServer.AUTOWRAP_WORD
	hl.modulate = Color(1, 1, 1, 0.6)
	v.add_child(hl)
	var hint := Label.new()
	hint.text = "Боты — у каждого своя сложность"
	hint.modulate = Color(1, 1, 1, 0.6)
	v.add_child(hint)
	bots_box = VBoxContainer.new()
	bots_box.add_theme_constant_override("separation", 8)
	v.add_child(bots_box)
	_btn(v, "+ Добавить бота", func():
		if Settings.bots.size() < 12:
			Settings.bots.append({"diff": 3})
			Settings.save_cfg()
			_fill_bots())
	var st := _btn(v, "СТАРТ", func():
		Settings.save_cfg()
		main.start_host(Settings.bots.duplicate(true)))
	st.add_theme_stylebox_override("normal", _sb(ACCENT, 4))
	st.add_theme_stylebox_override("hover", _sb(ACCENT.lightened(0.1), 4))
	_btn(v, "Назад", func(): _show("main"))


func _fill_bots() -> void:
	for c in bots_box.get_children():
		c.queue_free()
	if Settings.bots.is_empty():
		var l := Label.new()
		l.text = "Без ботов"
		bots_box.add_child(l)
	for i in Settings.bots.size():
		var row := HBoxContainer.new()
		var l := Label.new()
		l.text = "Бот %d" % (i + 1)
		l.custom_minimum_size = Vector2(120, 0)
		row.add_child(l)
		var ob := OptionButton.new()
		for d in range(1, 6):
			ob.add_item("%d · %s" % [d, ["", "Новичок", "Лёгкий", "Средний", "Сложный", "Кошмар"][d]])
		ob.selected = clampi(int(Settings.bots[i].diff), 1, 5) - 1
		ob.size_flags_horizontal = Control.SIZE_EXPAND_FILL
		ob.custom_minimum_size = Vector2(0, 60)
		var idx := i
		ob.item_selected.connect(func(sel):
			Settings.bots[idx].diff = sel + 1
			Settings.save_cfg())
		row.add_child(ob)
		var x := Button.new()
		x.text = "✕"
		x.custom_minimum_size = Vector2(64, 60)
		x.pressed.connect(func():
			Settings.bots.remove_at(idx)
			Settings.save_cfg()
			_fill_bots())
		row.add_child(x)
		bots_box.add_child(row)


func _build_join() -> void:
	var v := _panel("join", "Игры в сети")
	games_box = VBoxContainer.new()
	games_box.add_theme_constant_override("separation", 8)
	v.add_child(games_box)
	var l := Label.new()
	l.text = "Или введи IP хоста (он написан у хоста справа сверху):"
	l.autowrap_mode = TextServer.AUTOWRAP_WORD
	l.modulate = Color(1, 1, 1, 0.6)
	v.add_child(l)
	ip_edit = LineEdit.new()
	ip_edit.placeholder_text = "192.168.0.10"
	ip_edit.custom_minimum_size = Vector2(0, 64)
	v.add_child(ip_edit)
	_btn(v, "Подключиться", func(): main.start_join(ip_edit.text))
	_btn(v, "Назад", func():
		Net.stop_listen()
		_show("main"))


func _refresh_games() -> void:
	if games_box == null:
		return
	for c in games_box.get_children():
		c.queue_free()
	if Net.games.is_empty():
		var l := Label.new()
		l.text = "Ищу игры в этой Wi‑Fi сети…"
		games_box.add_child(l)
		return
	for ip in Net.games:
		var g: Dictionary = Net.games[ip]
		var addr: String = ip
		var shown: String = "IP скрыт" if Settings.streamer else ip
		_btn(games_box, "%s — игроков: %d  (%s)" % [g.n, g.p, shown], func(): main.start_join(addr))


func _build_gfx() -> void:
	var v := _panel("gfx", "Настройки")
	var row := HBoxContainer.new()
	var l := Label.new()
	l.text = "Пресет"
	l.custom_minimum_size = Vector2(220, 0)
	row.add_child(l)
	var ob := OptionButton.new()
	for p in Settings.PRESET_ORDER:
		ob.add_item(p)
	ob.add_item("Своя")
	ob.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	ob.custom_minimum_size = Vector2(0, 60)
	ob.item_selected.connect(func(i):
		if i < Settings.PRESET_ORDER.size():
			Settings.set_preset(Settings.PRESET_ORDER[i])
			_sync_gfx())
	row.add_child(ob)
	v.add_child(row)
	_gfx_widgets["preset"] = ob
	_slider(v, "render_scale", "Разрешение 3D", 0.4, 1.0, 0.05, "%d%%", 100.0)
	_slider(v, "view", "Дальность", 40, 220, 10, "%d м", 1.0)
	_slider(v, "grass", "Трава", 0, 12000, 500, "%d", 1.0)
	_slider(v, "fps", "Лимит FPS", 30, 60, 15, "%d", 1.0)
	_slider(v, "sens", "Чувствительность", 0.1, 1.0, 0.05, "%.2f", 1.0)
	var sh := CheckButton.new()
	sh.text = "Тени"
	sh.custom_minimum_size = Vector2(0, 60)
	sh.toggled.connect(func(on):
		if Settings.shadows != on:
			Settings.shadows = on
			_custom())
	v.add_child(sh)
	_gfx_widgets["shadows"] = sh
	var aa := CheckButton.new()
	aa.text = "Сглаживание (MSAA 2x)"
	aa.custom_minimum_size = Vector2(0, 60)
	aa.toggled.connect(func(on):
		var m := 2 if on else 0
		if Settings.msaa != m:
			Settings.msaa = m
			_custom())
	v.add_child(aa)
	_gfx_widgets["msaa"] = aa
	var stm := CheckButton.new()
	stm.text = "Режим стримера (скрывать IP)"
	stm.custom_minimum_size = Vector2(0, 60)
	stm.toggled.connect(func(on):
		Settings.streamer = on
		Settings.save_cfg())
	v.add_child(stm)
	_gfx_widgets["streamer"] = stm
	var tip := Label.new()
	tip.text = "Начни с «Минимум» и поднимай, пока FPS не просядет ниже 30."
	tip.autowrap_mode = TextServer.AUTOWRAP_WORD
	tip.modulate = Color(1, 1, 1, 0.6)
	v.add_child(tip)
	_btn(v, "Назад", func(): _show(_gfx_back))


func _slider(v: Node, key: String, title: String, mn: float, mx: float, step: float, fmt: String, mul: float) -> void:
	var row := HBoxContainer.new()
	var l := Label.new()
	l.text = title
	l.custom_minimum_size = Vector2(220, 0)
	row.add_child(l)
	var s := HSlider.new()
	s.min_value = mn
	s.max_value = mx
	s.step = step
	s.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	s.custom_minimum_size = Vector2(0, 56)
	row.add_child(s)
	var val := Label.new()
	val.custom_minimum_size = Vector2(110, 0)
	row.add_child(val)
	s.value_changed.connect(func(x):
		val.text = fmt % (x * mul)
		var cur = Settings.get(key)
		if typeof(cur) == TYPE_INT:
			if cur != int(x):
				Settings.set(key, int(x))
				_custom()
		elif absf(float(cur) - x) > 0.0001:
			Settings.set(key, x)
			_custom())
	v.add_child(row)
	_gfx_widgets[key] = s
	_gfx_widgets[key + "_lbl"] = val
	_gfx_widgets[key + "_fmt"] = [fmt, mul]


func _custom() -> void:
	Settings.preset = "Своя"
	Settings.save_cfg()
	Settings.apply()
	_gfx_widgets["preset"].selected = Settings.PRESET_ORDER.size()


func _sync_gfx() -> void:
	for key in ["render_scale", "view", "grass", "fps", "sens"]:
		var s: HSlider = _gfx_widgets[key]
		s.set_value_no_signal(float(Settings.get(key)))
		var f: Array = _gfx_widgets[key + "_fmt"]
		_gfx_widgets[key + "_lbl"].text = f[0] % (float(Settings.get(key)) * f[1])
	_gfx_widgets["shadows"].set_pressed_no_signal(Settings.shadows)
	_gfx_widgets["msaa"].set_pressed_no_signal(Settings.msaa > 0)
	_gfx_widgets["streamer"].set_pressed_no_signal(Settings.streamer)
	var i := Settings.PRESET_ORDER.find(Settings.preset)
	_gfx_widgets["preset"].selected = i if i >= 0 else Settings.PRESET_ORDER.size()


func _build_pause() -> void:
	var v := _panel("pause", "Пауза")
	var l := Label.new()
	l.text = "Игра на других телефонах продолжается"
	l.modulate = Color(1, 1, 1, 0.6)
	l.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	v.add_child(l)
	ip_lbl = Label.new()
	ip_lbl.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	v.add_child(ip_lbl)
	ip_btn = _btn(v, "Показать IP для друзей", func():
		_ip_shown = not _ip_shown
		_sync_ip())
	_btn(v, "Продолжить", func(): hide_all())
	_btn(v, "Графика", func():
		_gfx_back = "pause"
		_show("gfx"))
	_btn(v, "Выйти в меню", func(): main.leave())


# ---------------------------------------------------------------- показ

func _show(id: String) -> void:
	root.visible = true
	for k in panels:
		panels[k].visible = k == id
	status_lbl.text = ""
	bg.color = Color(0.02, 0.03, 0.04, 0.55 if _in_game else 0.0)
	shade.visible = true
	match id:
		"main":
			name_edit.text = Settings.player_name
		"host":
			_fill_bots()
		"join":
			_refresh_games()
		"gfx":
			_sync_gfx()
		"pause":
			_ip_shown = false
			_sync_ip()


func show_main() -> void:
	_in_game = false
	_show("main")


func show_pause() -> void:
	_in_game = true
	_show("pause")


func hide_all() -> void:
	_in_game = true
	root.visible = false


func is_open() -> bool:
	return root.visible


func show_error(t: String) -> void:
	if not root.visible:
		_show("main")
	status_lbl.text = t


func show_status(t: String) -> void:
	status_lbl.text = t


func _sync_ip() -> void:
	var host: bool = multiplayer.multiplayer_peer != null and multiplayer.is_server()
	ip_lbl.visible = host
	ip_btn.visible = host and Settings.streamer
	if not host:
		return
	var ips: Array = Net.local_ips()
	var real: String = ips[0] if ips.size() > 0 else "нет сети"
	if Settings.streamer and not _ip_shown:
		ip_lbl.text = "IP для друзей: ●●●.●●●.●.●●"
		ip_btn.text = "Показать IP для друзей"
	else:
		ip_lbl.text = "IP для друзей: " + real
		ip_btn.text = "Скрыть IP"
