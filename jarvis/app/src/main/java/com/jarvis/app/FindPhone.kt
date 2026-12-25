package com.jarvis.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper

/** 6.1: «Джарвис, где ты» / «найди телефон»: loud alarm sound even in silent mode, auto-stops after 40 s or on «стоп / нашёл». */
object FindPhone {
    private val PHRASES = setOf("где ты", "ты где", "где ты джарвис", "джарвис где ты", "найди телефон", "найди мой телефон",
        "где мой телефон", "где телефон", "потерял телефон", "я потерял телефон", "подай голос", "дай сигнал", "громкий сигнал")
    private val OFF = setOf("нашел", "нашла", "нашёл", "я нашел", "я нашёл", "я нашла", "вижу", "слышу", "вот ты где", "хватит", "стоп", "тихо",
        "замолчи", "отмена", "выключи сигнал", "выключи звук", "хорош")

    fun matches(t: String) = t.trim().trimEnd('?', '.', '!') in PHRASES
    fun isOff(t: String) = t.trim().trimEnd('?', '.', '!') in OFF

    @Volatile var active = false; private set
    private var ring: android.media.Ringtone? = null
    private var oldVol = -1
    private val h = Handler(Looper.getMainLooper())
    private val killer = Runnable { stop(null) }

    fun start(ctx: Context) {
        stop(null)
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val r = RingtoneManager.getRingtone(ctx, uri)
        r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        r.isLooping = true
        r.play()
        ring = r; active = true
        runCatching {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            v.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
            vib = v
        }
        h.postDelayed(killer, 40_000)
        appCtx = ctx.applicationContext
    }

    private var vib: android.os.Vibrator? = null
    private var appCtx: Context? = null

    fun stop(unused: Any?) {
        h.removeCallbacks(killer)
        runCatching { ring?.stop() }; ring = null
        runCatching { vib?.cancel() }; vib = null
        if (active && oldVol >= 0) runCatching {
            (appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0)
        }
        active = false
    }
}
