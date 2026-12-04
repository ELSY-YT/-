extends Node
## Сеть: ENet-сервер на телефоне хоста + поиск игр в локальной сети (UDP broadcast).

signal games_changed

const PORT := 24555
const DISC_PORT := 24556
const MAX_PLAYERS := 8

var games := {}          # ip -> {"n": имя, "p": игроков, "t": msec}
var host_name := ""
var _bc: PacketPeerUDP = null
var _ls: PacketPeerUDP = null
var _bc_t := 0.0


func host() -> Error:
	var peer := ENetMultiplayerPeer.new()
	var e := peer.create_server(PORT, MAX_PLAYERS)
	if e != OK:
		return e
	multiplayer.multiplayer_peer = peer
	_bc = PacketPeerUDP.new()
	_bc.set_broadcast_enabled(true)
	return OK


func join(ip: String) -> Error:
	var peer := ENetMultiplayerPeer.new()
	var e := peer.create_client(ip.strip_edges(), PORT)
	if e != OK:
		return e
	multiplayer.multiplayer_peer = peer
	return OK


func stop() -> void:
	if multiplayer.multiplayer_peer:
		multiplayer.multiplayer_peer.close()
	multiplayer.multiplayer_peer = OfflineMultiplayerPeer.new()
	if _bc:
		_bc.close()
	_bc = null


func start_listen() -> void:
	stop_listen()
	games.clear()
	_ls = PacketPeerUDP.new()
	_ls.set_broadcast_enabled(true)
	if _ls.bind(DISC_PORT) != OK:
		_ls = null
	games_changed.emit()


func stop_listen() -> void:
	if _ls:
		_ls.close()
	_ls = null


func local_ips() -> Array:
	var out := []
	for ip in IP.get_local_addresses():
		if ip.contains(":"):
			continue
		if ip.begins_with("192.168.") or ip.begins_with("10.") or ip.begins_with("172."):
			out.append(ip)
	return out


func _process(delta: float) -> void:
	if _bc and multiplayer.multiplayer_peer and multiplayer.is_server():
		_bc_t -= delta
		if _bc_t <= 0.0:
			_bc_t = 1.0
			var msg := JSON.stringify({"g": "nedorust", "n": host_name, "p": multiplayer.get_peers().size() + 1}).to_utf8_buffer()
			var targets := ["255.255.255.255"]
			for ip in local_ips():
				var parts: PackedStringArray = ip.split(".")
				parts[3] = "255"
				targets.append(".".join(parts))
			for t in targets:
				_bc.set_dest_address(t, DISC_PORT)
				_bc.put_packet(msg)
	if _ls:
		var changed := false
		while _ls.get_available_packet_count() > 0:
			var pkt := _ls.get_packet()
			var ip := _ls.get_packet_ip()
			var d = JSON.parse_string(pkt.get_string_from_utf8())
			if typeof(d) == TYPE_DICTIONARY and d.get("g", "") == "nedorust":
				games[ip] = {"n": str(d.get("n", "?")), "p": int(d.get("p", 1)), "t": Time.get_ticks_msec()}
				changed = true
		var now := Time.get_ticks_msec()
		for ip in games.keys():
			if now - int(games[ip].t) > 4000:
				games.erase(ip)
				changed = true
		if changed:
			games_changed.emit()
