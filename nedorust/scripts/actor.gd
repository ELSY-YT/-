extends CharacterBody3D
## Игрок или бот. Движение синхронизирует владелец (клиент или сервер для ботов),
## здоровье — только сервер.

const SPEED := 5.0
const JUMP := 6.0
const GRAVITY := 18.0

var world
var brain = null
var peer_id := 1
var display_name := ""
var is_bot := false
var diff := 0
var color := Color.WHITE

# синхронизируется сервером
var hp := 100.0
var max_hp := 100.0
var alive := true
var kills := 0
# синхронизируется владельцем
var net_pos := Vector3.ZERO
var net_yaw := 0.0
var tool := "hand"
var swing := 0

var inv := {"wood": 0, "stone": 0, "axe": 0, "pick": 0, "spear": 0, "revolver": 0, "pm": 0, "ak": 0}
var last_hit := 0.0
var last_dmg := 0.0
var dmg_mult := 1.0
var speed_mult := 1.0
var yaw := 0.0

# ввод (для локального игрока — из HUD, для бота — из мозга)
var move_input := Vector2.ZERO
var jump_req := false

var body_pivot: Node3D
var arm: Node3D
var arm_l: Node3D
var legs: Array = []
var _walk := 0.0
var swing_k := 0.0
var _prev_pos := Vector3.ZERO
var tool_mesh: MeshInstance3D
var label: Label3D
var col_shape: CollisionShape3D
var _last_swing := 0
var _swing_t := 0.0
var _local_cd := 0.0
var _shown_tool := ""
var _label_text := ""


func setup(d: Dictionary, w) -> void:
	world = w
	peer_id = int(d.peer)
	display_name = str(d.nm)
	is_bot = bool(d.bot)
	diff = int(d.get("diff", 0))
	position = d.pos
	net_pos = position
	color = Color.from_hsv(float(d.hue), 0.55, 0.62)
	_build()
	set_multiplayer_authority(peer_id, true)
	get_node("StateSync").set_multiplayer_authority(1)


func _build() -> void:
	col_shape = CollisionShape3D.new()
	var cap := CapsuleShape3D.new()
	cap.radius = 0.35
	cap.height = 1.8
	col_shape.shape = cap
	col_shape.position.y = 0.9
	add_child(col_shape)

	body_pivot = Node3D.new()
	add_child(body_pivot)
	var rng := RandomNumberGenerator.new()
	rng.seed = (display_name + str(peer_id)).hash()
	var shirt := _m(color)
	var pants := _m([Color(0.22, 0.24, 0.28), Color(0.3, 0.27, 0.2), Color(0.2, 0.26, 0.22)][rng.randi() % 3])
	var skin := _m([Color(0.93, 0.78, 0.64), Color(0.8, 0.62, 0.48), Color(0.6, 0.44, 0.32)][rng.randi() % 3])
	var hair := _m([Color(0.15, 0.11, 0.08), Color(0.45, 0.3, 0.15), Color(0.75, 0.62, 0.35), Color(0.1, 0.1, 0.1)][rng.randi() % 4])
	var boot := _m(Color(0.16, 0.12, 0.1))
	var dark := _m(Color(0.06, 0.06, 0.07))
	var bag := _m(Color(0.36, 0.3, 0.2))

	# ноги
	legs.clear()
	for sx in [-1.0, 1.0]:
		var hip := Node3D.new()
		hip.position = Vector3(0.12 * sx, 0.86, 0)
		body_pivot.add_child(hip)
		_part(hip, Vector3(0.17, 0.5, 0.19), Vector3(0, -0.24, 0), pants)
		_part(hip, Vector3(0.15, 0.36, 0.17), Vector3(0, -0.62, 0), pants)
		_part(hip, Vector3(0.17, 0.12, 0.27), Vector3(0, -0.8, 0.04), boot)
		legs.append(hip)
	# корпус
	_part(body_pivot, Vector3(0.48, 0.34, 0.27), Vector3(0, 1.32, 0), shirt)
	_part(body_pivot, Vector3(0.42, 0.26, 0.24), Vector3(0, 1.05, 0), shirt)
	_part(body_pivot, Vector3(0.44, 0.07, 0.26), Vector3(0, 0.9, 0), dark)
	_part(body_pivot, Vector3(0.34, 0.42, 0.14), Vector3(0, 1.22, -0.2), bag)
	_part(body_pivot, Vector3(0.12, 0.1, 0.12), Vector3(0, 1.53, 0), skin)
	for sx in [-1.0, 1.0]:
		_part(body_pivot, Vector3(0.17, 0.15, 0.2), Vector3(0.25 * sx, 1.44, 0), shirt)
		_part(body_pivot, Vector3(0.04, 0.08, 0.06), Vector3(0.19 * sx, 1.74, 0), skin)
	# лямки рюкзака
	for sx in [-1.0, 1.0]:
		_part(body_pivot, Vector3(0.05, 0.36, 0.04), Vector3(0.13 * sx, 1.28, 0.14), bag)
	# голова
	var head := MeshInstance3D.new()
	var sm := SphereMesh.new()
	sm.radius = 0.19
	sm.height = 0.42
	sm.radial_segments = 20
	sm.rings = 12
	head.mesh = sm
	head.position.y = 1.74
	head.material_override = skin
	body_pivot.add_child(head)
	var hair_mi := MeshInstance3D.new()
	var hm := SphereMesh.new()
	hm.radius = 0.205
	hm.height = 0.3
	hm.radial_segments = 20
	hm.rings = 8
	hm.is_hemisphere = true
	hair_mi.mesh = hm
	hair_mi.position = Vector3(0, 1.79, -0.015)
	hair_mi.material_override = hair
	body_pivot.add_child(hair_mi)
	for ex in [-0.07, 0.07]:
		_part(body_pivot, Vector3(0.045, 0.05, 0.03), Vector3(ex, 1.76, 0.175), dark)
	_part(body_pivot, Vector3(0.05, 0.07, 0.05), Vector3(0, 1.7, 0.19), skin)

	# руки: левая для ходьбы, правая (arm) — удар и инструмент
	arm_l = Node3D.new()
	arm_l.position = Vector3(-0.31, 1.45, 0)
	body_pivot.add_child(arm_l)
	_part(arm_l, Vector3(0.13, 0.32, 0.14), Vector3(0, -0.14, 0), shirt)
	_part(arm_l, Vector3(0.11, 0.3, 0.12), Vector3(0, -0.43, 0), skin)
	_part(arm_l, Vector3(0.1, 0.1, 0.11), Vector3(0, -0.6, 0.01), skin)
	arm = Node3D.new()
	arm.position = Vector3(0.31, 1.45, 0)
	body_pivot.add_child(arm)
	_part(arm, Vector3(0.13, 0.32, 0.14), Vector3(0, -0.14, 0), shirt)
	_part(arm, Vector3(0.11, 0.3, 0.12), Vector3(0, -0.43, 0), skin)
	_part(arm, Vector3(0.1, 0.1, 0.11), Vector3(0, -0.6, 0.01), skin)
	tool_mesh = MeshInstance3D.new()
	tool_mesh.position = Vector3(0, -0.56, 0.02)
	tool_mesh.rotation.y = PI
	arm.add_child(tool_mesh)

	label = Label3D.new()
	label.billboard = BaseMaterial3D.BILLBOARD_ENABLED
	label.no_depth_test = true
	label.font_size = 40
	label.outline_size = 10
	label.pixel_size = 0.006
	label.position.y = 2.2
	add_child(label)

	var ms := MultiplayerSynchronizer.new()
	ms.name = "MoveSync"
	ms.replication_interval = 0.05
	var cfg := SceneReplicationConfig.new()
	for p in [".:net_pos", ".:net_yaw", ".:tool", ".:swing"]:
		var np := NodePath(p)
		cfg.add_property(np)
		cfg.property_set_spawn(np, false)
		cfg.property_set_replication_mode(np, SceneReplicationConfig.REPLICATION_MODE_ALWAYS)
	ms.replication_config = cfg
	add_child(ms)

	var ss := MultiplayerSynchronizer.new()
	ss.name = "StateSync"
	ss.replication_interval = 0.1
	var cfg2 := SceneReplicationConfig.new()
	for p in [".:hp", ".:max_hp", ".:alive", ".:kills"]:
		var np := NodePath(p)
		cfg2.add_property(np)
		cfg2.property_set_spawn(np, true)
		cfg2.property_set_replication_mode(np, SceneReplicationConfig.REPLICATION_MODE_ON_CHANGE)
	ss.replication_config = cfg2
	add_child(ss)


func _m(c: Color) -> StandardMaterial3D:
	var m := StandardMaterial3D.new()
	m.albedo_color = c
	m.roughness = 0.9
	return m


static var _mesh_cache := {}
static var _mat_cache := {}


## Скруглённая деталь: капсула (вытянутые части) или эллипсоид (плоские), меши общие.
static func _round_mesh(size: Vector3) -> Array:
	var r := maxf(size.x, size.z) / 2.0
	if size.y >= r * 2.2:
		var key := "c%.2f_%.2f" % [r, size.y]
		if not _mesh_cache.has(key):
			var cm := CapsuleMesh.new()
			cm.radius = r
			cm.height = size.y
			cm.radial_segments = 14
			cm.rings = 4
			_mesh_cache[key] = cm
		return [_mesh_cache[key], Vector3(size.x / (2.0 * r), 1.0, size.z / (2.0 * r))]
	if not _mesh_cache.has("s"):
		var sm := SphereMesh.new()
		sm.radius = 0.5
		sm.height = 1.0
		sm.radial_segments = 14
		sm.rings = 7
		_mesh_cache["s"] = sm
	return [_mesh_cache["s"], size * 1.08]


func _part(parent: Node3D, size: Vector3, pos: Vector3, mat: Material) -> MeshInstance3D:
	var mi := MeshInstance3D.new()
	var rm := _round_mesh(size)
	mi.mesh = rm[0]
	mi.scale = rm[1]
	mi.position = pos
	mi.material_override = mat
	parent.add_child(mi)
	return mi


func _ready() -> void:
	if not is_bot and peer_id == multiplayer.get_unique_id():
		world.set_local(self)
		label.visible = false


func is_local() -> bool:
	return not is_bot and peer_id == multiplayer.get_unique_id()


func cur_tool() -> String:
	if tool != "hand" and int(inv.get(tool, 0)) <= 0:
		return "hand"
	return tool


func _physics_process(delta: float) -> void:
	if not is_multiplayer_authority():
		position = position.lerp(net_pos, clampf(delta * 12.0, 0.0, 1.0))
		yaw = lerp_angle(yaw, net_yaw, clampf(delta * 12.0, 0.0, 1.0))
		body_pivot.rotation.y = yaw
		return
	if world == null or not world.running:
		return
	if not alive:
		velocity = Vector3.ZERO
		net_pos = position
		return

	var dir := Vector3.ZERO
	if is_bot:
		if brain:
			brain.think(delta)
		dir = Vector3(move_input.x, 0, move_input.y)
	else:
		var inp := move_input
		if inp.length() < 0.05:
			inp = _keyboard()
		var cy: float = world.cam_yaw
		var fwd := Vector3(-sin(cy), 0, -cos(cy))
		var right := Vector3(cos(cy), 0, -sin(cy))
		dir = right * inp.x + fwd * inp.y
	if dir.length() > 1.0:
		dir = dir.normalized()

	velocity.x = dir.x * SPEED * speed_mult
	velocity.z = dir.z * SPEED * speed_mult
	if is_on_floor():
		if jump_req:
			velocity.y = JUMP
		elif velocity.y < 0:
			velocity.y = -1.0
	else:
		velocity.y -= GRAVITY * delta
	jump_req = false
	move_and_slide()

	var p2 := Vector2(position.x, position.z)
	if p2.length() > world.HALF - 6:
		p2 = p2.normalized() * (world.HALF - 6)
		position.x = p2.x
		position.z = p2.y
	if position.y < -8.0:
		position = world.random_land()
		velocity = Vector3.ZERO

	if not is_bot:
		yaw = world.cam_yaw + PI   # вид от первого лица: смотрим туда же, куда камера
	elif dir.length() > 0.1:
		yaw = lerp_angle(yaw, atan2(dir.x, dir.z), clampf(delta * 12.0, 0.0, 1.0))
	body_pivot.rotation.y = yaw
	net_pos = position
	net_yaw = yaw


func _keyboard() -> Vector2:
	var v := Vector2.ZERO
	if Input.is_key_pressed(KEY_W):
		v.y += 1
	if Input.is_key_pressed(KEY_S):
		v.y -= 1
	if Input.is_key_pressed(KEY_D):
		v.x += 1
	if Input.is_key_pressed(KEY_A):
		v.x -= 1
	if Input.is_key_pressed(KEY_SPACE):
		jump_req = true
	return v


## Локальный игрок жмёт «Удар»: автонаведение + запрос серверу.
func try_attack() -> void:
	if not alive:
		return
	var t: Dictionary = world.TOOLS[cur_tool()]
	var now := Time.get_ticks_msec() / 1000.0
	if now - _local_cd < t.cd:
		return
	_local_cd = now
	swing += 1
	if world.is_gun(cur_tool()):
		var cam: Camera3D = world.camera
		world.srv_shoot.rpc_id(1, cam.global_position, -cam.global_basis.z)
		return
	var tgt: Dictionary = world.find_target(self, t.range)
	if tgt.is_empty():
		return
	world.srv_action.rpc_id(1, tgt.kind, tgt.id)


func _process(delta: float) -> void:
	if swing != _last_swing:
		_last_swing = swing
		_swing_t = 0.28
	if _swing_t > 0.0:
		_swing_t -= delta
		var k := 1.0 - _swing_t / 0.28
		swing_k = sin(k * PI)
		arm.rotation.x = -swing_k * 1.7
	else:
		swing_k = 0.0
		arm.rotation.x = 0.0
	# ходьба
	var mv := Vector2(position.x - _prev_pos.x, position.z - _prev_pos.z).length() / maxf(delta, 0.001)
	_prev_pos = position
	if mv > 0.4:
		_walk += delta * mv * 1.9
	else:
		_walk = lerpf(_walk, roundf(_walk / PI) * PI, clampf(delta * 8.0, 0.0, 1.0))
	var sw := sin(_walk) * 0.65
	if legs.size() == 2:
		legs[0].rotation.x = sw
		legs[1].rotation.x = -sw
	arm_l.rotation.x = -sw * 0.8
	if _swing_t <= 0.0:
		arm.rotation.x = sw * 0.8

	var ct := cur_tool() if is_multiplayer_authority() else tool
	if ct != _shown_tool:
		_shown_tool = ct
		_set_tool_mesh(ct)

	body_pivot.visible = alive and not is_local()
	col_shape.disabled = not alive

	var txt := ""
	if is_bot:
		txt = "%s [%s]\n♥ %d" % [display_name, world.DIFF_NAMES[diff], int(ceil(hp))]
	else:
		txt = "%s\n♥ %d" % [display_name, int(ceil(hp))]
	if not alive:
		txt = display_name + "\n✝"
	if txt != _label_text:
		_label_text = txt
		label.text = txt
		label.modulate = Color(1, 0.6, 0.5) if is_bot else Color(1, 1, 1)


func _set_tool_mesh(t: String) -> void:
	for c in tool_mesh.get_children():
		c.queue_free()
	if t != "hand":
		tool_mesh.add_child(make_tool(t))


static func _tm(col: Color, metal := false) -> StandardMaterial3D:
	var k := col.to_html() + ("m" if metal else "")
	if not _mat_cache.has(k):
		var m := StandardMaterial3D.new()
		m.albedo_color = col
		m.roughness = 0.4 if metal else 0.8
		m.metallic = 0.6 if metal else 0.0
		_mat_cache[k] = m
	return _mat_cache[k]


static func _box(parent: Node3D, size: Vector3, pos: Vector3, col: Color, rot := Vector3.ZERO, metal := false) -> void:
	var key := "b%s" % size
	if not _mesh_cache.has(key):
		var bm := BoxMesh.new()
		bm.size = size
		_mesh_cache[key] = bm
	var mi := MeshInstance3D.new()
	mi.mesh = _mesh_cache[key]
	mi.position = pos
	mi.rotation = rot
	mi.material_override = _tm(col, metal)
	parent.add_child(mi)


## Цилиндр вдоль -Z (стволы, рукояти, барабан).
static func _cyl(parent: Node3D, r_top: float, r_bot: float, length: float, pos: Vector3, col: Color, seg := 12, metal := false, rot := Vector3(PI / 2, 0, 0)) -> void:
	var key := "y%.3f_%.3f_%.3f_%d" % [r_top, r_bot, length, seg]
	if not _mesh_cache.has(key):
		var cm := CylinderMesh.new()
		cm.top_radius = r_top
		cm.bottom_radius = r_bot
		cm.height = length
		cm.radial_segments = seg
		cm.rings = 1
		_mesh_cache[key] = cm
	var mi := MeshInstance3D.new()
	mi.mesh = _mesh_cache[key]
	mi.position = pos
	mi.rotation = rot
	mi.material_override = _tm(col, metal)
	parent.add_child(mi)


## Модель инструмента: рукоять вдоль -Z (вперёд от руки).
static func make_tool(t: String) -> Node3D:
	var n := Node3D.new()
	var wood := Color(0.5, 0.36, 0.22)
	var wood_d := Color(0.38, 0.26, 0.16)
	var metal := Color(0.7, 0.71, 0.74)
	var stone := Color(0.55, 0.53, 0.5)
	var cord := Color(0.62, 0.55, 0.4)
	match t:
		"axe":
			_cyl(n, 0.022, 0.028, 0.64, Vector3(0, 0, -0.28), wood, 10)
			_cyl(n, 0.034, 0.034, 0.08, Vector3(0, 0, -0.5), cord, 10)
			_box(n, Vector3(0.045, 0.12, 0.13), Vector3(0, 0.07, -0.55), stone.darkened(0.1))
			_box(n, Vector3(0.025, 0.2, 0.09), Vector3(0, 0.12, -0.6), stone, Vector3(0.25, 0, 0))
			_box(n, Vector3(0.012, 0.2, 0.03), Vector3(0, 0.13, -0.655), stone.lightened(0.25), Vector3(0.25, 0, 0))
		"pick":
			_cyl(n, 0.022, 0.028, 0.64, Vector3(0, 0, -0.28), wood, 10)
			_cyl(n, 0.034, 0.034, 0.09, Vector3(0, 0, -0.56), cord, 10)
			_cyl(n, 0.012, 0.035, 0.26, Vector3(0, 0.12, -0.57), stone, 8, false, Vector3(-0.2, 0, 0))
			_cyl(n, 0.035, 0.012, 0.26, Vector3(0, -0.12, -0.57), stone, 8, false, Vector3(0.2, 0, 0))
		"spear":
			_cyl(n, 0.02, 0.024, 1.5, Vector3(0, 0, -0.6), wood, 10)
			_cyl(n, 0.03, 0.03, 0.12, Vector3(0, 0, -1.3), cord, 10)
			_cyl(n, 0.0, 0.045, 0.26, Vector3(0, 0, -1.47), metal, 6, true, Vector3(-PI / 2, 0, 0))
		"revolver":
			var dark := Color(0.2, 0.2, 0.22)
			_box(n, Vector3(0.045, 0.13, 0.065), Vector3(0, -0.06, 0.03), wood_d, Vector3(-0.35, 0, 0))
			_box(n, Vector3(0.05, 0.06, 0.1), Vector3(0, 0.03, -0.03), dark, Vector3.ZERO, true)
			_cyl(n, 0.034, 0.034, 0.07, Vector3(0, 0.035, -0.09), metal, 12, true)
			_cyl(n, 0.014, 0.014, 0.22, Vector3(0, 0.06, -0.23), dark, 10, true)
			_cyl(n, 0.01, 0.01, 0.2, Vector3(0, 0.04, -0.22), dark, 8, true)
			_box(n, Vector3(0.008, 0.018, 0.01), Vector3(0, 0.08, -0.33), dark)
			_cyl(n, 0.022, 0.022, 0.012, Vector3(0, -0.015, -0.04), dark, 12, true, Vector3(0, 0, PI / 2))
		"pm":
			var dk := Color(0.14, 0.14, 0.15)
			_box(n, Vector3(0.04, 0.12, 0.06), Vector3(0, -0.06, 0.03), Color(0.3, 0.22, 0.16), Vector3(-0.2, 0, 0))
			_box(n, Vector3(0.046, 0.05, 0.19), Vector3(0, 0.035, -0.06), dk, Vector3.ZERO, true)
			_box(n, Vector3(0.042, 0.02, 0.17), Vector3(0, 0.005, -0.06), dk.lightened(0.1), Vector3.ZERO, true)
			_cyl(n, 0.009, 0.009, 0.02, Vector3(0, 0.03, -0.16), Color(0.05, 0.05, 0.05), 8)
			_cyl(n, 0.022, 0.022, 0.008, Vector3(0, -0.02, -0.03), dk, 12, true, Vector3(0, 0, PI / 2))
		"ak":
			var dk2 := Color(0.13, 0.13, 0.14)
			var wd := Color(0.55, 0.3, 0.15)
			_box(n, Vector3(0.055, 0.08, 0.36), Vector3(0, 0.04, -0.1), dk2, Vector3.ZERO, true)
			_box(n, Vector3(0.05, 0.03, 0.3), Vector3(0, 0.09, -0.08), dk2.lightened(0.08), Vector3.ZERO, true)
			_box(n, Vector3(0.045, 0.075, 0.28), Vector3(0, 0.0, 0.25), wd, Vector3(0.12, 0, 0))
			_box(n, Vector3(0.05, 0.11, 0.05), Vector3(0, -0.03, 0.38), wd.darkened(0.1), Vector3(0.12, 0, 0))
			_box(n, Vector3(0.06, 0.065, 0.2), Vector3(0, 0.035, -0.38), wd)
			_cyl(n, 0.018, 0.018, 0.17, Vector3(0, 0.09, -0.4), dk2, 10, true)
			_cyl(n, 0.012, 0.012, 0.34, Vector3(0, 0.045, -0.55), dk2, 10, true)
			_cyl(n, 0.017, 0.017, 0.05, Vector3(0, 0.045, -0.72), dk2, 10, true)
			_box(n, Vector3(0.01, 0.04, 0.015), Vector3(0, 0.08, -0.68), dk2)
			_box(n, Vector3(0.035, 0.09, 0.055), Vector3(0, -0.06, -0.17), dk2, Vector3(0.25, 0, 0), true)
			_box(n, Vector3(0.035, 0.09, 0.055), Vector3(0, -0.14, -0.2), dk2, Vector3(0.45, 0, 0), true)
			_box(n, Vector3(0.035, 0.11, 0.045), Vector3(0, -0.06, 0.03), wd.darkened(0.15), Vector3(-0.35, 0, 0))
	return n
