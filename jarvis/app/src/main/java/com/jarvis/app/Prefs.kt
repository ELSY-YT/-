package com.jarvis.app

import org.json.JSONObject
import java.io.File

/** All settings in one small JSON file. */
class Prefs(private val file: File) {
    var backend = "local"                 // local | ollama
    var localModel = ""
    var threads = 2
    var nCtx = 2048                        // same as the 4 GB profile of ReconAI
    var ollamaUrl = "http://192.168.1.10:11434"
    var ollamaModel = "huihui_ai/qwen2.5-abliterate:7b"
    var speak = true                       // answer out loud
    var handsSteps = 10                    // max actions in "hands" mode
    var voicePitch = 0.85f                  // lower = deeper, closer to a calm "butler" voice
    var voiceRate = 0.92f          // unhurried, calm
    var voiceName = ""                     // a specific system voice, "" = engine default
    var ttsEngine = ""                     // TTS engine package, "" = system default (RHVoice, Piper etc. if installed)
    var sir = true                         // address the user as "сэр"
    var readNotifs = false                 // read new notifications aloud
    var wake = false                       // wait for the word «Джарвис»
    var followUp = true                    // after an answer, listen a few seconds for a follow-up without the wake word
    var idleMin = 10                       // free the model from RAM after N idle minutes, 0 = keep it
    var routines = true                    // «доброе утро» / «спокойной ночи» give a short summary
    var overlay = true                     // 6.2: answer in a floating window (needs «Поверх других окон»)
    var overlayAsked = false
    var batteryAsked = false
    var drive = false                      // 6.6: «за рулём»: read messages aloud
    var driveRead = false                  // readNotifs before drive mode, restored after
    var nightDim = false                   // «спокойной ночи» also turns the brightness down
    var myEmail = ""                       // 6.7: «проверь меня» checks only the user's own email and nick saved here
    var myNick = ""
    var dorkWarned = false                 // 6.8: «Используйте для своих сайтов…» said once

    init { load() }

    fun load() {
        if (!file.exists()) return
        runCatching {
            val o = JSONObject(file.readText())
            backend = o.optString("backend", backend); localModel = o.optString("localModel", localModel)
            threads = o.optInt("threads", threads).let { if (it in 1..8) it else 2 }; nCtx = o.optInt("nCtx", nCtx)
            ollamaUrl = o.optString("ollamaUrl", ollamaUrl); ollamaModel = o.optString("ollamaModel", ollamaModel)
            speak = o.optBoolean("speak", speak); handsSteps = o.optInt("handsSteps", handsSteps)
            voicePitch = o.optDouble("voicePitch", voicePitch.toDouble()).toFloat(); voiceRate = o.optDouble("voiceRate", voiceRate.toDouble()).toFloat()
            voiceName = o.optString("voiceName", voiceName); ttsEngine = o.optString("ttsEngine", ttsEngine); sir = o.optBoolean("sir", sir)
            wake = o.optBoolean("wake", wake); readNotifs = o.optBoolean("readNotifs", readNotifs)
            followUp = o.optBoolean("followUp", followUp); idleMin = o.optInt("idleMin", idleMin).coerceIn(0, 240)
            routines = o.optBoolean("routines", routines); nightDim = o.optBoolean("nightDim", nightDim)
            drive = o.optBoolean("drive", drive); driveRead = o.optBoolean("driveRead", driveRead)
            myEmail = o.optString("myEmail", myEmail); myNick = o.optString("myNick", myNick)
            dorkWarned = o.optBoolean("dorkWarned", dorkWarned)
            overlay = o.optBoolean("overlay", overlay); overlayAsked = o.optBoolean("overlayAsked", overlayAsked); batteryAsked = o.optBoolean("batteryAsked", batteryAsked)
        }
    }

    fun toJson(): JSONObject = JSONObject().put("backend", backend).put("localModel", localModel).put("threads", threads)
        .put("nCtx", nCtx).put("ollamaUrl", ollamaUrl).put("ollamaModel", ollamaModel).put("speak", speak).put("handsSteps", handsSteps)
        .put("voicePitch", voicePitch.toDouble()).put("voiceRate", voiceRate.toDouble()).put("voiceName", voiceName)
        .put("ttsEngine", ttsEngine).put("sir", sir).put("wake", wake).put("readNotifs", readNotifs)
        .put("followUp", followUp).put("idleMin", idleMin).put("routines", routines).put("nightDim", nightDim)
        .put("drive", drive).put("driveRead", driveRead).put("overlay", overlay).put("overlayAsked", overlayAsked).put("batteryAsked", batteryAsked)
        .put("myEmail", myEmail).put("myNick", myNick).put("dorkWarned", dorkWarned)

    @Synchronized fun save() { file.parentFile?.mkdirs(); file.writeText(toJson().toString(1)) }

    /** From the settings screen: only known keys, sane limits. */
    fun set(key: String, value: String) {
        when (key) {
            "backend" -> if (value == "local" || value == "ollama") backend = value
            "threads" -> value.toIntOrNull()?.let { threads = it.coerceIn(1, 8) }
            "nCtx" -> value.toIntOrNull()?.let { nCtx = it.coerceIn(512, 8192) }
            "ollamaUrl" -> ollamaUrl = value.trim().trimEnd('/')
            "ollamaModel" -> ollamaModel = value.trim()
            "speak" -> speak = value == "true"
            "handsSteps" -> value.toIntOrNull()?.let { handsSteps = it.coerceIn(3, 25) }
            "localModel" -> localModel = value
            "voicePitch" -> value.toFloatOrNull()?.let { voicePitch = it.coerceIn(0.5f, 1.5f) }
            "voiceRate" -> value.toFloatOrNull()?.let { voiceRate = it.coerceIn(0.6f, 1.6f) }
            "voiceName" -> voiceName = value
            "ttsEngine" -> ttsEngine = value
            "sir" -> sir = value == "true"
            "wake" -> wake = value == "true"
            "readNotifs" -> readNotifs = value == "true"
            "followUp" -> followUp = value == "true"
            "idleMin" -> value.toIntOrNull()?.let { idleMin = it.coerceIn(0, 240) }
            "routines" -> routines = value == "true"
            "nightDim" -> nightDim = value == "true"
            "overlay" -> overlay = value == "true"
            "overlayAsked" -> overlayAsked = value == "true"
            "batteryAsked" -> batteryAsked = value == "true"
            "myEmail" -> { val v = value.trim(); if (v.isEmpty() || FullRecon.validEmail(v)) myEmail = v.lowercase() }
            "dorkWarned" -> dorkWarned = value == "true"
            "myNick" -> { val v = value.trim().removePrefix("@"); if (v.isEmpty() || FullRecon.validNick(v)) myNick = v }
        }
        save()
    }
}
