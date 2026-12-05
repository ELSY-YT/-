extends RefCounted
## Мозг бота (работает только на сервере). Сложность 1..5 задаётся каждому боту отдельно.

const DIFF := {
	1: {"speed": 0.7, "react": 1.2, "dmg": 0.5, "aggro": 6.0, "miss": 0.5, "hp": 60.0, "cd": 1.7, "flee": false},
	2: {"speed": 0.85, "react": 0.8, "dmg": 0.75, "aggro": 10.0, "miss": 0.35, "hp": 80.0, "cd": 1.35, "flee": false},
	3: {"speed": 1.0, "react": 0.5, "dmg": 1.0, "aggro": 16.0, "miss": 0.2, "hp": 100.0, "cd": 1.1, "flee": true},
	4: {"speed": 1.1, "react": 0.3, "dmg": 1.25, "aggro": 22.0, "miss": 0.1, "hp": 120.0, "cd": 1.0, "flee": true},
	5: {"speed": 1.25, "react": 0.15, "dmg": 1.5, "aggro": 30.0, "miss": 0.03, "hp": 150.0, "cd": 0.9, "flee": true},
}

var a
var w
var P: Dictionary
var target = null
var res_id := -1
var react := 0.0
var think_t := 0.0
var cd := 0.0
var stuck_t := 0.0
var side_t := 0.0
var side_dir := Vector2.ZERO
var flee_t := 0.0
var wander := Vector3.ZERO
var hist: Array = []   # [время, позиция цели]
## Стрельба по сложности: оружие, разброс (рад), запаздывание прицела (с), дальность, темп.
const GUN := {
	1: {},
	2: {"gun": "revolver", "spread": 0.17, "lag": 0.9, "range": 16.0, "rate": 2.2},
	3: {"gun": "pm", "spread": 0.055, "lag": 0.35, "range": 28.0, "rate": 1.5},
	4: {"gun": "ak", "spread": 0.028, "lag": 0.0, "range": 42.0, "rate": 2.4, "lead": true},
	5: {"gun": "ak", "spread": 0.012, "lag": 0.0, "range": 70.0, "rate": 1.8, "lead": true},
}


func _init(actor, world) -> void:
	a = actor
	w = world
	P = DIFF[clampi(a.diff, 1, 5)]
	a.speed_mult = P.speed
	a.dmg_mult = P.dmg
	a.max_hp = P.hp
	a.hp = P.hp


func think(dt: float) -> void:
	cd -= dt
	think_t -= dt
	if think_t <= 0.0:
		think_t = 0.4
		_decide()

	a.move_input = Vector2.ZERO
	if react > 0.0:
		react -= dt
		return

	var goal := Vector3.INF
	var kind := ""
	var id := ""
	var rng: float = w.TOOLS[a.cur_tool()].range

	if flee_t > 0.0 and target and is_instance_valid(target):
		flee_t -= dt
		var away: Vector3 = a.position - target.position
		_move(a.position + away.normalized() * 10.0, dt)
		return
	if target and is_instance_valid(target) and target.alive and _shoot(dt):
		return
	if target and is_instance_valid(target) and target.alive:
		goal = target.position
		kind = "hit"
		id = str(target.name)
		rng = w.TOOLS[a.cur_tool()].range
	elif res_id >= 0 and w.resources[res_id].alive:
		goal = w.resources[res_id].pos
		kind = "res"
		id = str(res_id)
		var r: Dictionary = w.resources[res_id]
		rng += (0.9 if r.type == "rock" else 0.4) * float(r.scale)
	else:
		if wander == Vector3.ZERO or a.position.distance_to(wander) < 2.0:
			wander = w.random_land()
		_move(wander, dt)
		return

	var flat := Vector3(goal.x - a.position.x, 0, goal.z - a.position.z)
	if flat.length() > rng * 0.85:
		_move(goal, dt)
	else:
		a.yaw = atan2(flat.x, flat.z)
		if cd <= 0.0:
			cd = float(w.TOOLS[a.cur_tool()].cd) * float(P.cd)
			a.swing += 1
			a.last_hit = Time.get_ticks_msec() / 1000.0
			if randf() >= float(P.miss):
				w.do_action(a, kind, id)


func _move(goal: Vector3, dt: float) -> void:
	var d := Vector2(goal.x - a.position.x, goal.z - a.position.z)
	if d.length() < 0.1:
		return
	var v := d.normalized()
	if side_t > 0.0:
		side_t -= dt
		v = (v + side_dir * 1.5).normalized()
	else:
		var hv := Vector2(a.velocity.x, a.velocity.z).length()
		if hv < 0.6:
			stuck_t += dt
		else:
			stuck_t = 0.0
		if stuck_t > 0.5:
			stuck_t = 0.0
			side_t = 0.9
			side_dir = Vector2(-v.y, v.x) * (1.0 if randf() < 0.5 else -1.0)
			a.jump_req = true
	a.move_input = v


func _decide() -> void:
	if not a.alive:
		target = null
		return
	# крафт
	if int(a.inv.spear) == 0 and a.diff >= 2 and w.can_craft(a, "spear"):
		w.server_craft(a, "spear")
	elif int(a.inv.axe) == 0 and w.can_craft(a, "axe"):
		w.server_craft(a, "axe")
	elif int(a.inv.pick) == 0 and w.can_craft(a, "pick"):
		w.server_craft(a, "pick")

	# враг: люди в приоритете, другие боты — если совсем рядом
	var best = null
	var best_d := 1e9
	for o in w.actors_root.get_children():
		if o == a or not o.alive:
			continue
		var dist: float = a.position.distance_to(o.position)
		var limit: float = P.aggro if not o.is_bot else P.aggro * 0.4
		if dist < limit and dist < best_d:
			best_d = dist
			best = o
	if best != target:
		if best != null and target == null:
			react = P.react
		target = best
		hist.clear()
	if target and P.flee and a.hp < a.max_hp * 0.25 and flee_t <= 0.0:
		flee_t = 3.0

	var g: Dictionary = GUN[clampi(a.diff, 1, 5)]
	if g.has("gun") and int(a.inv.get(g.gun, 0)) == 0:
		a.inv[g.gun] = 1
	# инструмент
	if target and g.has("gun"):
		a.tool = g.gun
		return
	if target:
		a.tool = "spear" if int(a.inv.spear) > 0 else ("axe" if int(a.inv.axe) > 0 else "hand")
		return
	# ресурс
	var want := "wood"
	if int(a.inv.wood) >= 25 and int(a.inv.stone) < 20:
		want = "stone"
	if res_id >= 0 and w.resources[res_id].alive and w.resources[res_id].item == want:
		_tool_for(want)
		return
	res_id = -1
	var bd := 1e9
	for r in w.resources:
		if not r.alive or r.item != want:
			continue
		var dd: float = a.position.distance_to(r.pos)
		if dd < bd:
			bd = dd
			res_id = r.id
	_tool_for(want)


func _tool_for(item: String) -> void:
	if item == "wood":
		a.tool = "axe" if int(a.inv.axe) > 0 else "hand"
	else:
		a.tool = "pick" if int(a.inv.pick) > 0 else "hand"


## Бот с оружием держит дистанцию и стреляет. true — ход занят.
func _shoot(dt: float) -> bool:
	var g: Dictionary = GUN[clampi(a.diff, 1, 5)]
	if not g.has("gun") or a.cur_tool() != g.gun:
		return false
	var now := Time.get_ticks_msec() / 1000.0
	hist.append([now, target.position])
	while hist.size() > 2 and now - float(hist[1][0]) > float(g.lag):
		hist.pop_front()
	var dist: float = a.position.distance_to(target.position)
	if dist > float(g.range):
		_move(target.position, dt)
		return true
	# куда целится: старое положение (медленная реакция) или с упреждением
	var aim: Vector3 = hist[0][1] if float(g.lag) > 0.0 else target.position
	if g.get("lead", false) and hist.size() >= 2:
		var p0: Array = hist[hist.size() - 2]
		var vdt: float = now - float(p0[0])
		if vdt > 0.001:
			aim += (target.position - p0[1]) / vdt * 0.1
	var flat := Vector3(aim.x - a.position.x, 0, aim.z - a.position.z)
	a.yaw = atan2(flat.x, flat.z)
	# держим дистанцию, слегка стрейфим
	side_t -= dt
	if side_t <= 0.0:
		side_t = randf_range(0.8, 2.0)
		side_dir = Vector2(randf_range(-1, 1), 0)
	if a.diff >= 3:
		a.move_input = side_dir * 0.6
	if cd <= 0.0:
		cd = float(w.TOOLS[g.gun].cd) * float(g.rate)
		a.swing += 1
		a.last_hit = now
		var origin: Vector3 = a.position + Vector3(0, 1.55, 0)
		var dir: Vector3 = (aim + Vector3(0, 1.1, 0) - origin).normalized()
		var sp: float = float(g.spread) * (1.0 + dist / float(g.range))
		dir = dir.rotated(Vector3.UP, randfn(0.0, sp)).rotated(dir.cross(Vector3.UP).normalized(), randfn(0.0, sp * 0.7))
		w.shoot(a, origin, dir)
	return true
