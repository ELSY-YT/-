package com.jarvis.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/** 6.5: фонарик-SOS (мигает «···−−−···», авто-стоп через 3 минуты или «стоп») и экстренный вызов: набор номера только после «да», звонит сам пользователь. */
object Sos {
    private val ON = setOf("sos", "сос", "включи sos", "включи сос", "фонарик sos", "фонарик сос", "сигнал sos", "сигнал сос", "сигнал бедствия",
        "мигай фонариком", "мигай фонарём", "подай сигнал фонариком", "подай сигнал бедствия")
    private val OFF = setOf("выключи sos", "выключи сос", "выключи сигнал бедствия", "выключи мигание")

    /** v: "on" | "off" | "dial:112" | "dial:101" | "dial:102" | "dial:103" */
    fun parse(t: String): String? {
        val s = t.trim().trimEnd('.', '!', '?')
        if (s in ON) return "on"
        if (s in OFF) return "off"
        return when {
            Regex("^(?:экстренный вызов|экстренная помощь|вызови экстренные службы|вызови спасателей|позвони в (?:службу спасения|экстренные службы)|позвони (?:по )?112|набери 112|вызови 112)$").matches(s) -> "dial:112"
            Regex("^(?:вызови|позови) (?:скорую|скорую помощь|врача)$|^позвони (?:в|по) (?:скорую|103)$|^набери 103$").matches(s) -> "dial:103"
            Regex("^(?:вызови|позови) полицию$|^позвони (?:в|по) (?:полицию|102)$|^набери 102$").matches(s) -> "dial:102"
            Regex("^(?:вызови|позови) пожарных$|^позвони (?:в|по) (?:пожарную|101)$|^набери 101$").matches(s) -> "dial:101"
            else -> null
        }
    }

    fun who(num: String) = when (num) { "103" -> "скорую"; "102" -> "полицию"; "101" -> "пожарных"; else -> "службу спасения" }

    /** dot = 1 unit, dash = 3 units; pattern of (on?, units). */
    val PATTERN: List<Pair<Boolean, Int>> = buildList {
        for (g in listOf(1, 3, 1)) {
            repeat(3) { i -> add(true to g); if (i < 2) add(false to 1) }
            add(false to 3)
        }
        add(false to 4)
    }

    @Volatile var active = false; private set
    private var th: Thread? = null

    fun start(ctx: Context): Boolean {
        stop(ctx)
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val id = runCatching { cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } }.getOrNull() ?: return false
        active = true
        th = Thread {
            val end = System.currentTimeMillis() + 180_000
            try {
                while (active && System.currentTimeMillis() < end) {
                    for ((on, u) in PATTERN) {
                        if (!active) break
                        cm.setTorchMode(id, on)
                        Thread.sleep(u * 250L)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { cm.setTorchMode(id, false) }
                active = false
            }
        }.also { it.isDaemon = true; it.start() }
        return true
    }

    fun stop(ctx: Context?) { active = false; th?.interrupt(); th = null }
}
