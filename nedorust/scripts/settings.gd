extends Node
## Настройки графики и игрока. Хранятся в user://settings.cfg

signal changed

const PATH := "user://settings.cfg"
const PRESET_ORDER := ["Минимум", "Низкая", "Средняя", "Высокая"]
const PRESETS := {
	"Минимум": {"render_scale": 0.5, "shadows": false, "view": 60.0, "grass": 0, "msaa": 0, "fps": 30},
	"Низкая": {"render_scale": 0.7, "shadows": false, "view": 90.0, "grass": 300, "msaa": 0, "fps": 30},
	"Средняя": {"render_scale": 0.85, "shadows": true, "view": 130.0, "grass": 1200, "msaa": 0, "fps": 60},
	"Высокая": {"render_scale": 1.0, "shadows": true, "view": 200.0, "grass": 3000, "msaa": 2, "fps": 60},
}

var preset := "Низкая"
var render_scale := 0.7
var shadows := false
var view := 90.0
var grass := 300
var msaa := 0
var fps := 30
var sens := 0.3
var player_name := ""
var bots: Array = [{"diff": 2}, {"diff": 3}]


func _ready() -> void:
	load_cfg()
	if player_name == "":
		player_name = "Игрок%d" % (randi() % 900 + 100)
	apply()


func set_preset(p: String) -> void:
	if not PRESETS.has(p):
		return
	preset = p
	var d: Dictionary = PRESETS[p]
	render_scale = d.render_scale
	shadows = d.shadows
	view = d.view
	grass = d.grass
	msaa = d.msaa
	fps = d.fps
	save_cfg()
	apply()


func apply() -> void:
	var vp := get_viewport()
	vp.scaling_3d_scale = clampf(render_scale, 0.3, 1.0)
	match msaa:
		2:
			vp.msaa_3d = Viewport.MSAA_2X
		4:
			vp.msaa_3d = Viewport.MSAA_4X
		_:
			vp.msaa_3d = Viewport.MSAA_DISABLED
	Engine.max_fps = fps
	changed.emit()


func save_cfg() -> void:
	var c := ConfigFile.new()
	for k in ["preset", "render_scale", "shadows", "view", "grass", "msaa", "fps", "sens", "player_name", "bots"]:
		c.set_value("s", k, get(k))
	c.save(PATH)


func load_cfg() -> void:
	var c := ConfigFile.new()
	if c.load(PATH) != OK:
		return
	for k in ["preset", "render_scale", "shadows", "view", "grass", "msaa", "fps", "sens", "player_name", "bots"]:
		if c.has_section_key("s", k):
			set(k, c.get_value("s", k))
