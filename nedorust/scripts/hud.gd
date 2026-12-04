extends CanvasLayer
## Интерфейс в игре: мультитач-джойстик, кнопки, здоровье, инвентарь, крафт.

var world
var actor = null
var root: Control
var pad: Control
var hp_bar: ProgressBar
var inv_lbl: Label
var info_lbl: Label
var feed_lbl: Label
var dead_lbl: Label
var craft_panel: PanelContainer
var craft_box: VBoxContainer
var menu_btn: Button
var touch := false

var joy_idx := -1
var joy_center := Vector2.ZERO
var joy_vec := Vector2.ZERO
var look_idx := -1
var attack_idx := -1
var btn_idx := {}
var btns := {}   # name -> {"c": Vector2, "r": float, "t": String}
var _feed: Array = []
var _feed_t := 0.0
var _owned_prev := {}
const SLOTS := ["hand", "axe", "pick", "spear", "", ""]
const SLOT_SHORT := {"hand": "Кулаки", "axe": "Топор", "pick": "Кирка", "spear": "Копьё"}
const SLOT_SIZE := 84.0
const SLOT_GAP := 8.0
var slot_style: StyleBoxFlat
var slot_sel_style: StyleBoxFlat


class Pad extends Control:
	var hud

	func _draw() -> void:
		if hud == null:
			return
		var f := ThemeDB.fallback_font
		# прицел
		var mid := size / 2.0
		draw_circle(mid, 3.5, Color(1, 1, 1, 0.85))
		draw_arc(mid, 5.0, 0, TAU, 16, Color(0, 0, 0, 0.5), 1.5)
		# хотбар
		if hud.actor != null:
			var cur: String = hud.actor.cur_tool()
			for i in hud.SLOTS.size():
				var r: Rect2 = hud.slot_rect(i)
				var it: String = hud.SLOTS[i]
				var sel: bool = it != "" and it == cur
				(hud.slot_sel_style if sel else hud.slot_style).draw(get_canvas_item(), r)
				draw_string(f, r.position + Vector2(7, 20), str(i + 1), HORIZONTAL_ALIGNMENT_LEFT, -1, 16, Color(1, 1, 1, 0.55))
				if it != "":
					var have: bool = it == "hand" or int(hud.actor.inv.get(it, 0)) > 0
					var txt: String = hud.SLOT_SHORT[it]
					var tw := f.get_string_size(txt, HORIZONTAL_ALIGNMENT_LEFT, -1, 17).x
					draw_string(f, r.get_center() + Vector2(-tw / 2.0, 14), txt, HORIZONTAL_ALIGNMENT_LEFT, -1, 17, Color(1, 1, 1, 0.95 if have else 0.3))
					hud.draw_slot_icon(self, it, r.get_center() + Vector2(0, -10), have)
		if not hud.touch:
			return
		var c: Vector2 = hud.joy_center if hud.joy_idx >= 0 else Vector2(170, size.y - 170)
		draw_circle(c, 95.0, Color(0, 0, 0, 0.18))
		draw_arc(c, 95.0, 0, TAU, 40, Color(1, 1, 1, 0.35), 3.0)
		draw_circle(c + hud.joy_vec * 70.0, 42.0, Color(1, 1, 1, 0.35))
		for n in hud.btns:
			var b: Dictionary = hud.btns[n]
			var held: bool = hud.btn_idx.values().has(n) or (n == "attack" and hud.attack_idx >= 0)
			draw_circle(b.c, b.r, Color(0, 0, 0, 0.4 if held else 0.25))
			draw_arc(b.c, b.r, 0, TAU, 40, Color(1, 1, 1, 0.45), 3.0)
			var fs := 22 if b.r < 70 else 28
			var tw := f.get_string_size(b.t, HORIZONTAL_ALIGNMENT_LEFT, -1, fs).x
			draw_string(f, b.c + Vector2(-tw / 2.0, fs * 0.35), b.t, HORIZONTAL_ALIGNMENT_LEFT, -1, fs, Color(1, 1, 1, 0.9))


func _ready() -> void:
	layer = 5
	root = Control.new()
	root.set_anchors_preset(Control.PRESET_FULL_RECT)
	root.mouse_filter = Control.MOUSE_FILTER_IGNORE
	var th := Theme.new()
	th.default_font_size = 24
	root.theme = th
	add_child(root)

	pad = Pad.new()
	pad.hud = self
	pad.set_anchors_preset(Control.PRESET_FULL_RECT)
	pad.mouse_filter = Control.MOUSE_FILTER_IGNORE
	root.add_child(pad)

	var tl := VBoxContainer.new()
	tl.position = Vector2(20, 16)
	tl.mouse_filter = Control.MOUSE_FILTER_IGNORE
	root.add_child(tl)
	hp_bar = ProgressBar.new()
	hp_bar.custom_minimum_size = Vector2(300, 26)
	hp_bar.show_percentage = false
	var fill := StyleBoxFlat.new()
	fill.bg_color = Color(0.82, 0.25, 0.22)
	fill.set_corner_radius_all(6)
	hp_bar.add_theme_stylebox_override("fill", fill)
	var back := StyleBoxFlat.new()
	back.bg_color = Color(0, 0, 0, 0.45)
	back.set_corner_radius_all(6)
	hp_bar.add_theme_stylebox_override("background", back)
	tl.add_child(hp_bar)
	inv_lbl = _label(tl)
	info_lbl = Label.new()
	info_lbl.set_anchors_preset(Control.PRESET_TOP_RIGHT)
	info_lbl.position = Vector2(-330, 16)
	info_lbl.size = Vector2(240, 60)
	info_lbl.horizontal_alignment = HORIZONTAL_ALIGNMENT_RIGHT
	_outline(info_lbl)
	root.add_child(info_lbl)

	menu_btn = Button.new()
	menu_btn.text = "≡"
	menu_btn.set_anchors_preset(Control.PRESET_TOP_RIGHT)
	menu_btn.position = Vector2(-80, 12)
	menu_btn.custom_minimum_size = Vector2(64, 64)
	menu_btn.pressed.connect(func(): world.main.open_pause())
	root.add_child(menu_btn)

	feed_lbl = Label.new()
	feed_lbl.set_anchors_preset(Control.PRESET_CENTER_TOP)
	feed_lbl.position = Vector2(-300, 90)
	feed_lbl.size = Vector2(600, 140)
	feed_lbl.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	_outline(feed_lbl)
	root.add_child(feed_lbl)

	dead_lbl = Label.new()
	dead_lbl.set_anchors_preset(Control.PRESET_CENTER)
	dead_lbl.position = Vector2(-300, -40)
	dead_lbl.size = Vector2(600, 80)
	dead_lbl.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	dead_lbl.text = "Ты погиб. Возрождение…"
	dead_lbl.add_theme_font_size_override("font_size", 40)
	_outline(dead_lbl)
	dead_lbl.visible = false
	root.add_child(dead_lbl)

	craft_panel = PanelContainer.new()
	craft_panel.set_anchors_preset(Control.PRESET_CENTER)
	craft_panel.position = Vector2(-260, -200)
	craft_panel.custom_minimum_size = Vector2(520, 0)
	craft_panel.visible = false
	root.add_child(craft_panel)
	slot_style = StyleBoxFlat.new()
	slot_style.bg_color = Color(0.05, 0.07, 0.08, 0.5)
	slot_style.set_corner_radius_all(10)
	slot_style.set_border_width_all(2)
	slot_style.border_color = Color(1, 1, 1, 0.18)
	slot_sel_style = slot_style.duplicate()
	slot_sel_style.bg_color = Color(0.15, 0.18, 0.2, 0.65)
	slot_sel_style.set_border_width_all(4)
	slot_sel_style.border_color = Color(1, 0.85, 0.5, 0.95)
	craft_box = VBoxContainer.new()
	craft_box.add_theme_constant_override("separation", 10)
	craft_panel.add_child(craft_box)


func _label(parent: Node) -> Label:
	var l := Label.new()
	_outline(l)
	parent.add_child(l)
	return l


func _outline(l: Label) -> void:
	l.add_theme_constant_override("outline_size", 6)
	l.add_theme_color_override("font_outline_color", Color(0, 0, 0, 0.8))
	l.mouse_filter = Control.MOUSE_FILTER_IGNORE


func on_start() -> void:
	touch = DisplayServer.is_touchscreen_available()
	joy_idx = -1
	look_idx = -1
	attack_idx = -1
	btn_idx.clear()
	joy_vec = Vector2.ZERO
	_feed.clear()
	craft_panel.visible = false
	_owned_prev = {}
	_layout()


func bind(a) -> void:
	actor = a
	refresh()
	if not touch:
		feed("ПК: WASD, мышь, ЛКМ — удар, Пробел, 1–6 или колесо — слоты, C — крафт, Esc — меню")


func slot_rect(i: int) -> Rect2:
	var s := root.get_viewport_rect().size
	var total := SLOTS.size() * SLOT_SIZE + (SLOTS.size() - 1) * SLOT_GAP
	var x0 := (s.x - total) / 2.0
	return Rect2(Vector2(x0 + i * (SLOT_SIZE + SLOT_GAP), s.y - SLOT_SIZE - 14), Vector2(SLOT_SIZE, SLOT_SIZE))


func draw_slot_icon(c: CanvasItem, it: String, p: Vector2, have: bool) -> void:
	var a := 1.0 if have else 0.3
	var wood := Color(0.62, 0.45, 0.28, a)
	var head := Color(0.78, 0.79, 0.82, a)
	match it:
		"hand":
			c.draw_circle(p, 12, Color(0.93, 0.78, 0.64, a))
		"axe":
			c.draw_line(p + Vector2(-12, 14), p + Vector2(10, -12), wood, 5)
			c.draw_colored_polygon(PackedVector2Array([p + Vector2(4, -16), p + Vector2(18, -10), p + Vector2(10, 2)]), head)
		"pick":
			c.draw_line(p + Vector2(-12, 14), p + Vector2(8, -8), wood, 5)
			c.draw_line(p + Vector2(-6, -16), p + Vector2(18, 2), head, 5)
		"spear":
			c.draw_line(p + Vector2(-16, 16), p + Vector2(12, -12), wood, 4)
			c.draw_colored_polygon(PackedVector2Array([p + Vector2(18, -18), p + Vector2(8, -14), p + Vector2(14, -8)]), head)


func _slot_at(pos: Vector2) -> int:
	for i in SLOTS.size():
		if slot_rect(i).grow(4).has_point(pos):
			return i
	return -1


func select_slot(i: int) -> void:
	if actor == null or i < 0 or i >= SLOTS.size():
		return
	var it: String = SLOTS[i]
	if it == "":
		return
	if it != "hand" and int(actor.inv.get(it, 0)) <= 0:
		feed("%s ещё не скрафчен" % SLOT_SHORT[it])
		return
	actor.tool = it
	refresh()
	pad.queue_redraw()


func _layout() -> void:
	var s := root.get_viewport_rect().size
	btns = {
		"attack": {"c": Vector2(s.x - 140, s.y - 150), "r": 85.0, "t": "Удар"},
		"jump": {"c": Vector2(s.x - 300, s.y - 215), "r": 58.0, "t": "Прыжок"},
		"craft": {"c": Vector2(s.x - 140, s.y - 335), "r": 52.0, "t": "Крафт"},
	}


func feed(text: String) -> void:
	_feed.append(text)
	while _feed.size() > 4:
		_feed.pop_front()
	feed_lbl.text = "\n".join(_feed)
	_feed_t = 6.0


func refresh() -> void:
	if actor == null:
		return
	var tools := []
	for t in ["axe", "pick", "spear"]:
		if int(actor.inv.get(t, 0)) > 0:
			tools.append(world.TOOLS[t].name)
			if not _owned_prev.get(t, false):
				actor.tool = t
		_owned_prev[t] = int(actor.inv.get(t, 0)) > 0
	inv_lbl.text = "Дерево %d   Камень %d" % [int(actor.inv.get("wood", 0)), int(actor.inv.get("stone", 0))]
	pad.queue_redraw()
	if craft_panel.visible:
		_fill_craft()


func toggle_craft() -> void:
	craft_panel.visible = not craft_panel.visible
	if craft_panel.visible:
		_fill_craft()


func _fill_craft() -> void:
	for c in craft_box.get_children():
		c.queue_free()
	var title := Label.new()
	title.text = "Крафт"
	title.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	craft_box.add_child(title)
	var names := {"wood": "дерева", "stone": "камня"}
	for item in world.RECIPES:
		var rec: Dictionary = world.RECIPES[item]
		var parts := []
		for k in rec:
			parts.append("%d %s" % [rec[k], names[k]])
		var b := Button.new()
		b.custom_minimum_size = Vector2(0, 64)
		var owned := int(actor.inv.get(item, 0)) > 0
		b.text = "%s — %s%s" % [world.TOOLS[item].name, ", ".join(parts), "  (есть)" if owned else ""]
		b.disabled = owned or not world.can_craft(actor, item)
		var it: String = item
		b.pressed.connect(func(): world.srv_craft.rpc_id(1, it))
		craft_box.add_child(b)
	var close := Button.new()
	close.text = "Закрыть"
	close.custom_minimum_size = Vector2(0, 64)
	close.pressed.connect(func(): craft_panel.visible = false)
	craft_box.add_child(close)


func cycle_tool() -> void:
	if actor == null:
		return
	var order: Array = world.TOOL_ORDER
	var i := order.find(actor.cur_tool())
	for k in range(1, order.size() + 1):
		var t: String = order[(i + k) % order.size()]
		if t == "hand" or int(actor.inv.get(t, 0)) > 0:
			actor.tool = t
			break
	refresh()


func _blocked(pos: Vector2) -> bool:
	if craft_panel.visible and craft_panel.get_global_rect().has_point(pos):
		return true
	if menu_btn.get_global_rect().grow(10).has_point(pos):
		return true
	return false


func _btn_at(pos: Vector2) -> String:
	for n in btns:
		if pos.distance_to(btns[n].c) <= float(btns[n].r) + 10.0:
			return n
	return ""


func _input(e: InputEvent) -> void:
	if not visible or actor == null or world.main.menu_open():
		return
	if e is InputEventScreenTouch:
		touch = true
		if e.pressed:
			_touch_down(e.index, e.position)
		else:
			_touch_up(e.index)
	elif e is InputEventScreenDrag:
		_touch_move(e.index, e.position, e.relative)
	elif not touch:
		_pc_input(e)


func _touch_down(i: int, pos: Vector2) -> void:
	if _blocked(pos):
		return
	var si := _slot_at(pos)
	if si >= 0:
		select_slot(si)
		btn_idx[i] = "slot"
		return
	var b := _btn_at(pos)
	if b != "":
		match b:
			"attack":
				attack_idx = i
				actor.try_attack()
			"jump":
				actor.jump_req = true
				btn_idx[i] = b
			"craft":
				toggle_craft()
				btn_idx[i] = b
		pad.queue_redraw()
		return
	var s := root.get_viewport_rect().size
	if pos.x < s.x * 0.42 and joy_idx < 0:
		joy_idx = i
		joy_center = pos
		joy_vec = Vector2.ZERO
	elif look_idx < 0:
		look_idx = i
	pad.queue_redraw()


func _touch_up(i: int) -> void:
	if i == joy_idx:
		joy_idx = -1
		joy_vec = Vector2.ZERO
		actor.move_input = Vector2.ZERO
	if i == look_idx:
		look_idx = -1
	if i == attack_idx:
		attack_idx = -1
	btn_idx.erase(i)
	pad.queue_redraw()


func _touch_move(i: int, pos: Vector2, rel: Vector2) -> void:
	if i == joy_idx:
		var v := (pos - joy_center) / 70.0
		if v.length() > 1.0:
			v = v.normalized()
		joy_vec = v
		actor.move_input = Vector2(v.x, -v.y)
		pad.queue_redraw()
	elif i == look_idx:
		_look(rel)


func _look(rel: Vector2) -> void:
	var k: float = Settings.sens * 0.012
	world.cam_yaw -= rel.x * k
	world.cam_pitch = clampf(world.cam_pitch - rel.y * k, -1.45, 1.45)


func _pc_input(e: InputEvent) -> void:
	if e is InputEventMouseMotion and Input.mouse_mode == Input.MOUSE_MODE_CAPTURED:
		_look(e.relative * 0.6)
	elif e is InputEventMouseButton and e.pressed and e.button_index in [MOUSE_BUTTON_WHEEL_UP, MOUSE_BUTTON_WHEEL_DOWN]:
		cycle_tool()
	elif e is InputEventMouseButton and e.button_index == MOUSE_BUTTON_LEFT:
		if Input.mouse_mode != Input.MOUSE_MODE_CAPTURED:
			if e.pressed and not _blocked(e.position):
				Input.mouse_mode = Input.MOUSE_MODE_CAPTURED
		else:
			attack_idx = 0 if e.pressed else -1
			if e.pressed:
				actor.try_attack()
	elif e is InputEventKey and e.pressed and not e.echo:
		match e.keycode:
			KEY_Q:
				cycle_tool()
			KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6:
				select_slot(e.keycode - KEY_1)
			KEY_C:
				toggle_craft()
				Input.mouse_mode = Input.MOUSE_MODE_VISIBLE if craft_panel.visible else Input.MOUSE_MODE_CAPTURED
			KEY_ESCAPE:
				Input.mouse_mode = Input.MOUSE_MODE_VISIBLE
				world.main.open_pause()


func _process(delta: float) -> void:
	if not visible:
		return
	if _feed_t > 0.0:
		_feed_t -= delta
		if _feed_t <= 0.0:
			_feed.clear()
			feed_lbl.text = ""
	var ip := ""
	if multiplayer.multiplayer_peer and multiplayer.is_server():
		var ips: Array = Net.local_ips()
		if ips.size() > 0:
			ip = "\nIP: " + ips[0]
	info_lbl.text = "FPS %d%s" % [Engine.get_frames_per_second(), ip]
	if actor == null or not is_instance_valid(actor):
		return
	hp_bar.max_value = actor.max_hp
	hp_bar.value = actor.hp
	dead_lbl.visible = not actor.alive
	if attack_idx >= 0:
		actor.try_attack()
	pad.queue_redraw()
	if not touch:
		_layout()
