extends Node
## Корень: мир + меню, переходы между ними.

const WorldScript := preload("res://scripts/world.gd")
const MenuScript := preload("res://scripts/menu.gd")

var world
var menu
var _joining := false


func _ready() -> void:
	world = WorldScript.new()
	world.name = "World"
	world.main = self
	add_child(world)
	menu = MenuScript.new()
	menu.main = self
	add_child(menu)
	multiplayer.connected_to_server.connect(_on_connected)
	multiplayer.connection_failed.connect(_on_failed)
	multiplayer.server_disconnected.connect(_on_server_gone)
	get_tree().auto_accept_quit = true
	# автотест: godot --headless -- --selftest
	if "--selftest" in OS.get_cmdline_user_args():
		_selftest()
	if "--shot" in OS.get_cmdline_user_args():
		_shot()
	if "--selfclient" in OS.get_cmdline_user_args():
		_selfclient()
	if "--gathertest" in OS.get_cmdline_user_args():
		_gathertest()


func start_host(bots: Array) -> void:
	Net.host_name = Settings.player_name
	var e: Error = Net.host()
	if e != OK:
		menu.show_error("Не удалось создать сервер (ошибка %d). Порт занят?" % e)
		return
	Net.stop_listen()
	menu.hide_all()
	world.start_server(bots)


func start_join(ip: String) -> void:
	if ip.strip_edges() == "":
		menu.show_error("Введи IP хоста")
		return
	var e: Error = Net.join(ip)
	if e != OK:
		menu.show_error("Не удалось подключиться (ошибка %d)" % e)
		return
	_joining = true
	menu.show_status("Подключаюсь к %s…" % ip)


func _on_connected() -> void:
	_joining = false
	Net.stop_listen()
	menu.hide_all()
	world.start_client()


func _on_failed() -> void:
	_joining = false
	Net.stop()
	menu.show_error("Хост не отвечает. Проверь, что вы в одной Wi‑Fi сети.")


func _on_server_gone() -> void:
	leave()
	menu.show_error("Хост закрыл игру")


func leave() -> void:
	world.reset()
	Net.stop()
	menu.show_main()


func open_pause() -> void:
	menu.show_pause()


func menu_open() -> bool:
	return menu.is_open()


func _selftest() -> void:
	start_host([] if "--nobots" in OS.get_cmdline_user_args() else [{"diff": 1}, {"diff": 3}, {"diff": 5}])
	await get_tree().create_timer(8.0).timeout
	var n: int = world.actors_root.get_child_count()
	var alive_res := 0
	for r in world.resources:
		if r.alive:
			alive_res += 1
	print("SELFTEST actors=%d resources_alive=%d/%d" % [n, alive_res, world.resources.size()])
	for a in world.actors_root.get_children():
		print("  %s pos=%s hp=%.0f tool=%s inv=%s" % [a.display_name, a.position.snapped(Vector3.ONE * 0.1), a.hp, a.cur_tool(), a.inv])
	await get_tree().create_timer(40.0).timeout
	for a in world.actors_root.get_children():
		print("  T+48 %s hp=%.0f kills=%d tool=%s inv=%s" % [a.display_name, a.hp, a.kills, a.cur_tool(), a.inv])
	get_tree().quit()


func _selfclient() -> void:
	Settings.player_name = "Клиент"
	await get_tree().create_timer(2.0).timeout
	start_join("127.0.0.1")
	await get_tree().create_timer(10.0).timeout
	print("CLIENT actors=%d res=%d local=%s" % [world.actors_root.get_child_count(), world.resources.size(), world.local_actor.display_name if world.local_actor else "none"])
	if world.local_actor:
		var la = world.local_actor
		var best = null
		for r in world.resources:
			if best == null or la.position.distance_to(r.pos) < la.position.distance_to(best.pos):
				best = r
		var dv: Vector3 = best.pos - la.position
		la.position = best.pos - Vector3(dv.x, 0, dv.z).normalized() * 1.5 + Vector3(0, 1, 0)
		for i in 15:
			world.local_actor.try_attack()
			await get_tree().create_timer(0.7).timeout
		print("CLIENT inv=%s pos=%s" % [world.local_actor.inv, world.local_actor.position.snapped(Vector3.ONE * 0.1)])
	for a in world.actors_root.get_children():
		print("  C sees %s hp=%.0f pos=%s" % [a.display_name, a.hp, a.position.snapped(Vector3.ONE * 0.1)])
	get_tree().quit()


func _shot() -> void:
	await get_tree().create_timer(3.0).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_menu.png")
	menu._show("dev")
	await get_tree().create_timer(0.5).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_host.png")
	start_host([{"diff": 2}, {"diff": 4}])
	for i in 6:
		await get_tree().create_timer(1.0).timeout
		print("t=%d fps=%d" % [i, Engine.get_frames_per_second()])
	# симулируем касание джойстика
	var ev := InputEventScreenTouch.new()
	ev.index = 0
	ev.position = Vector2(170, 550)
	ev.pressed = true
	Input.parse_input_event(ev)
	var dr := InputEventScreenDrag.new()
	dr.index = 0
	dr.position = Vector2(170, 480)
	dr.relative = Vector2(0, -70)
	Input.parse_input_event(dr)
	var p0: Vector3 = world.local_actor.position
	await get_tree().process_frame
	print("dbg menu_open=%s hud_vis=%s actor=%s joy=%d mi=%s hp=%s max=%s bar=%s/%s auth=%s alive=%s running=%s" % [menu_open(), world.hud.visible, world.hud.actor, world.hud.joy_idx, world.local_actor.move_input, world.local_actor.hp, world.local_actor.max_hp, world.hud.hp_bar.value, world.hud.hp_bar.max_value, world.local_actor.is_multiplayer_authority(), world.local_actor.alive, world.running])
	await get_tree().create_timer(2.0).timeout
	print("moved=%.2f" % world.local_actor.position.distance_to(p0))
	get_viewport().get_texture().get_image().save_png("/tmp/shot_game.png")
	world.local_actor.inv["axe"] = 1
	var tap := InputEventScreenTouch.new()
	tap.index = 1
	tap.position = world.hud.slot_rect(1).get_center()
	tap.pressed = true
	Input.parse_input_event(tap)
	await get_tree().create_timer(0.5).timeout
	print("tool=%s" % world.local_actor.cur_tool())
	world.local_actor.inv["ak"] = 1
	world.hud.select_slot(6)
	world.cam_pitch = 0.0
	for k in 8:
		world.local_actor.try_attack()
		await get_tree().create_timer(0.15).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_gun.png")
	world.hud.toggle_map()
	await get_tree().create_timer(0.5).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_map.png")
	world.hud.toggle_map()
	world.local_actor.inv["wood"] = 14
	world.local_actor.inv["stone"] = 7
	world.hud.toggle_inv()
	world.hud.inv_screen.sel_item = "axe"
	world.hud.inv_screen.fill()
	await get_tree().create_timer(0.6).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_inv.png")
	world.hud.toggle_inv()
	# вид на бота со стороны
	var bot = null
	for a in world.actors_root.get_children():
		if a.is_bot:
			bot = a
	if bot:
		bot.brain = null
		bot.move_input = Vector2.ZERO
		await get_tree().create_timer(0.3).timeout
		world.set_process(false)
		world.viewmodel.visible = false
		var bp: Vector3 = bot.position
		bot.yaw = 0.0
		bot.body_pivot.rotation.y = 0.0
		bot.position = bp
		world.cam_pivot.position = bp + Vector3(0.6, 1.3, 3.0)
		world.cam_pivot.rotation = Vector3(-0.1, 0.2, 0)
		bot.set_physics_process(false)
		await get_tree().create_timer(0.5).timeout
		# дерево и камень крупно
		get_viewport().get_texture().get_image().save_png("/tmp/shot_bot.png")
		for r in world.resources:
			if r.type == "rock":
				world.cam_pivot.position = r.pos + Vector3(0, 1.4, 4.0)
				world.cam_pivot.rotation = Vector3(-0.25, 0, 0)
				break
		await get_tree().create_timer(0.4).timeout
		get_viewport().get_texture().get_image().save_png("/tmp/shot_rock.png")
	world.local_actor.try_attack()
	await get_tree().create_timer(0.12).timeout
	get_viewport().get_texture().get_image().save_png("/tmp/shot_axe.png")
	get_tree().quit()


func _gathertest() -> void:
	start_host([])
	await get_tree().create_timer(2.0).timeout
	var a = world.local_actor
	var worst := 0.0
	var hits := 0
	for r in world.resources.slice(0, 60):
		a.position = r.pos + Vector3(1.2, 0.5, 0)
		a.yaw = atan2(r.pos.x - a.position.x, r.pos.z - a.position.z)
		for k in 25:
			var t0 := Time.get_ticks_usec()
			var tgt: Dictionary = world.find_target(a, 2.5)
			if not tgt.is_empty():
				a.last_hit = 0.0
				world.do_action(a, tgt.kind, tgt.id)
				hits += 1
			await get_tree().process_frame
			worst = maxf(worst, (Time.get_ticks_usec() - t0) / 1000.0)
	var dead := 0
	for r in world.resources:
		if not r.alive:
			dead += 1
	for k in world._res_mesh:
		var m: ArrayMesh = world._res_mesh[k]
		print("MESH %s tris=%d aabb=%s" % [k, m.surface_get_array_len(0) / 3, m.get_aabb().size.snapped(Vector3.ONE * 0.1)])
	print("MMI count=%d terrain_children=%d" % [world._res_groups.size(), world.terrain_root.get_child_count()])
	print("GATHER hits=%d dead=%d worst_ms=%.1f inv=%s" % [hits, dead, worst, a.inv])
	get_tree().quit()
