extends Node
## Настройки графики и игрока. Хранятся в user://settings.cfg

signal changed

const PATH := "user://settings.cfg"
const PRESET_ORDER := ["Минимум", "Низкая", "Средняя", "Высокая"]
const PRESETS := {
	"Минимум": {"render_scale": 0.6, "shadows": false, "view": 70.0, "grass": 0, "msaa": 0, "fps": 60},
	"Низкая": {"render_scale": 0.8, "shadows": false, "view": 100.0, "grass": 2000, "msaa": 0, "fps": 60},
	"Средняя": {"render_scale": 1.0, "shadows": true, "view": 150.0, "grass": 5000, "msaa": 2, "fps": 60},
	"Высокая": {"render_scale": 1.0, "shadows": true, "view": 220.0, "grass": 10000, "msaa": 4, "fps": 60},
}

const VER := 2
var preset := "Средняя"
var render_scale := 1.0
var shadows := true
var view := 150.0
var grass := 5000
var msaa := 2
var fps := 60
var sens := 0.3
var player_name := ""
var streamer := true
var btn_scale := 1.0
var hud_alpha := 1.0
var invert_y := false
var lefty := false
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
	for k in ["preset", "render_scale", "shadows", "view", "grass", "msaa", "fps", "sens", "player_name", "bots", "streamer", "btn_scale", "hud_alpha", "invert_y", "lefty"]:
		c.set_value("s", k, get(k))
	c.set_value("s", "ver", VER)
	c.save(PATH)


func load_cfg() -> void:
	var c := ConfigFile.new()
	if c.load(PATH) != OK:
		return
	for k in ["preset", "render_scale", "shadows", "view", "grass", "msaa", "fps", "sens", "player_name", "bots", "streamer", "btn_scale", "hud_alpha", "invert_y", "lefty"]:
		if c.has_section_key("s", k):
			set(k, c.get_value("s", k))
	if int(c.get_value("s", "ver", 1)) < VER:
		# переход на 0.2: новая графика и 60 FPS
		var d: Dictionary = PRESETS["Средняя"]
		preset = "Средняя"
		for k in d:
			set(k, d[k])
		save_cfg()
