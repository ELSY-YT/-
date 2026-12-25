package com.jarvis.app

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Waits for the word «Джарвис» with the phone's own speech recognizer (offline if the Russian pack is installed).
 * No model and no extra library: the APK stays light. «Джарвис, включи фонарик» runs at once;
 * a bare «Джарвис» answers «Слушаю» and takes the next phrase as the command.
 */
class WakeService : Service() {
    companion object {
        const val NOTE_ID = 8
        const val ACTION_OFF = "com.jarvis.app.WAKE_OFF"
        @Volatile var running = false; private set
        @Volatile private var held = false
        private var inst: WakeService? = null
        private val WORD = Regex("(?:^|\\s)(?:эй |окей |ok )?(?:джарвис|jarvis|джервис|жарвис|джарвиз)[,!.?]?\\s*(.*)$", RegexOption.IGNORE_CASE)

        fun start(ctx: Context) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            if (runCatching { ctx.startForegroundService(Intent(ctx, WakeService::class.java)) }.isFailure) needTap(ctx)
        }

        /** Android 14+ does not let a microphone service start from the background: ask for one tap instead of crashing. */
        fun needTap(ctx: Context) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
                val open = PendingIntent.getActivity(ctx, 5, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.notify(9, Notification.Builder(ctx, "jarvis").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Джарвис не слышит слово «Джарвис»").setContentText("Нажмите, чтобы снова включить прослушивание")
                    .setContentIntent(open).setAutoCancel(true).build())
            }
        }
        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, WakeService::class.java)) } }

        /** The screen's own mic button needs the recognizer: step aside while it listens. */
        fun hold(on: Boolean) {
            held = on
            val s = inst ?: return
            s.h.post { if (on) s.rec?.cancel() else s.next(600) }
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var armedUntil = 0L
    private var lastPartial = ""
    private var muted = false
    private var errStreak = 0
    private lateinit var am: AudioManager
    private val loop = Runnable { cycle() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Jarvis.init(this)
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTE_ID, note())
        }.isSuccess
        if (!ok) { needTap(this); stopSelf(); return }
        running = true; inst = this
        (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(9)
        Jarvis.offerBattery(this)
        next(500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false; inst = null
        h.removeCallbacksAndMessages(null)
        runCatching { rec?.destroy() }; rec = null
        unmute()
        super.onDestroy()
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getBroadcast(this, 4, Intent(this, StopReceiver::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "jarvis")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Джарвис ждёт слово «Джарвис»")
            .setContentText("Скажите: «Джарвис, который час»").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Выключить", off).build()).build()
    }

    private fun next(delay: Long) { h.removeCallbacks(loop); h.postDelayed(loop, delay) }

    private fun cycle() {
        if (!running) return
        if (held || Jarvis.busy || Jarvis.speaking()) { next(700); return }
        // an answer was just said: the next phrase within ~8 s needs no «Джарвис»
        if (Jarvis.takeFollow()) armedUntil = SystemClock.elapsedRealtime() + 8000
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) { stopSelf(); return }
        if (rec == null) rec = runCatching { SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(listener) } }.getOrNull()
        val r = rec ?: run { next(5000); return }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        lastPartial = ""
        muteBeep()
        runCatching { r.startListening(i) }.onFailure { unmute(); next(3000) }
    }

    // the recognizer beeps on every start; hush it unless music is playing
    private fun muteBeep() {
        if (muted || am.isMusicActive) return
        muted = runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0) }.isSuccess
    }
    private fun unmute() {
        if (!muted) return
        muted = false
        runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
    }

    private fun heard(list: List<String>) {
        val now = SystemClock.elapsedRealtime()
        for (t in list) {
            val m = WORD.find(t) ?: continue
            val rest = m.groupValues[1].trim()
            if (rest.isBlank()) { armedUntil = now + 8000; Overlay.onWake(this, ""); Jarvis.say("Слушаю.") }
            else { armedUntil = 0; Overlay.onWake(this, rest); Jarvis.handle(rest) }
            return
        }
        if (now < armedUntil && list.isNotEmpty()) { armedUntil = 0; Jarvis.handle(list[0]) }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { h.postDelayed({ unmute() }, 350) }
        override fun onBeginningOfSpeech() { unmute() }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { lastPartial = it }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onError(error: Int) {
            unmute()
            if (!running) return
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) { if (++errStreak >= 4) { errStreak = 0; runCatching { rec?.destroy() }; rec = null } }
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> stopSelf()
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // the recognizer heard words but gave no final text: use what it showed on the way
                    val p = lastPartial; lastPartial = ""
                    if (p.isNotBlank()) heard(listOf(p))
                    next(if (p.isNotBlank()) 400 else 200)
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> next(8000)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    runCatching { rec?.destroy() }; rec = null; next(1500)
                }
                else -> next(1500)
            }
        }
        override fun onResults(results: Bundle?) {
            unmute(); errStreak = 0
            heard(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: emptyList())
            next(400)
        }
    }
}
