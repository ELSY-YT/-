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


func _ready() -> void:
	layer = 10
	root = Control.new()
	root.set_anchors_preset(Control.PRESET_FULL_RECT)
	var th := Theme.new()
	th.default_font_size = 26
	root.theme = th
	add_child(root)
	bg = ColorRect.new()
	bg.color = Color(0.04, 0.07, 0.05, 0.92)
	bg.set_anchors_preset(Control.PRESET_FULL_RECT)
	root.add_child(bg)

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

func _panel(id: String, title: String) -> VBoxContainer:
	var sc := ScrollContainer.new()
	sc.set_anchors_preset(Control.PRESET_FULL_RECT)
	sc.horizontal_scroll_mode = ScrollContainer.SCROLL_MODE_DISABLED
	root.add_child(sc)
	var center := CenterContainer.new()
	center.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	center.size_flags_vertical = Control.SIZE_EXPAND_FILL
	sc.add_child(center)
	var v := VBoxContainer.new()
	v.custom_minimum_size = Vector2(620, 0)
	v.add_theme_constant_override("separation", 12)
	center.add_child(v)
	var t := Label.new()
	t.text = title
	t.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	t.add_theme_font_size_override("font_size", 44 if id == "main" else 34)
	v.add_child(t)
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
	var v := _panel("main", "НЕДОРАСТ")
	var sub := Label.new()
	sub.text = "выживание по Wi‑Fi с друзьями и ботами"
	sub.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	sub.modulate = Color(1, 1, 1, 0.6)
	v.add_child(sub)
	name_edit = LineEdit.new()
	name_edit.placeholder_text = "Твой ник"
	name_edit.custom_minimum_size = Vector2(0, 64)
	name_edit.max_length = 16
	name_edit.text_changed.connect(func(t):
		Settings.player_name = t
		Settings.save_cfg())
	v.add_child(name_edit)
	_btn(v, "Создать игру", func(): _show("host"))
	_btn(v, "Присоединиться", func():
		Net.start_listen()
		_show("join"))
	_btn(v, "Графика", func():
		_gfx_back = "main"
		_show("gfx"))
	_btn(v, "Выход", func(): get_tree().quit())


func _build_host() -> void:
	var v := _panel("host", "Новая игра")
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
	_btn(v, "Старт", func():
		Settings.save_cfg()
		main.start_host(Settings.bots.duplicate(true)))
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
		_btn(games_box, "%s — игроков: %d  (%s)" % [g.n, g.p, ip], func(): main.start_join(addr))


func _build_gfx() -> void:
	var v := _panel("gfx", "Графика")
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
	var i := Settings.PRESET_ORDER.find(Settings.preset)
	_gfx_widgets["preset"].selected = i if i >= 0 else Settings.PRESET_ORDER.size()


func _build_pause() -> void:
	var v := _panel("pause", "Пауза")
	var l := Label.new()
	l.text = "Игра на других телефонах продолжается"
	l.modulate = Color(1, 1, 1, 0.6)
	l.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	v.add_child(l)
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
	bg.color = Color(0.04, 0.07, 0.05, 0.6 if _in_game else 0.92)
	match id:
		"main":
			name_edit.text = Settings.player_name
		"host":
			_fill_bots()
		"join":
			_refresh_games()
		"gfx":
			_sync_gfx()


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
