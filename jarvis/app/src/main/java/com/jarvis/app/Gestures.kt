package com.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 6.3: hand gestures. Pure logic (voice commands, gesture → action, hold and debounce), so it is tested without a camera. */
object GestureRules {
    private val ON = Regex("^(?:(?:включи|включить|запусти|давай|вруби|включай)\\s+)?(?:управление\\s+|режим\\s+)?(?:жесты|жестами|жестов)$")
    private val OFF = Regex("^(?:(?:выключи|выключить|отключи|отключить|останови|убери|хватит)\\s+(?:управление\\s+|режим\\s+)?(?:жесты|жестами|жестов)|(?:жесты|жестами)\\s+(?:выключи|отключи|выкл|стоп))$")

    /** «Джарвис, жесты» / «включи жесты» → "on", «выключи жесты» → "off", anything else → null. t is Brain.norm()'d. */
    fun cmd(t0: String): String? {
        val t = t0.trim().removePrefix("джарвис ").trim()
        return when { OFF.matches(t) -> "off"; ON.matches(t) -> "on"; else -> null }
    }

    /** What Jarvis is doing right now, as far as a gesture cares. */
    data class State(
        val speaking: Boolean = false,
        val waitYes: Boolean = false,     // a question that a voice «да» would answer
        val yesSafe: Boolean = false,     // that «да» does nothing destructive and sends nothing
        val busy: Boolean = false,
        val finding: Boolean = false,     // «найди телефон» is ringing
        val asking: Boolean = false,      // «На сколько поставить таймер?»
    )

    /** Steps a thumbs-up may confirm: they only open something. Sending, deleting, cancelling and calling need a spoken «да». */
    private val SAFE_YES = setOf("open_app", "clock", "battery_opt", "save_command")
    fun yesSafe(stepAction: String?) = stepAction != null && stepAction in SAFE_YES

    /** Gesture (MediaPipe canned category) → action; null = ignored in this state. */
    fun map(g: String, s: State): String? = when (g) {
        "Open_Palm" -> if (s.speaking) "shut" else "pause"
        "Thumb_Up" -> if (!s.waitYes) null else if (s.yesSafe) "yes" else "yes_voice"
        "Thumb_Down" -> if (s.waitYes || s.asking) "no" else null
        "Closed_Fist" -> when { s.finding -> "find_off"; s.busy -> "stop"; s.speaking -> "shut"; else -> null }
        "Pointing_Up" -> "next"
        else -> null
    }

    fun gestureName(g: String) = when (g) {
        "Open_Palm" -> "ладонь"; "Thumb_Up" -> "палец вверх"; "Thumb_Down" -> "палец вниз"
        "Closed_Fist" -> "кулак"; "Pointing_Up" -> "указательный вверх"; else -> g
    }
    fun actionName(a: String) = when (a) {
        "shut" -> "замолчал"; "pause" -> "пауза"; "next" -> "следующий трек"; "stop" -> "стоп"; "find_off" -> "сигнал выключен"
        "yes" -> "да"; "no" -> "нет"; "yes_voice" -> "нужно голосовое «да»"; else -> a
    }

    const val IDLE_MS = 120_000L
    fun idle(lastGestureAt: Long, now: Long) = now - lastGestureAt >= IDLE_MS

    /**
     * A gesture counts once it is held for [holdMs]; holding it longer does not repeat it, the hand has to drop or change first.
     * A short dropout (one missed frame) does not break the hold; two counted gestures are at least [gapMs] apart.
     */
    class Debounce(private val holdMs: Long = 500, private val gapMs: Long = 1000, private val dropMs: Long = 250) {
        private var cur = "None"
        private var since = 0L
        private var seen = 0L
        private var fired = false
        private var lastFire = -1_000_000L

        fun feed(label: String, now: Long): String? {
            if (label == cur) seen = now
            else if (label == "None" && cur != "None" && now - seen < dropMs) return null
            else { cur = label; since = now; seen = now; fired = false; return null }
            if (cur == "None" || fired) return null
            if (now - since >= holdMs && now - lastFire >= gapMs) { fired = true; lastFire = now; return cur }
            return null
        }
    }
}

/** 6.3: the camera side. On only by voice, off by voice, after 2 minutes without gestures, or when Jarvis leaves the screen. */
object GestureCam {
    const val MODEL_URL = "https://storage.googleapis.com/mediapipe-models/gesture_recognizer/gesture_recognizer/float16/1/gesture_recognizer.task"
    private const val ASSET = "gesture_recognizer.task"

    @Volatile var on = false; private set
    var onGesture: ((String) -> Unit)? = null
    var onState: ((Boolean) -> Unit)? = null
    var onIdleOff: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var exec: ExecutorService? = null
    @Volatile private var recognizer: GestureRecognizer? = null
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var owner: CamOwner? = null
    private var deb = GestureRules.Debounce()
    @Volatile private var lastGesture = 0L
    @Volatile private var lastFrame = 0L
    @Volatile private var errLogged = false

    private class CamOwner : LifecycleOwner {
        val reg = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = reg
    }

    /** Jarvis is on screen: the app itself, its floating window, or the light screen. */
    fun visibleNow() = MainActivity.started || Overlay.isShown || QuickActivity.alive > 0

    fun modelFile(ctx: Context) = File(ctx.filesDir, ASSET)

    /** «включи жесты». Runs on Jarvis's worker (may wait for the download). Returns the sentence to say. */
    fun start(ctx: Context, say: (String) -> Unit): String {
        app = ctx.applicationContext
        if (on) return "Жесты уже включены."
        if (!visibleNow()) return "Жесты работают, когда Джарвис открыт на экране или его окно поверх приложений."
        val f = modelFile(app)
        val inAssets = runCatching { app.assets.open(ASSET).close(); true }.getOrDefault(false)
        if (!f.exists() && !inAssets) {
            say("Скачиваю модель жестов, около восьми мегабайт. Это один раз.")
            if (!download(f)) return "Не удалось скачать модель жестов: нет интернета или сервер не ответил. Попробуйте позже."
        }
        val rec = runCatching { build(f, inAssets) }.getOrElse {
            Trace.add("error", "gestures model: $it")
            if (f.exists() && !inAssets) runCatching { f.delete() }   // a broken file is downloaded again next time
            return "Не получилось запустить распознавание жестов."
        }
        val prov = runCatching { ProcessCameraProvider.getInstance(app).get(10, TimeUnit.SECONDS) }.getOrElse {
            runCatching { rec.close() }; Trace.add("error", "gestures camera: $it"); return "Камера сейчас недоступна."
        }
        recognizer = rec; provider = prov
        val latch = CountDownLatch(1)
        var err: String? = null
        main.post {
            try { bind(prov) } catch (e: Throwable) { err = e.toString() }
            latch.countDown()
        }
        latch.await(10, TimeUnit.SECONDS)
        if (err != null || analysis == null) {
            Trace.add("error", "gestures bind: $err")
            stop("ошибка")
            return "Не удалось включить камеру."
        }
        return "Камера для жестов включена. Ладонь — пауза, большой палец вверх — да, кулак — стоп. Выключить: «выключи жесты»."
    }

    private fun download(f: File): Boolean = runCatching {
        val http = okhttp3.OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS).build()
        val tmp = File(f.parentFile, f.name + ".part")
        http.newCall(okhttp3.Request.Builder().url(MODEL_URL).build()).execute().use { r ->
            if (!r.isSuccessful) return@runCatching false
            r.body!!.byteStream().use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
        }
        // a .task file is a zip: «PK» at the start, several megabytes long
        val ok = tmp.length() > 1_000_000 && tmp.inputStream().use { val b = ByteArray(2); it.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() }
        if (!ok) { tmp.delete(); return@runCatching false }
        tmp.renameTo(f)
    }.getOrElse { Trace.add("error", "gestures download: $it"); false }

    private fun build(f: File, inAssets: Boolean): GestureRecognizer {
        val b = BaseOptions.builder().setDelegate(Delegate.CPU)
        if (f.exists()) RandomAccessFile(f, "r").use { raf -> b.setModelAssetBuffer(raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())) }
        else if (inAssets) b.setModelAssetPath(ASSET)
        val o = GestureRecognizer.GestureRecognizerOptions.builder()
            .setBaseOptions(b.build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        return GestureRecognizer.createFromOptions(app, o)
    }

    /** Main thread: the visible notice (foreground service), then the camera, ~320x240, ~8 frames a second. */
    private fun bind(prov: ProcessCameraProvider) {
        runCatching {
            val i = Intent(app, GestureService::class.java)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
        }.onFailure { Trace.add("error", "gestures service: $it") }
        val sel = if (prov.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val ex = Executors.newSingleThreadExecutor()
        exec = ex
        val ia = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        deb = GestureRules.Debounce(); lastFrame = 0L; errLogged = false
        ia.setAnalyzer(ex) { img -> analyze(img) }
        val o = CamOwner()
        o.reg.currentState = Lifecycle.State.RESUMED
        prov.bindToLifecycle(o, sel, ia)
        owner = o; analysis = ia
        on = true
        lastGesture = SystemClock.elapsedRealtime()
        main.removeCallbacks(watch); main.postDelayed(watch, 10_000)
        onState?.invoke(true)
        Trace.add("gesture", "камера включена")
    }

    private fun analyze(img: ImageProxy) {
        try {
            val now = SystemClock.uptimeMillis()
            if (now - lastFrame < 125) return          // about 8 frames a second
            lastFrame = now
            val rec = recognizer ?: return
            val mp = BitmapImageBuilder(img.toBitmap()).build()
            val opt = ImageProcessingOptions.builder().setRotationDegrees(img.imageInfo.rotationDegrees).build()
            val top = rec.recognizeForVideo(mp, opt, now).gestures().firstOrNull()?.firstOrNull()
            val label = if (top != null && top.score() >= 0.6f) top.categoryName() else "None"
            if (label != "None") lastGesture = SystemClock.elapsedRealtime()
            deb.feed(label, now)?.let { g -> main.post { if (on) onGesture?.invoke(g) } }
        } catch (e: Throwable) {
            if (!errLogged) { errLogged = true; Trace.add("error", "gesture frame: $e") }
        } finally {
            img.close()
        }
    }

    /** Every 10 s: 2 minutes without a gesture, or Jarvis left the screen → camera off. */
    private val watch = object : Runnable {
        override fun run() {
            if (!on) return
            when {
                GestureRules.idle(lastGesture, SystemClock.elapsedRealtime()) -> { stop("2 минуты без жестов"); onIdleOff?.invoke() }
                !visibleNow() -> stop("фон")
                else -> main.postDelayed(this, 10_000)
            }
        }
    }

    /** MainActivity stopped, the window closed: a moment later (the app may be opening) check if Jarvis is still on screen. */
    fun checkVisible() {
        if (!on) return
        main.postDelayed({ if (on && !visibleNow()) stop("фон") }, 1200)
    }

    /** Camera off, model freed, notice gone. Any thread. */
    fun stop(why: String) {
        if (!::app.isInitialized) return
        main.post {
            val was = on
            on = false
            main.removeCallbacks(watch)
            runCatching { analysis?.clearAnalyzer() }
            runCatching { analysis?.let { provider?.unbind(it) } }
            runCatching { owner?.reg?.currentState = Lifecycle.State.DESTROYED }
            analysis = null; owner = null
            val rec = recognizer; recognizer = null
            val ex = exec; exec = null
            if (ex != null) runCatching { ex.execute { runCatching { rec?.close() } }; ex.shutdown() } else runCatching { rec?.close() }
            runCatching { app.stopService(Intent(app, GestureService::class.java)) }
            if (was) { Trace.add("gesture", "камера выключена: $why"); onState?.invoke(false) }
        }
    }
}

/** The visible sign that the camera is on: an ongoing notification with «Выключить». Also keeps camera access while the floating window is open. */
class GestureService : Service() {
    companion object {
        private const val CH = "gestures"
        private const val ID = 63
        const val ACTION_OFF = "com.jarvis.app.GESTURES_OFF"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OFF) {
            GestureCam.stop("кнопка в шторке"); stopSelf(); return START_NOT_STICKY
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "Камера: жесты", NotificationManager.IMPORTANCE_LOW))
        val off = PendingIntent.getService(this, 63, Intent(this, GestureService::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 64, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("📷 Камера включена: жесты")
            .setContentText("Ладонь — пауза, палец вверх — да, кулак — стоп")
            .setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Выключить", off).build())
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            else startForeground(ID, b.build())
        } catch (e: Exception) {
            Trace.add("error", "gestures notice: $e")
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
