extends Control
## Экран инвентаря в стиле мобильных выживачей: экипировка слева, рюкзак по центру,
## хотбар снизу, крафт справа, описание выбранного предмета.

const ACCENT := Color(0.91, 0.45, 0.17)
const COLS := 6
const ROWS := 4
const CELL := 88.0
const GAP := 8.0
const ITEMS := {
	"wood": {"name": "Дерево", "desc": "Добывается из деревьев. Нужно для крафта."},
	"stone": {"name": "Камень", "desc": "Добывается из камней. Нужен для инструментов."},
	"axe": {"name": "Топор", "desc": "Быстро рубит деревья. Слот 2."},
	"pick": {"name": "Кирка", "desc": "Быстро добывает камень. Слот 3."},
	"spear": {"name": "Копьё", "desc": "Сильный урон по игрокам и ботам. Слот 4."},
	"revolver": {"name": "Револьвер", "desc": "Мощный, но медленный. Слот 5."},
	"pm": {"name": "Пистолет Макарова", "desc": "Быстрый полуавтомат. Слот 6."},
	"ak": {"name": "Автомат Калашникова", "desc": "Автоматический огонь, держи «Огонь». Слот 7."},
	"hand": {"name": "Кулаки", "desc": "Всегда с тобой. Слот 1."},
}
const EQUIP := ["Голова", "Тело", "Ноги", "Ступни"]

var hud
var sel_item := ""
var grid_slots: Array = []
var hot_slots: Array = []
var craft_box: VBoxContainer
var info_name: Label
var info_desc: Label
var info_btn: Button
var cnt_lbl: Label


class Slot extends Control:
	var inv
	var item := ""
	var count := 0
	var label := ""
	var hot_index := -1

	func _ready() -> void:
		mouse_filter = Control.MOUSE_FILTER_STOP

	func _gui_input(e: InputEvent) -> void:
		var tap: bool = (e is InputEventMouseButton and e.pressed and e.button_index == MOUSE_BUTTON_LEFT) or (e is InputEventScreenTouch and e.pressed)
		if tap:
			inv.on_slot(self)
			accept_event()

	func _draw() -> void:
		var r := Rect2(Vector2.ZERO, size)
		var sel: bool = item != "" and item == inv.sel_item
		var sb := StyleBoxFlat.new()
		sb.bg_color = Color(0.1, 0.11, 0.12, 0.92) if item != "" else Color(0.06, 0.07, 0.08, 0.75)
		sb.set_corner_radius_all(6)
		sb.set_border_width_all(3 if sel else 1)
		sb.border_color = ACCENT if sel else Color(1, 1, 1, 0.1)
		draw_style_box(sb, r)
		var f := ThemeDB.fallback_font
		if hot_index >= 0:
			draw_string(f, Vector2(7, 19), str(hot_index + 1), HORIZONTAL_ALIGNMENT_LEFT, -1, 15, Color(1, 1, 1, 0.45))
		if item != "":
			inv.hud.draw_slot_icon(self, item, size / 2.0 + Vector2(0, -6), true)
			if count > 1:
				var t := "x%d" % count
				var tw := f.get_string_size(t, HORIZONTAL_ALIGNMENT_LEFT, -1, 17).x
				draw_string(f, Vector2(size.x - tw - 7, size.y - 8), t, HORIZONTAL_ALIGNMENT_LEFT, -1, 17, Color(1, 1, 1, 0.95))
		elif label != "":
			var tw2 := f.get_string_size(label, HORIZONTAL_ALIGNMENT_LEFT, -1, 15).x
			draw_string(f, Vector2((size.x - tw2) / 2.0, size.y / 2.0 + 5), label, HORIZONTAL_ALIGNMENT_LEFT, -1, 15, Color(1, 1, 1, 0.3))


func _sb(col: Color, radius := 6) -> StyleBoxFlat:
	var b := StyleBoxFlat.new()
	b.bg_color = col
	b.set_corner_radius_all(radius)
	b.content_margin_left = 14
	b.content_margin_right = 14
	b.content_margin_top = 10
	b.content_margin_bottom = 10
	return b


func _slot(parent: Node, sz: float) -> Slot:
	var s := Slot.new()
	s.inv = self
	s.custom_minimum_size = Vector2(sz, sz)
	parent.add_child(s)
	return s


func _caption(parent: Node, t: String) -> Label:
	var l := Label.new()
	l.text = t
	l.add_theme_font_size_override("font_size", 18)
	l.add_theme_color_override("font_color", ACCENT)
	parent.add_child(l)
	return l


func build() -> void:
	set_anchors_preset(Control.PRESET_FULL_RECT)
	mouse_filter = Control.MOUSE_FILTER_STOP
	visible = false
	var th := Theme.new()
	th.default_font_size = 22
	var bn := _sb(Color(0.12, 0.13, 0.14, 0.95), 4)
	th.set_stylebox("normal", "Button", bn)
	th.set_stylebox("hover", "Button", _sb(Color(0.18, 0.19, 0.2, 0.95), 4))
	th.set_stylebox("pressed", "Button", _sb(ACCENT.darkened(0.2), 4))
	th.set_stylebox("disabled", "Button", _sb(Color(0.08, 0.09, 0.1, 0.8), 4))
	th.set_stylebox("focus", "Button", StyleBoxEmpty.new())
	th.set_color("font_disabled_color", "Button", Color(1, 1, 1, 0.3))
	th.set_stylebox("panel", "PanelContainer", _sb(Color(0.05, 0.06, 0.07, 0.88), 6))
	theme = th

	var dim := ColorRect.new()
	dim.color = Color(0.01, 0.02, 0.03, 0.72)
	dim.set_anchors_preset(Control.PRESET_FULL_RECT)
	add_child(dim)

	var outer := MarginContainer.new()
	outer.set_anchors_preset(Control.PRESET_FULL_RECT)
	for side in ["left", "right"]:
		outer.add_theme_constant_override("margin_" + side, 24)
	outer.add_theme_constant_override("margin_top", 14)
	outer.add_theme_constant_override("margin_bottom", 14)
	add_child(outer)
	var col := VBoxContainer.new()
	col.add_theme_constant_override("separation", 10)
	outer.add_child(col)

	# шапка
	var top := HBoxContainer.new()
	col.add_child(top)
	var title := Label.new()
	title.text = "ИНВЕНТАРЬ"
	title.add_theme_font_size_override("font_size", 32)
	top.add_child(title)
	cnt_lbl = Label.new()
	cnt_lbl.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	cnt_lbl.modulate = Color(1, 1, 1, 0.5)
	cnt_lbl.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	top.add_child(cnt_lbl)
	var close := Button.new()
	close.text = "✕"
	close.custom_minimum_size = Vector2(64, 56)
	close.pressed.connect(func(): hud.toggle_inv())
	top.add_child(close)

	var body := HBoxContainer.new()
	body.size_flags_vertical = Control.SIZE_EXPAND_FILL
	body.add_theme_constant_override("separation", 16)
	col.add_child(body)

	# экипировка
	var eq := PanelContainer.new()
	body.add_child(eq)
	var eqv := VBoxContainer.new()
	eqv.add_theme_constant_override("separation", 8)
	eq.add_child(eqv)
	_caption(eqv, "ЭКИПИРОВКА")
	for nm in EQUIP:
		var s := _slot(eqv, 78.0)
		s.label = nm

	# рюкзак + хотбар + описание
	var mid := VBoxContainer.new()
	mid.add_theme_constant_override("separation", 8)
	body.add_child(mid)
	var bp := PanelContainer.new()
	mid.add_child(bp)
	var bpv := VBoxContainer.new()
	bp.add_child(bpv)
	_caption(bpv, "РЮКЗАК")
	var grid := GridContainer.new()
	grid.columns = COLS
	grid.add_theme_constant_override("h_separation", int(GAP))
	grid.add_theme_constant_override("v_separation", int(GAP))
	bpv.add_child(grid)
	for i in COLS * ROWS:
		grid_slots.append(_slot(grid, CELL * 0.82))
	var hp := PanelContainer.new()
	mid.add_child(hp)
	var hpv := VBoxContainer.new()
	hp.add_child(hpv)
	_caption(hpv, "ПОЯС")
	var hrow := HBoxContainer.new()
	hrow.add_theme_constant_override("separation", int(GAP))
	hpv.add_child(hrow)
	for i in hud.SLOTS.size():
		var s := _slot(hrow, CELL * 0.82)
		s.hot_index = i
		hot_slots.append(s)

	# крафт и описание
	var right := VBoxContainer.new()
	right.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	right.add_theme_constant_override("separation", 8)
	body.add_child(right)
	var ip := PanelContainer.new()
	right.add_child(ip)
	var ipv := VBoxContainer.new()
	ip.add_child(ipv)
	info_name = Label.new()
	info_name.add_theme_font_size_override("font_size", 26)
	ipv.add_child(info_name)
	info_desc = Label.new()
	info_desc.autowrap_mode = TextServer.AUTOWRAP_WORD
	info_desc.modulate = Color(1, 1, 1, 0.65)
	info_desc.add_theme_font_size_override("font_size", 18)
	ipv.add_child(info_desc)
	info_btn = Button.new()
	info_btn.text = "Взять в руки"
	info_btn.custom_minimum_size = Vector2(0, 52)
	info_btn.pressed.connect(func():
		var i: int = hud.SLOTS.find(sel_item)
		if i >= 0:
			hud.select_slot(i)
			fill())
	ipv.add_child(info_btn)
	var cp := PanelContainer.new()
	cp.size_flags_vertical = Control.SIZE_EXPAND_FILL
	right.add_child(cp)
	var sc := ScrollContainer.new()
	sc.horizontal_scroll_mode = ScrollContainer.SCROLL_MODE_DISABLED
	cp.add_child(sc)
	craft_box = VBoxContainer.new()
	craft_box.size_flags_horizontal = Control.SIZE_EXPAND_FILL
	craft_box.add_theme_constant_override("separation", 8)
	sc.add_child(craft_box)


func on_slot(s: Slot) -> void:
	if s.item == "":
		return
	if s.hot_index >= 0 and sel_item == s.item:
		hud.select_slot(s.hot_index)
	sel_item = s.item
	fill()


func fill() -> void:
	var a = hud.actor
	if a == null:
		return
	var items := []
	for k in ["wood", "stone", "axe", "pick", "spear", "revolver", "pm", "ak"]:
		var n := int(a.inv.get(k, 0))
		if n > 0:
			items.append([k, n])
	for i in grid_slots.size():
		var s: Slot = grid_slots[i]
		s.item = items[i][0] if i < items.size() else ""
		s.count = items[i][1] if i < items.size() else 0
		s.queue_redraw()
	for i in hot_slots.size():
		var s: Slot = hot_slots[i]
		var it: String = hud.SLOTS[i]
		var have: bool = it == "hand" or (it != "" and int(a.inv.get(it, 0)) > 0)
		s.item = it if have else ""
		s.count = 0
		s.queue_redraw()
	cnt_lbl.text = "   занято %d из %d" % [items.size(), grid_slots.size()]
	if sel_item == "" or not ITEMS.has(sel_item):
		info_name.text = "Выбери предмет"
		info_desc.text = "Нажми на слот, чтобы увидеть описание. Двойное нажатие на поясе берёт предмет в руки."
		info_btn.visible = false
	else:
		info_name.text = ITEMS[sel_item].name
		info_desc.text = ITEMS[sel_item].desc
		var tool: bool = hud.SLOTS.has(sel_item)
		info_btn.visible = tool
		info_btn.disabled = a.cur_tool() == sel_item
		info_btn.text = "В руках" if info_btn.disabled else "Взять в руки"
	_fill_craft(a)


func _fill_craft(a) -> void:
	for c in craft_box.get_children():
		c.queue_free()
	_caption(craft_box, "КРАФТ")
	var names := {"wood": "дерево", "stone": "камень"}
	for item in hud.world.RECIPES:
		var rec: Dictionary = hud.world.RECIPES[item]
		var row := HBoxContainer.new()
		row.add_theme_constant_override("separation", 10)
		var ic := _slot(row, 64.0)
		ic.item = item
		ic.mouse_filter = Control.MOUSE_FILTER_IGNORE
		var tv := VBoxContainer.new()
		tv.size_flags_horizontal = Control.SIZE_EXPAND_FILL
		row.add_child(tv)
		var nl := Label.new()
		nl.text = ITEMS[item].name
		tv.add_child(nl)
		var parts := []
		for k in rec:
			var have := int(a.inv.get(k, 0))
			parts.append("%s %d/%d" % [names[k], mini(have, int(rec[k])), rec[k]])
		var cl := Label.new()
		cl.text = ", ".join(parts)
		cl.add_theme_font_size_override("font_size", 16)
		cl.modulate = Color(1, 1, 1, 0.6)
		tv.add_child(cl)
		var b := Button.new()
		b.custom_minimum_size = Vector2(118, 56)
		var owned := int(a.inv.get(item, 0)) > 0
		b.text = "Есть" if owned else "Создать"
		b.disabled = owned or not hud.world.can_craft(a, item)
		if not b.disabled:
			b.add_theme_stylebox_override("normal", _sb(ACCENT, 4))
		var it: String = item
		b.pressed.connect(func(): hud.world.srv_craft.rpc_id(1, it))
		row.add_child(b)
		craft_box.add_child(row)
