extends Node3D
## Мир: остров, ресурсы, спавн игроков и ботов, серверная логика (урон, добыча, крафт).

const ActorScript := preload("res://scripts/actor.gd")
const BotBrain := preload("res://scripts/bot_brain.gd")
const HUDScript := preload("res://scripts/hud.gd")

const SIZE := 320
const HALF := 160
const TREES := 280
const ROCKS := 170
const RES_HP := {"tree": 20, "rock": 16}
const RESPAWN_RES := 90.0
const RESPAWN_ACTOR := 5.0

const TOOLS := {
	"hand": {"name": "Кулаки", "dmg": 8.0, "wood": 1, "stone": 1, "cd": 0.55, "range": 2.3},
	"axe": {"name": "Топор", "dmg": 16.0, "wood": 4, "stone": 1, "cd": 0.6, "range": 2.6},
	"pick": {"name": "Кирка", "dmg": 14.0, "wood": 1, "stone": 4, "cd": 0.6, "range": 2.6},
	"spear": {"name": "Копьё", "dmg": 30.0, "wood": 1, "stone": 1, "cd": 0.8, "range": 3.2},
	"revolver": {"name": "Револьвер", "dmg": 38.0, "wood": 1, "stone": 1, "cd": 0.75, "range": 2.3, "gun": 50.0},
	"pm": {"name": "ПМ", "dmg": 22.0, "wood": 1, "stone": 1, "cd": 0.28, "range": 2.3, "gun": 45.0},
	"ak": {"name": "АК", "dmg": 17.0, "wood": 1, "stone": 1, "cd": 0.11, "range": 2.3, "gun": 80.0, "auto": true},
}
const TOOL_ORDER := ["hand", "axe", "pick", "spear", "revolver", "pm", "ak"]
const RECIPES := {
	"axe": {"wood": 10, "stone": 5},
	"pick": {"wood": 10, "stone": 10},
	"spear": {"wood": 25},
	"revolver": {"wood": 30, "stone": 25},
	"pm": {"wood": 40, "stone": 40},
	"ak": {"wood": 80, "stone": 70},
}
const WATER_SHADER := preload("res://scripts/water.gdshader")
const DIFF_NAMES := ["", "Новичок", "Лёгкий", "Средний", "Сложный", "Кошмар"]

var main: Node
var noise := FastNoiseLite.new()
var heights := PackedFloat32Array()
var resources: Array = []
var actors_root: Node3D
var spawner: MultiplayerSpawner
var terrain_root: Node3D
var sun: DirectionalLight3D
var env: Environment
var grass_mmi: MultiMeshInstance3D
var tower_pos := Vector3(9999, 0, 9999)
var crates: Array = []   # {"id", "pos", "alive", "node"}
const CRATE_RESPAWN := 120.0
var cam_pivot: Node3D
var spring: SpringArm3D
var camera: Camera3D
var hud: CanvasLayer
var local_actor = null
var running := false
var world_seed := 0
var cam_yaw := 0.0
var cam_pitch := 0.0
var viewmodel: Node3D
var vm_hand: MeshInstance3D
var vm_tool: Node3D
var _vm_shown := "-"
var _bob := 0.0
var _bot_count := 0

var _mat_cache := {}
var _mesh_cache := {}
var preview := false
var _orbit := 0.0


func _ready() -> void:
	actors_root = Node3D.new()
	actors_root.name = "Actors"
	add_child(actors_root)
	spawner = MultiplayerSpawner.new()
	spawner.name = "Spawner"
	add_child(spawner)
	spawner.spawn_path = NodePath("../Actors")
	spawner.spawn_function = _spawn_actor

	sun = DirectionalLight3D.new()
	sun.rotation_degrees = Vector3(-42, 35, 0)
	sun.light_energy = 1.0
	sun.light_color = Color(1.0, 0.94, 0.84)
	sun.shadow_blur = 1.5
	sun.directional_shadow_max_distance = 40.0
	sun.directional_shadow_mode = DirectionalLight3D.SHADOW_PARALLEL_2_SPLITS
	sun.shadow_bias = 0.05
	add_child(sun)

	env = Environment.new()
	env.background_mode = Environment.BG_SKY
	var sky := Sky.new()
	var sm := ProceduralSkyMaterial.new()
	sm.sky_top_color = Color(0.36, 0.52, 0.72)
	sm.sky_horizon_color = Color(0.74, 0.76, 0.74)
	sm.ground_horizon_color = Color(0.74, 0.76, 0.74)
	sm.ground_bottom_color = Color(0.25, 0.3, 0.32)
	sm.sun_angle_max = 20.0
	sky.sky_material = sm
	env.sky = sky
	env.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	env.ambient_light_color = Color(0.62, 0.64, 0.66)
	env.ambient_light_energy = 0.55
	env.tonemap_mode = Environment.TONE_MAPPER_FILMIC
	env.tonemap_exposure = 1.05
	env.adjustment_enabled = true
	env.adjustment_saturation = 1.05
	env.adjustment_contrast = 1.06
	env.fog_enabled = true
	env.fog_light_color = Color(0.74, 0.76, 0.74)
	env.fog_sky_affect = 0.3
	var we := WorldEnvironment.new()
	we.environment = env
	add_child(we)

	cam_pivot = Node3D.new()
	add_child(cam_pivot)
	spring = SpringArm3D.new()
	spring.spring_length = 0.0
	spring.margin = 0.3
	cam_pivot.add_child(spring)
	camera = Camera3D.new()
	camera.near = 0.05
	camera.fov = 75.0
	spring.add_child(camera)
	viewmodel = Node3D.new()
	camera.add_child(viewmodel)
	vm_hand = MeshInstance3D.new()
	var hb := BoxMesh.new()
	hb.size = Vector3(0.08, 0.08, 0.3)
	vm_hand.mesh = hb
	var skin := StandardMaterial3D.new()
	skin.albedo_color = Color(0.9, 0.74, 0.6)
	vm_hand.material_override = skin
	vm_hand.position = Vector3(0, 0, 0.1)
	viewmodel.add_child(vm_hand)
	vm_tool = Node3D.new()
	vm_tool.position = Vector3(0, 0, -0.08)
	viewmodel.add_child(vm_tool)

	hud = HUDScript.new()
	hud.world = self
	add_child(hud)
	hud.visible = false

	multiplayer.peer_connected.connect(_on_peer_connected)
	multiplayer.peer_disconnected.connect(_on_peer_disconnected)
	Settings.changed.connect(_apply_gfx)
	_apply_gfx()


# ---------------------------------------------------------------- графика

func _apply_gfx() -> void:
	sun.shadow_enabled = Settings.shadows
	camera.far = Settings.view + 20.0
	env.fog_density = 0.4 / maxf(Settings.view, 30.0)
	if running:
		_build_grass()


func _vmat() -> StandardMaterial3D:
	if _mat_cache.has("_vc"):
		return _mat_cache["_vc"]
	var m := StandardMaterial3D.new()
	m.vertex_color_use_as_albedo = true
	m.roughness = 0.95
	_mat_cache["_vc"] = m
	return m


## Низкополигональный «комок» с шумом и плоскими гранями: камни и кроны.
func _blob(key: String, radius: float, height: float, seg: int, rings: int, amp: float, freq: float, col_a: Color, col_b: Color, moss := Color(0, 0, 0, 0)) -> ArrayMesh:
	if _mesh_cache.has(key):
		return _mesh_cache[key]
	var sp := SphereMesh.new()
	sp.radius = radius
	sp.height = height
	sp.radial_segments = seg
	sp.rings = rings
	var arr := sp.get_mesh_arrays()
	var verts: PackedVector3Array = arr[Mesh.ARRAY_VERTEX]
	var idx: PackedInt32Array = arr[Mesh.ARRAY_INDEX]
	var nz := FastNoiseLite.new()
	nz.seed = key.hash()
	nz.frequency = freq
	var cn := FastNoiseLite.new()
	cn.seed = key.hash() + 1
	cn.frequency = 1.3
	for i in verts.size():
		var v := verts[i]
		var k := 1.0 + nz.get_noise_3dv(v) * amp
		verts[i] = v * k
	var st := SurfaceTool.new()
	st.begin(Mesh.PRIMITIVE_TRIANGLES)
	for t in range(0, idx.size(), 3):
		var a := verts[idx[t]]
		var b := verts[idx[t + 1]]
		var c := verts[idx[t + 2]]
		var mid := (a + b + c) / 3.0
		var n := (b - a).cross(c - a).normalized()
		var col := col_a.lerp(col_b, cn.get_noise_3dv(mid) * 0.5 + 0.5)
		if moss.a > 0.0 and mid.y > height * 0.22:
			col = col.lerp(moss, 0.55)
		st.set_color(col)
		st.add_vertex(a)
		st.add_vertex(b)
		st.add_vertex(c)
	st.generate_normals()
	var m := st.commit()
	_mesh_cache[key] = m
	return m


func _mat(key: String, col: Color) -> StandardMaterial3D:
	if _mat_cache.has(key):
		return _mat_cache[key]
	var m := StandardMaterial3D.new()
	m.albedo_color = col
	m.roughness = 0.95
	_mat_cache[key] = m
	return m


# ---------------------------------------------------------------- генерация

func height_at(x: float, z: float) -> float:
	if heights.is_empty():
		return 0.0
	var fx := clampf(x + HALF, 0.0, SIZE - 0.001)
	var fz := clampf(z + HALF, 0.0, SIZE - 0.001)
	var ix := int(fx)
	var iz := int(fz)
	var tx := fx - ix
	var tz := fz - iz
	var w := SIZE + 1
	var h00 := heights[iz * w + ix]
	var h10 := heights[iz * w + ix + 1]
	var h01 := heights[(iz + 1) * w + ix]
	var h11 := heights[(iz + 1) * w + ix + 1]
	return lerpf(lerpf(h00, h10, tx), lerpf(h01, h11, tx), tz)


func _raw_h(x: float, z: float) -> float:
	var d := Vector2(x, z).length() / HALF
	var base := noise.get_noise_2d(x, z) * 5.0 + 3.0
	return base - smoothstep(0.55, 1.0, d) * 11.0


func _ground_color(h: float, v: float) -> Color:
	var sand := Color(0.66, 0.6, 0.45)
	var grass := Color(0.3, 0.45, 0.23).lerp(Color(0.38, 0.5, 0.26), v * 0.5 + 0.5)
	var rock := Color(0.48, 0.48, 0.44)
	if h < 0.6:
		return sand
	if h < 1.4:
		return sand.lerp(grass, (h - 0.6) / 0.8)
	if h > 5.5:
		return grass.lerp(rock, clampf((h - 5.5) / 2.0, 0.0, 1.0))
	return grass


func generate(s: int) -> void:
	_clear_world()
	world_seed = s
	noise.seed = s
	noise.frequency = 0.018
	noise.fractal_octaves = 3
	var w := SIZE + 1
	heights.resize(w * w)
	for z in w:
		for x in w:
			heights[z * w + x] = _raw_h(x - HALF, z - HALF)

	terrain_root = Node3D.new()
	terrain_root.name = "Terrain"
	add_child(terrain_root)

	# меш земли (шаг 2 м — легче для слабых телефонов), цвет по вершинам, сглаженные нормали
	var st := SurfaceTool.new()
	st.begin(Mesh.PRIMITIVE_TRIANGLES)
	var step := 1 if Settings.view >= 200.0 else 2
	var n := SIZE / step + 1
	var cn := FastNoiseLite.new()
	cn.seed = s + 3
	cn.frequency = 0.08
	for zi in n:
		for xi in n:
			var x := xi * step
			var z := zi * step
			var h := heights[z * w + x]
			var hx := heights[z * w + mini(x + step, SIZE)] - heights[z * w + maxi(x - step, 0)]
			var hz := heights[mini(z + step, SIZE) * w + x] - heights[maxi(z - step, 0) * w + x]
			var slope := Vector2(hx, hz).length() / (2.0 * step)
			var c := _ground_color(h, cn.get_noise_2d(x, z))
			# склоны — камень и земля, пятна сухой травы, мокрый песок у воды
			c = c.lerp(Color(0.42, 0.4, 0.36), smoothstep(0.45, 0.9, slope))
			var patch := cn.get_noise_2d(x * 0.35 + 100.0, z * 0.35)
			if h > 1.4:
				c = c.lerp(Color(0.5, 0.5, 0.3), smoothstep(0.25, 0.6, patch) * 0.5)
				c = c.lerp(Color(0.36, 0.3, 0.22), smoothstep(0.35, 0.7, -patch) * 0.35)
			elif h < 0.25:
				c = c.darkened(0.18)
			st.set_color(c)
			st.add_vertex(Vector3(x - HALF, h, z - HALF))
	for zi in n - 1:
		for xi in n - 1:
			var i0 := zi * n + xi
			st.add_index(i0)
			st.add_index(i0 + 1)
			st.add_index(i0 + n)
			st.add_index(i0 + 1)
			st.add_index(i0 + n + 1)
			st.add_index(i0 + n)
	st.generate_normals()
	var tm := StandardMaterial3D.new()
	tm.vertex_color_use_as_albedo = true
	tm.roughness = 1.0
	var terrain := MeshInstance3D.new()
	terrain.mesh = st.commit()
	terrain.material_override = tm
	terrain_root.add_child(terrain)

	var body := StaticBody3D.new()
	var cs := CollisionShape3D.new()
	var hs := HeightMapShape3D.new()
	hs.map_width = w
	hs.map_depth = w
	hs.map_data = heights
	cs.shape = hs
	body.add_child(cs)
	terrain_root.add_child(body)

	var water := MeshInstance3D.new()
	var pm := PlaneMesh.new()
	pm.size = Vector2(1100, 1100)
	water.mesh = pm
	pm.subdivide_width = 60
	pm.subdivide_depth = 60
	var wm := ShaderMaterial.new()
	wm.shader = WATER_SHADER
	water.material_override = wm
	water.position.y = -0.1
	terrain_root.add_child(water)

	_build_tower(s)
	# ресурсы
	var rng := RandomNumberGenerator.new()
	rng.seed = s
	resources.clear()
	var placed: Array = []
	var tries := 0
	while resources.size() < TREES + ROCKS and tries < 20000:
		tries += 1
		var t := "tree" if resources.size() < TREES else "rock"
		var x := rng.randf_range(-HALF + 8, HALF - 8)
		var z := rng.randf_range(-HALF + 8, HALF - 8)
		if Vector2(x - tower_pos.x, z - tower_pos.z).length() < 10.0:
			continue
		var h := height_at(x, z)
		if h < 1.1:
			continue
		var ok := true
		for p in placed:
			if Vector2(x, z).distance_to(p) < 3.2:
				ok = false
				break
		if not ok:
			continue
		placed.append(Vector2(x, z))
		var sc := rng.randf_range(0.8, 1.3)
		var r := {"id": resources.size(), "type": t, "item": "wood" if t == "tree" else "stone",
			"pos": Vector3(x, h, z), "hp": RES_HP[t], "alive": true, "node": null, "scale": sc}
		r.node = _make_res_node(r)
		resources.append(r)
	running = true
	_build_grass()


func _make_res_node(r: Dictionary) -> StaticBody3D:
	var b := StaticBody3D.new()
	b.position = r.pos
	b.scale = Vector3.ONE * float(r.scale)
	var cs := CollisionShape3D.new()
	var sh := CylinderShape3D.new()
	var rr := RandomNumberGenerator.new()
	rr.seed = int(r.id) * 7919 + world_seed
	if r.type == "tree":
		sh.radius = 0.35
		sh.height = 3.0
		cs.position.y = 1.5
		b.rotation.y = rr.randf() * TAU
		var leafy := rr.randf() < 0.4
		var trunk := MeshInstance3D.new()
		var cm := CylinderMesh.new()
		cm.top_radius = 0.14 if leafy else 0.12
		cm.bottom_radius = 0.3
		cm.height = 2.6 if leafy else 3.2
		cm.radial_segments = 7
		cm.rings = 2
		trunk.mesh = cm
		trunk.position.y = cm.height / 2.0
		trunk.rotation = Vector3(rr.randf_range(-0.05, 0.05), 0, rr.randf_range(-0.05, 0.05))
		trunk.material_override = _mat("trunk", Color(0.33, 0.24, 0.17))
		b.add_child(trunk)
		# корни
		for k in 3:
			var root := MeshInstance3D.new()
			var rm := CylinderMesh.new()
			rm.top_radius = 0.06
			rm.bottom_radius = 0.13
			rm.height = 0.7
			rm.radial_segments = 5
			rm.rings = 1
			root.mesh = rm
			var ang := k * TAU / 3.0 + rr.randf()
			root.position = Vector3(sin(ang) * 0.32, 0.12, cos(ang) * 0.32)
			root.rotation = Vector3(cos(ang) * 1.1, 0, -sin(ang) * 1.1)
			root.material_override = _mat("trunk", Color(0.33, 0.24, 0.17))
			b.add_child(root)
		if leafy:
			var greens := [[Color(0.27, 0.45, 0.2), Color(0.38, 0.55, 0.24)], [Color(0.33, 0.47, 0.18), Color(0.45, 0.56, 0.22)]]
			var g: Array = greens[rr.randi() % 2]
			var blobs := [Vector3(0, 3.1, 0), Vector3(0.75, 2.6, 0.2), Vector3(-0.7, 2.7, -0.25), Vector3(0.1, 2.5, 0.75), Vector3(-0.1, 2.55, -0.7)]
			for bi in blobs.size():
				var leaf := MeshInstance3D.new()
				leaf.mesh = _blob("leaf%d_%d" % [rr.randi() % 3, greens.find(g)], 1.0, 1.8, 9, 5, 0.25, 1.4, g[0], g[1])
				leaf.position = blobs[bi]
				leaf.scale = Vector3.ONE * (1.15 if bi == 0 else rr.randf_range(0.7, 0.9))
				leaf.rotation.y = rr.randf() * TAU
				leaf.material_override = _vmat()
				b.add_child(leaf)
		else:
			var tint: int = rr.randi() % 3
			var base_col: Color = [Color(0.17, 0.33, 0.2), Color(0.2, 0.37, 0.19), Color(0.15, 0.3, 0.22)][tint]
			var tiers := 4
			for i in tiers:
				var crown := MeshInstance3D.new()
				var cc := CylinderMesh.new()
				cc.top_radius = 0.05
				cc.bottom_radius = 1.65 - i * 0.36
				cc.height = 1.5 - i * 0.12
				cc.radial_segments = 9
				cc.rings = 1
				crown.mesh = cc
				crown.position = Vector3(rr.randf_range(-0.05, 0.05), 1.7 + i * 0.8, rr.randf_range(-0.05, 0.05))
				crown.rotation.y = rr.randf() * TAU
				crown.material_override = _mat("pine%d_%d" % [tint, i], base_col.lightened(i * 0.05))
				b.add_child(crown)
			var tip := MeshInstance3D.new()
			var tc := CylinderMesh.new()
			tc.top_radius = 0.0
			tc.bottom_radius = 0.5
			tc.height = 1.0
			tc.radial_segments = 7
			tc.rings = 1
			tip.mesh = tc
			tip.position.y = 1.7 + tiers * 0.8
			tip.material_override = _mat("pine%d_%d" % [tint, tiers], base_col.lightened(tiers * 0.05))
			b.add_child(tip)
	else:
		sh.radius = 0.9
		sh.height = 1.2
		cs.position.y = 0.4
		var rock := MeshInstance3D.new()
		var vi := int(r.id) % 6
		var warm := Color(0.42, 0.38, 0.33) if vi % 2 == 0 else Color(0.35, 0.36, 0.37)
		rock.mesh = _blob("rock%d" % vi, 1.0, 1.5 + vi * 0.08, 12, 8, 0.26 + vi * 0.03, 0.8 + vi * 0.15, warm.darkened(0.15), warm.lightened(0.18), Color(0.3, 0.38, 0.22))
		rock.material_override = _vmat()
		rock.position.y = 0.45
		rock.rotation = Vector3(rr.randf_range(-0.15, 0.15), rr.randf() * TAU, rr.randf_range(-0.15, 0.15))
		rock.scale = Vector3(rr.randf_range(0.9, 1.2), rr.randf_range(0.85, 1.15), rr.randf_range(0.85, 1.1))
		b.add_child(rock)
		# кластер: рядом ещё 1–2 валуна поменьше
		if rr.randf() < 0.45:
			for k in rr.randi_range(1, 2):
				var sub := MeshInstance3D.new()
				sub.mesh = _blob("rock%d" % ((vi + k + 1) % 6), 1.0, 1.4, 9, 6, 0.3, 1.1, Color(0.36, 0.35, 0.33), Color(0.52, 0.5, 0.46), Color(0.3, 0.38, 0.22))
				sub.material_override = _vmat()
				var a2 := rr.randf() * TAU
				sub.position = Vector3(sin(a2) * 1.05, 0.15, cos(a2) * 1.05)
				sub.scale = Vector3.ONE * rr.randf_range(0.4, 0.6)
				sub.rotation.y = rr.randf() * TAU
				b.add_child(sub)
		# мелкие камни рядом
		for k in 2:
			var pebble := MeshInstance3D.new()
			pebble.mesh = _blob("pebble%d" % k, 0.3, 0.4, 7, 4, 0.3, 2.0, Color(0.38, 0.37, 0.35), Color(0.5, 0.48, 0.45))
			pebble.material_override = _vmat()
			var ang := rr.randf() * TAU
			pebble.position = Vector3(sin(ang) * 1.25, 0.02, cos(ang) * 1.25)
			b.add_child(pebble)
	cs.shape = sh
	b.add_child(cs)
	# оптимизация: дальние детали не рисуются, мелочь — только вблизи
	var far: float = Settings.view * 0.95
	for c in b.get_children():
		if c is GeometryInstance3D:
			var small: bool = c.get_aabb().size.length() * c.scale.x < 1.6
			c.visibility_range_end = 35.0 if small else far
			c.visibility_range_end_margin = 4.0
			if small:
				c.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	terrain_root.add_child(b)
	return b


func _build_grass() -> void:
	if grass_mmi:
		grass_mmi.queue_free()
		grass_mmi = null
	if Settings.grass <= 0 or terrain_root == null:
		return
	var blade := CylinderMesh.new()
	blade.top_radius = 0.0
	blade.bottom_radius = 0.06
	blade.height = 0.38
	blade.radial_segments = 3
	blade.rings = 1
	var mm := MultiMesh.new()
	mm.transform_format = MultiMesh.TRANSFORM_3D
	mm.use_colors = true
	mm.mesh = blade
	mm.instance_count = Settings.grass
	var rng := RandomNumberGenerator.new()
	rng.seed = world_seed + 7
	var i := 0
	var tries := 0
	while i < Settings.grass and tries < Settings.grass * 6:
		tries += 1
		var x := rng.randf_range(-HALF, HALF)
		var z := rng.randf_range(-HALF, HALF)
		var h := height_at(x, z)
		if h < 1.0 or h > 6.0:
			continue
		var sc := rng.randf_range(0.7, 1.5)
		var bs := Basis(Vector3.UP, rng.randf() * TAU).rotated(Vector3(1, 0, 0), rng.randf_range(-0.25, 0.25)).scaled(Vector3(sc, sc * rng.randf_range(0.8, 1.4), sc))
		var tf := Transform3D(bs, Vector3(x, h + 0.2, z))
		mm.set_instance_transform(i, tf)
		mm.set_instance_color(i, Color(0.27, 0.42, 0.2).lerp(Color(0.38, 0.5, 0.24), rng.randf()))
		i += 1
	mm.visible_instance_count = i
	grass_mmi = MultiMeshInstance3D.new()
	grass_mmi.multimesh = mm
	var gm := StandardMaterial3D.new()
	gm.vertex_color_use_as_albedo = true
	gm.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	grass_mmi.material_override = gm
	grass_mmi.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	grass_mmi.visibility_range_end = minf(Settings.view, 90.0)
	terrain_root.add_child(grass_mmi)
	_scatter("bush", Settings.grass / 12, rng)
	_scatter("flower", Settings.grass / 6, rng)


## Кусты и цветы одним MultiMesh на вид (1 вызов отрисовки).
func _scatter(kind: String, count: int, rng: RandomNumberGenerator) -> void:
	if count <= 0:
		return
	var mesh: Mesh
	if kind == "bush":
		var sp := SphereMesh.new()
		sp.radius = 0.55
		sp.height = 0.8
		sp.radial_segments = 7
		sp.rings = 3
		mesh = sp
	else:
		var fl := SphereMesh.new()
		fl.radius = 0.07
		fl.height = 0.12
		fl.radial_segments = 5
		fl.rings = 2
		mesh = fl
	var mm := MultiMesh.new()
	mm.transform_format = MultiMesh.TRANSFORM_3D
	mm.use_colors = true
	mm.mesh = mesh
	mm.instance_count = count
	var i := 0
	var tries := 0
	var cols := [Color(0.95, 0.9, 0.3), Color(0.95, 0.95, 0.95), Color(0.85, 0.35, 0.45), Color(0.55, 0.5, 0.95)]
	while i < count and tries < count * 6:
		tries += 1
		var x := rng.randf_range(-HALF, HALF)
		var z := rng.randf_range(-HALF, HALF)
		var h := height_at(x, z)
		if h < 1.2 or h > 6.5:
			continue
		var sc := rng.randf_range(0.7, 1.5)
		var y := h + (0.18 if kind == "bush" else 0.25)
		mm.set_instance_transform(i, Transform3D(Basis(Vector3.UP, rng.randf() * TAU).scaled(Vector3(sc, sc * rng.randf_range(0.7, 1.0), sc)), Vector3(x, y, z)))
		if kind == "bush":
			mm.set_instance_color(i, Color(0.2, 0.36, 0.16).lerp(Color(0.32, 0.46, 0.2), rng.randf()))
		else:
			mm.set_instance_color(i, cols[rng.randi() % cols.size()])
		i += 1
	mm.visible_instance_count = i
	var mi := MultiMeshInstance3D.new()
	mi.multimesh = mm
	var m := StandardMaterial3D.new()
	m.vertex_color_use_as_albedo = true
	m.roughness = 0.95
	if kind == "flower":
		m.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	mi.material_override = m
	mi.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	mi.visibility_range_end = minf(Settings.view, 110.0 if kind == "bush" else 50.0)
	terrain_root.add_child(mi)


func _clear_world() -> void:
	running = false
	if terrain_root:
		terrain_root.queue_free()
		terrain_root = null
	grass_mmi = null
	resources.clear()
	heights = PackedFloat32Array()


func random_land() -> Vector3:
	for i in 200:
		var x := randf_range(-HALF + 12, HALF - 12)
		var z := randf_range(-HALF + 12, HALF - 12)
		var h := height_at(x, z)
		if h > 1.2:
			return Vector3(x, h + 1.5, z)
	return Vector3(0, 10, 0)


# ---------------------------------------------------------------- старт / выход

func start_server(bots: Array) -> void:
	preview = false
	_show_hud()
	generate(randi())
	_bot_count = 0
	spawn_player(1, Settings.player_name)
	for b in bots:
		spawn_bot(int(b.get("diff", 3)))


func start_client() -> void:
	preview = false
	_show_hud()
	hud.feed("Подключено. Загружаю остров…")


func _show_hud() -> void:
	hud.visible = true
	hud.on_start()


func reset() -> void:
	for c in actors_root.get_children():
		c.queue_free()
	local_actor = null
	hud.actor = null
	_clear_world()
	hud.visible = false
	preview = false
	Input.mouse_mode = Input.MOUSE_MODE_VISIBLE


func spawn_player(peer: int, nm: String) -> void:
	var d := {"id": "P%d" % peer, "peer": peer, "nm": nm, "bot": false, "diff": 0,
		"pos": random_land(), "hue": randf()}
	spawner.spawn(d)
	var a = actors_root.get_node_or_null(d.id)
	if a:
		send_inv(a)


func spawn_bot(diff: int) -> void:
	_bot_count += 1
	var d := {"id": "B%d" % _bot_count, "peer": 1, "nm": "Бот %d" % _bot_count, "bot": true,
		"diff": clampi(diff, 1, 5), "pos": random_land(), "hue": randf()}
	spawner.spawn(d)


func _spawn_actor(d: Dictionary) -> Node:
	var a = ActorScript.new()
	a.name = d.id
	a.setup(d, self)
	if d.bot and multiplayer.is_server():
		a.brain = BotBrain.new(a, self)
	return a


func set_local(a) -> void:
	local_actor = a
	cam_yaw = a.yaw + PI
	cam_pitch = 0.0
	spring.clear_excluded_objects()
	spring.add_excluded_object(a.get_rid())
	camera.current = true
	hud.bind(a)


func _on_peer_connected(id: int) -> void:
	if not multiplayer.is_server() or not running:
		return
	var dead := []
	for r in resources:
		if not r.alive:
			dead.append(r.id)
	cl_setup.rpc_id(id, world_seed, dead)


func _on_peer_disconnected(id: int) -> void:
	if not multiplayer.is_server():
		return
	var a = actors_root.get_node_or_null("P%d" % id)
	if a:
		feed_all("%s вышел" % a.display_name)
		a.queue_free()


# ---------------------------------------------------------------- RPC

@rpc("authority", "call_remote", "reliable")
func cl_setup(s: int, dead: Array) -> void:
	generate(s)
	for id in dead:
		_set_res(int(id), false)
	srv_join.rpc_id(1, Settings.player_name)


@rpc("any_peer", "call_local", "reliable")
func srv_join(nm: String) -> void:
	if not multiplayer.is_server():
		return
	var id := _sender()
	if actors_root.has_node("P%d" % id):
		return
	nm = nm.strip_edges().substr(0, 16)
	if nm == "":
		nm = "Игрок"
	spawn_player(id, nm)
	feed_all("%s зашёл на остров" % nm)


@rpc("any_peer", "call_local", "reliable")
func srv_action(kind: String, target: String) -> void:
	if not multiplayer.is_server():
		return
	var a = actors_root.get_node_or_null("P%d" % _sender())
	if a == null or not a.alive:
		return
	var t: Dictionary = TOOLS[a.cur_tool()]
	var now := Time.get_ticks_msec() / 1000.0
	if now - a.last_hit < t.cd * 0.75:
		return
	a.last_hit = now
	do_action(a, kind, target)


@rpc("any_peer", "call_local", "reliable")
func srv_craft(item: String) -> void:
	if not multiplayer.is_server():
		return
	var a = actors_root.get_node_or_null("P%d" % _sender())
	if a:
		server_craft(a, item)


@rpc("authority", "call_local", "reliable")
func res_set(id: int, alive: bool) -> void:
	_set_res(id, alive)


@rpc("authority", "call_local", "reliable")
func cl_inv(inv: Dictionary) -> void:
	if local_actor:
		local_actor.inv = inv
		hud.refresh()


@rpc("authority", "call_local", "reliable")
func cl_feed(text: String) -> void:
	hud.feed(text)


@rpc("authority", "call_local", "reliable")
func cl_respawn(pos: Vector3) -> void:
	if local_actor:
		local_actor.position = pos
		local_actor.velocity = Vector3.ZERO


func _sender() -> int:
	var id := multiplayer.get_remote_sender_id()
	return 1 if id == 0 else id


func _set_res(id: int, alive: bool) -> void:
	if id < 0 or id >= resources.size():
		return
	var r: Dictionary = resources[id]
	r.alive = alive
	if alive:
		r.hp = RES_HP[r.type]
	var n: StaticBody3D = r.node
	if n:
		n.visible = alive
		n.process_mode = Node.PROCESS_MODE_INHERIT if alive else Node.PROCESS_MODE_DISABLED
		for c in n.get_children():
			if c is CollisionShape3D:
				c.set_deferred("disabled", not alive)


# ---------------------------------------------------------------- серверная логика

func feed_all(text: String) -> void:
	cl_feed.rpc(text)


func send_inv(a) -> void:
	if a.is_bot:
		return
	cl_inv.rpc_id(a.peer_id, a.inv)


func do_action(a, kind: String, target: String) -> void:
	var t: Dictionary = TOOLS[a.cur_tool()]
	if kind == "crate":
		_open_crate(a, int(target))
		return
	if kind == "res":
		var id := int(target)
		if id < 0 or id >= resources.size():
			return
		var r: Dictionary = resources[id]
		if not r.alive:
			return
		var p: Vector3 = r.pos
		if Vector2(a.position.x - p.x, a.position.z - p.z).length() > t.range + 2.0:
			return
		var amount := mini(int(t[r.item]), int(r.hp))
		r.hp -= amount
		a.inv[r.item] = int(a.inv.get(r.item, 0)) + amount
		send_inv(a)
		if r.hp <= 0:
			res_set.rpc(id, false)
			get_tree().create_timer(RESPAWN_RES).timeout.connect(func():
				if running and id < resources.size():
					res_set.rpc(id, true))
	elif kind == "hit":
		var v = actors_root.get_node_or_null(target)
		if v == null or v == a or not v.alive:
			return
		if a.position.distance_to(v.position) > t.range + 2.0:
			return
		damage(v, t.dmg * a.dmg_mult, a)


func damage(v, dmg: float, by) -> void:
	v.hp = maxf(0.0, v.hp - dmg)
	v.last_dmg = Time.get_ticks_msec() / 1000.0
	if v.hp <= 0.0:
		kill(v, by)


func kill(v, by) -> void:
	v.alive = false
	if by:
		by.kills += 1
		for item in ["wood", "stone"]:
			var half := int(v.inv.get(item, 0)) / 2
			by.inv[item] = int(by.inv.get(item, 0)) + half
			v.inv[item] = 0
		send_inv(by)
		feed_all("%s убил(а) %s" % [by.display_name, v.display_name])
	send_inv(v)
	var vname: String = v.name
	get_tree().create_timer(RESPAWN_ACTOR).timeout.connect(func():
		var x = actors_root.get_node_or_null(vname)
		if x == null:
			return
		var pos := random_land()
		x.hp = x.max_hp
		x.alive = true
		if x.is_bot:
			x.position = pos
			x.velocity = Vector3.ZERO
		else:
			cl_respawn.rpc_id(x.peer_id, pos))


func can_craft(a, item: String) -> bool:
	if not RECIPES.has(item) or int(a.inv.get(item, 0)) > 0:
		return false
	var rec: Dictionary = RECIPES[item]
	for k in rec:
		if int(a.inv.get(k, 0)) < int(rec[k]):
			return false
	return true


func server_craft(a, item: String) -> bool:
	if not can_craft(a, item):
		return false
	var rec: Dictionary = RECIPES[item]
	for k in rec:
		a.inv[k] = int(a.inv[k]) - int(rec[k])
	a.inv[item] = 1
	send_inv(a)
	return true


func find_target(a, rng: float) -> Dictionary:
	var fwd := Vector3(sin(a.yaw), 0, cos(a.yaw))
	var best := {}
	var best_score := 1e9
	for o in actors_root.get_children():
		if o == a or not o.alive:
			continue
		var dv: Vector3 = o.position - a.position
		dv.y = 0
		var dist := dv.length()
		if dist > rng + 0.4:
			continue
		var score := dist - fwd.dot(dv.normalized()) * 1.5 - 1.0
		if score < best_score:
			best_score = score
			best = {"kind": "hit", "id": str(o.name), "pos": o.position}
	for cr in crates:
		if not cr.alive:
			continue
		var cv: Vector3 = cr.pos - a.position
		if absf(cv.y) > 2.2:
			continue
		cv.y = 0
		if cv.length() > rng + 0.7:
			continue
		var cscore := cv.length() - fwd.dot(cv.normalized()) * 1.5 - 0.5
		if cscore < best_score:
			best_score = cscore
			best = {"kind": "crate", "id": str(cr.id), "pos": cr.pos}
	for r in resources:
		if not r.alive:
			continue
		var p: Vector3 = r.pos
		var dv := Vector3(p.x - a.position.x, 0, p.z - a.position.z)
		var reach := rng + (0.9 if r.type == "rock" else 0.4) * float(r.scale)
		var dist := dv.length()
		if dist > reach:
			continue
		var score := dist - fwd.dot(dv.normalized()) * 1.5
		if score < best_score:
			best_score = score
			best = {"kind": "res", "id": str(r.id), "pos": p}
	return best


func _physics_process(delta: float) -> void:
	if not running:
		return
	if multiplayer.multiplayer_peer and multiplayer.is_server():
		var now := Time.get_ticks_msec() / 1000.0
		for a in actors_root.get_children():
			if a.alive and a.hp < a.max_hp and now - a.last_dmg > 6.0:
				a.hp = minf(a.max_hp, a.hp + 4.0 * delta)


func start_preview() -> void:
	reset()
	preview = true
	generate(20251205)
	viewmodel.visible = false
	camera.current = true


func _process(_delta: float) -> void:
	if preview and local_actor == null:
		_orbit += _delta * 0.04
		cam_pivot.position = Vector3(sin(_orbit) * 110.0, 22.0, cos(_orbit) * 110.0)
		cam_pivot.rotation = Vector3(-0.2, _orbit + 0.35, 0)
		return
	if local_actor and is_instance_valid(local_actor):
		cam_pivot.position = local_actor.position + Vector3(0, 1.62, 0)
		cam_pivot.rotation = Vector3(cam_pitch, cam_yaw, 0)
		_update_viewmodel(_delta)


func _update_viewmodel(delta: float) -> void:
	var a = local_actor
	viewmodel.visible = a.alive
	var t: String = a.cur_tool()
	if t != _vm_shown:
		_vm_shown = t
		for c in vm_tool.get_children():
			c.queue_free()
		if t != "hand":
			vm_tool.add_child(ActorScript.make_tool(t))
	var spd := Vector2(a.velocity.x, a.velocity.z).length()
	if spd > 0.5 and a.is_on_floor():
		_bob += delta * spd * 1.8
	var bob := Vector3(sin(_bob) * 0.015, -absf(cos(_bob)) * 0.02, 0)
	# взмах: поворот кисти вниз-вперёд
	var swing: float = a.swing_k * 1.7
	viewmodel.scale = Vector3.ONE * 0.7
	viewmodel.position = Vector3(0.3, -0.27, -0.62) + bob + Vector3(0, -swing * 0.04, -swing * 0.08)
	viewmodel.rotation = Vector3(0.15 - swing * 0.9, 0.12, 0.05)


# ---------------------------------------------------------------- оружие

func is_gun(t: String) -> bool:
	return TOOLS.has(t) and TOOLS[t].has("gun")


@rpc("any_peer", "call_local", "reliable")
func srv_shoot(origin: Vector3, dir: Vector3) -> void:
	if not multiplayer.is_server():
		return
	var a = actors_root.get_node_or_null("P%d" % _sender())
	if a == null or not a.alive or not is_gun(a.cur_tool()):
		return
	var now := Time.get_ticks_msec() / 1000.0
	if now - a.last_hit < float(TOOLS[a.cur_tool()].cd) * 0.75:
		return
	a.last_hit = now
	if origin.distance_to(a.position) > 4.0:
		origin = a.position + Vector3(0, 1.6, 0)
	shoot(a, origin, dir)


## Выстрел (только сервер): луч против игроков и рельефа.
func shoot(a, origin: Vector3, dir: Vector3) -> void:
	var t: Dictionary = TOOLS[a.cur_tool()]
	dir = dir.normalized()
	var rng: float = t.gun
	# рельеф
	var stop := rng
	var d := 1.0
	while d < rng:
		var p := origin + dir * d
		if p.y < height_at(p.x, p.z):
			stop = d
			break
		d += 1.0
	var best = null
	var best_t := stop
	var head := false
	for o in actors_root.get_children():
		if o == a or not o.alive:
			continue
		var c: Vector3 = o.position + Vector3(0, 0.95, 0)
		var tt := (c - origin).dot(dir)
		if tt <= 0.0 or tt >= best_t:
			continue
		var q := origin + dir * tt
		var flat := Vector2(q.x - c.x, q.z - c.z).length()
		var dy: float = q.y - o.position.y
		if flat < 0.42 and dy > -0.05 and dy < 1.9:
			best = o
			best_t = tt
			head = dy > 1.5
	var end := origin + dir * best_t
	cl_tracer.rpc(origin, end)
	if best:
		damage(best, float(t.dmg) * (1.6 if head else 1.0), a)


@rpc("authority", "call_local", "unreliable")
func cl_tracer(from: Vector3, to: Vector3) -> void:
	var mi := MeshInstance3D.new()
	var bm := BoxMesh.new()
	var len := from.distance_to(to)
	if len < 0.5:
		return
	bm.size = Vector3(0.025, 0.025, len)
	mi.mesh = bm
	var m := StandardMaterial3D.new()
	m.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	m.albedo_color = Color(1, 0.85, 0.45)
	mi.material_override = m
	add_child(mi)
	mi.global_position = (from + to) / 2.0
	mi.look_at(to, Vector3.UP if absf((to - from).normalized().y) < 0.99 else Vector3.RIGHT)
	get_tree().create_timer(0.06).timeout.connect(mi.queue_free)


## Картинка острова для карты.
func map_image() -> ImageTexture:
	var n := 192
	var img := Image.create(n, n, false, Image.FORMAT_RGB8)
	for y in n:
		for x in n:
			var wx := (x + 0.5) / n * SIZE - HALF
			var wz := (y + 0.5) / n * SIZE - HALF
			var h := height_at(wx, wz)
			var c: Color
			if h < -0.1:
				c = Color(0.16, 0.36, 0.48).lerp(Color(0.08, 0.2, 0.3), clampf(-h / 8.0, 0, 1))
			elif h < 0.8:
				c = Color(0.76, 0.7, 0.52)
			else:
				c = Color(0.32, 0.47, 0.25).lerp(Color(0.5, 0.5, 0.42), clampf((h - 4.0) / 5.0, 0, 1))
			img.set_pixel(x, y, c)
	for r in resources:
		var px := int((r.pos.x + HALF) / SIZE * n)
		var py := int((r.pos.z + HALF) / SIZE * n)
		if px >= 0 and py >= 0 and px < n and py < n:
			img.set_pixel(px, py, Color(0.16, 0.3, 0.14) if r.type == "tree" else Color(0.6, 0.6, 0.6))
	var tx := int((tower_pos.x + HALF) / SIZE * n)
	var ty := int((tower_pos.z + HALF) / SIZE * n)
	for dy in range(-3, 4):
		for dx in range(-3, 4):
			if tx + dx >= 0 and ty + dy >= 0 and tx + dx < n and ty + dy < n:
				img.set_pixel(tx + dx, ty + dy, Color(0.75, 0.2, 0.15) if absi(dx) < 3 and absi(dy) < 3 else Color(0.1, 0.1, 0.1))
	return ImageTexture.create_from_image(img)


# ---------------------------------------------------------------- вышка с ящиками

func _tbox(parent: Node3D, size: Vector3, pos: Vector3, col: Color, solid := true, rot := Vector3.ZERO) -> void:
	var mi := MeshInstance3D.new()
	var bm := BoxMesh.new()
	bm.size = size
	mi.mesh = bm
	mi.position = pos
	mi.rotation = rot
	mi.material_override = _mat("tw%s" % col.to_html(), col)
	mi.visibility_range_end = Settings.view * 1.2
	parent.add_child(mi)
	if solid:
		var cs := CollisionShape3D.new()
		var sh := BoxShape3D.new()
		sh.size = size
		cs.shape = sh
		cs.position = pos
		cs.rotation = rot
		parent.add_child(cs)


func _build_tower(s: int) -> void:
	var rr := RandomNumberGenerator.new()
	rr.seed = s + 991
	tower_pos = Vector3(9999, 0, 9999)
	for i in 400:
		var x := rr.randf_range(-HALF * 0.55, HALF * 0.55)
		var z := rr.randf_range(-HALF * 0.55, HALF * 0.55)
		if Vector2(x, z).length() < 30.0:
			continue
		var h := height_at(x, z)
		var flat := absf(height_at(x + 4, z) - height_at(x - 4, z)) + absf(height_at(x, z + 4) - height_at(x, z - 4))
		if h > 1.8 and h < 6.0 and flat < 1.2:
			tower_pos = Vector3(x, h, z)
			break
	if tower_pos.x > 9000:
		tower_pos = Vector3(40, height_at(40, 40), 40)
	var tb := StaticBody3D.new()
	tb.position = tower_pos
	terrain_root.add_child(tb)
	var steel := Color(0.36, 0.38, 0.4)
	var rust := Color(0.5, 0.3, 0.2)
	var plank := Color(0.45, 0.36, 0.26)
	# бетонное основание
	_tbox(tb, Vector3(7, 0.6, 7), Vector3(0, 0.0, 0), Color(0.55, 0.55, 0.52))
	# 4 опоры и раскосы
	for sx in [-1, 1]:
		for sz in [-1, 1]:
			_tbox(tb, Vector3(0.3, 10.4, 0.3), Vector3(sx * 2.6, 5.2, sz * 2.6), steel)
	for lvl in [2.5, 6.5]:
		for sz in [-1, 1]:
			_tbox(tb, Vector3(5.5, 0.15, 0.15), Vector3(0, lvl, sz * 2.6), rust, false)
			_tbox(tb, Vector3(0.15, 0.15, 5.5), Vector3(sz * 2.6, lvl, 0), rust, false)
	# площадки
	_tbox(tb, Vector3(6, 0.25, 6), Vector3(0, 5.0, 0), plank)
	_tbox(tb, Vector3(6, 0.25, 6), Vector3(0, 10.0, 0), plank)
	# перила наверху (со стороны x=-3 проход к пандусу)
	for sz in [-1, 1]:
		_tbox(tb, Vector3(6, 1.0, 0.1), Vector3(0, 10.6, sz * 3.0), rust)
	_tbox(tb, Vector3(0.1, 1.0, 6), Vector3(3.0, 10.6, 0), rust)
	_tbox(tb, Vector3(0.1, 1.0, 4.4), Vector3(-3.0, 10.6, 0.8), rust)
	# крыша
	_tbox(tb, Vector3(6.6, 0.2, 6.6), Vector3(0, 13.0, 0), Color(0.3, 0.32, 0.34), false)
	# пандусы снаружи: земля -> 1-я площадка (x=+3.8), 1-я -> 2-я (x=-3.8)
	_ramp(tb, 3.8, 0.3, -3.6, 5.0, 3.0)
	_ramp(tb, -3.8, 5.0, 4.2, 10.1, -2.4)
	_tbox(tb, Vector3(1.4, 0.25, 2.4), Vector3(-3.8, 4.95, 4.1), plank)
	# ящики: внизу и наверху
	crates.clear()
	_add_crate(tower_pos + Vector3(-1.5, 0.3, -1.5))
	_add_crate(tower_pos + Vector3(1.2, 10.12, -1.2))


func _ramp(tb: Node3D, x: float, y0: float, z0: float, y1: float, z1: float) -> void:
	var dz := z1 - z0
	var dy := y1 - y0
	var l := sqrt(dz * dz + dy * dy)
	var ang := atan2(dy, absf(dz)) * (-1.0 if dz > 0 else 1.0)
	_tbox(tb, Vector3(1.4, 0.2, l), Vector3(x, (y0 + y1) / 2.0, (z0 + z1) / 2.0), Color(0.42, 0.42, 0.44), true, Vector3(ang, 0, 0))


func _add_crate(pos: Vector3) -> void:
	var id := crates.size()
	var n := StaticBody3D.new()
	n.position = pos
	_tbox(n, Vector3(1.1, 0.7, 0.75), Vector3(0, 0.35, 0), Color(0.3, 0.38, 0.22))
	_tbox(n, Vector3(1.14, 0.12, 0.79), Vector3(0, 0.66, 0), Color(0.22, 0.28, 0.16), false)
	_tbox(n, Vector3(0.2, 0.12, 0.05), Vector3(0, 0.5, 0.4), Color(0.75, 0.7, 0.3), false)
	terrain_root.add_child(n)
	crates.append({"id": id, "pos": pos + Vector3(0, 0.4, 0), "alive": true, "node": n})


func _open_crate(a, id: int) -> void:
	if id < 0 or id >= crates.size() or not crates[id].alive:
		return
	if a.position.distance_to(crates[id].pos) > 3.5:
		return
	var loot := {"wood": randi_range(20, 45), "stone": randi_range(15, 35)}
	var roll := randf()
	var gun := ""
	if roll < 0.04:
		gun = "ak"
	elif roll < 0.16:
		gun = "pm"
	elif roll < 0.36:
		gun = "revolver"
	var parts := []
	for k in loot:
		a.inv[k] = int(a.inv.get(k, 0)) + int(loot[k])
	parts.append("дерево +%d, камень +%d" % [loot.wood, loot.stone])
	if gun != "" and int(a.inv.get(gun, 0)) == 0:
		a.inv[gun] = 1
		parts.append(TOOLS[gun].name + "!")
	send_inv(a)
	if not a.is_bot:
		cl_feed.rpc_id(a.peer_id, "Ящик: " + ", ".join(parts))
	crate_set.rpc(id, false)
	get_tree().create_timer(CRATE_RESPAWN).timeout.connect(func():
		if running and id < crates.size():
			crate_set.rpc(id, true))


@rpc("authority", "call_local", "reliable")
func crate_set(id: int, alive: bool) -> void:
	if id < 0 or id >= crates.size():
		return
	crates[id].alive = alive
	var n: Node3D = crates[id].node
	if is_instance_valid(n):
		n.visible = alive
		for c in n.get_children():
			if c is CollisionShape3D:
				c.disabled = not alive
