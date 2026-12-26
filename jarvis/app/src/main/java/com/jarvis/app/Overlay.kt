package com.jarvis.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** 6.2: where the answer to a call appears. Pure logic, so it is tested without a phone. */
object WindowChoice {
    /** "app" = old behaviour (the app itself / nothing extra), "window" = floating window, "lock" = light screen over the lock screen. */
    fun pick(enabled: Boolean, granted: Boolean, appVisible: Boolean, locked: Boolean): String = when {
        appVisible -> "app"
        !enabled || !granted -> "app"
        locked -> "lock"
        else -> "window"
    }
    /** Compact variant (one line, not touchable) while a game is on screen. */
    fun compact(isGame: Boolean) = isGame
}

/** The compact bottom panel: «Слушаю…», what was heard, the answer, three buttons. Lives in a window or in QuickActivity. */
class Panel(private val ctx: Context, val compact: Boolean, private val onMic: () -> Unit, private val onOpen: () -> Unit, private val onClose: () -> Unit) {
    private val h = Handler(Looper.getMainLooper())
    private val state = tv(13f, "#4fc3f7")
    private val cam = tv(12f, "#ffb74d").apply { text = "📷 Камера включена: жесты"; visibility = if (GestureCam.on) View.VISIBLE else View.GONE }
    private val user = tv(14f, "#9fb3c8")
    private val answer = tv(16f, "#e6f0ff")
    private var quietSince = 0L
    private var closed = false
    private var live = false
    /** 7.5: the avatar; still in the compact (game) variant. */
    private val orb = OrbView(ctx, still = compact)

    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val d = ctx.resources.displayMetrics.density
        val p = (14 * d).toInt(); setPadding(p, (10 * d).toInt(), p, (10 * d).toInt())
        // 7.5: raised glass panel: dark gradient, a lit edge, a soft shadow
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#F2152B42"), Color.parseColor("#F20B1728"), Color.parseColor("#F205090F"))).apply {
            cornerRadius = 22 * d; setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor("#664FD2FF"))
        }
        elevation = 16 * d
        addView(cam)
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val os = ((if (compact) 26 else 44) * d).toInt()
        head.addView(orb, LinearLayout.LayoutParams(os, os).apply { marginEnd = (10 * d).toInt() })
        head.addView(state, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(head); addView(user); addView(answer)
        state.setShadowLayer(8 * d, 0f, 0f, Color.parseColor("#994FD2FF"))
        if (compact) { state.textSize = 12f; user.visibility = View.GONE; answer.maxLines = 2 }
        else {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, (10 * d).toInt(), 0, 0) }
            row.addView(btn("🎤 Микрофон", true) { onMic() }); row.addView(btn("Открыть") { onOpen() }); row.addView(btn("Закрыть") { onClose() })
            addView(row)
        }
        setOnTouchListener(object : View.OnTouchListener {
            var x0 = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> x0 = e.rawX
                    MotionEvent.ACTION_MOVE -> v.translationX = e.rawX - x0
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (Math.abs(e.rawX - x0) > 160 * d) onClose() else v.translationX = 0f
                    }
                }
                return true
            }
        })
    }

    private fun tv(size: Float, color: String) = TextView(ctx).apply { textSize = size; setTextColor(Color.parseColor(color)); maxLines = 6 }
    /** 7.5: raised pill buttons that visibly sink when pressed. */
    private fun btn(t: String, primary: Boolean = false, f: () -> Unit) = TextView(ctx).apply {
        val d = ctx.resources.displayMetrics.density
        text = t; textSize = 13f; setTextColor(Color.parseColor(if (primary) "#FFFFFF" else "#A8EEFF"))
        setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            if (primary) intArrayOf(Color.parseColor("#FF2F9FD0"), Color.parseColor("#FF125E86"))
            else intArrayOf(Color.parseColor("#FF1C3148"), Color.parseColor("#FF0C1726"))).apply {
            cornerRadius = 18 * d; setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor(if (primary) "#AA8FE6FF" else "#554FD2FF"))
        }
        elevation = 4 * d
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).translationZ(-3 * d).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).translationZ(0f).setDuration(120).start()
            }
            false
        }
        setOnClickListener { f() }
    }

    /** 7.5: the avatar follows what the panel already shows; looks only. */
    private fun orbMode() {
        orb.mode = when {
            Jarvis.speaking() -> OrbView.Mode.SPEAK
            Jarvis.busy -> OrbView.Mode.THINK
            live -> OrbView.Mode.LISTEN
            else -> OrbView.Mode.IDLE
        }
    }
    /** 7.5: 0..1 microphone level for the avatar (only QuickActivity's own recognizer reports one). */
    fun level(v: Float) { orb.level = v }

    fun listening() { quietSince = 0; live = true; state.text = "Слушаю…"; orbMode() }
    fun heard(t: String) { user.text = "«$t»" }
    fun note(t: String) { quietSince = 0; answer.text = t }

    /** Events of Jarvis: the user's phrase, the streamed answer, the end of the task. */
    fun event(o: JSONObject) {
        if (closed) return
        quietSince = 0
        when (o.optString("type")) {
            "user" -> { user.text = "«" + o.optString("text") + "»"; state.text = "Думаю…"; answer.text = "" }
            "say_part" -> { state.text = "Отвечаю…"; answer.text = (answer.text.toString() + " " + o.optString("text")).trim() }
            "say" -> { state.text = "Джарвис"; answer.text = o.optString("text") }
            "step" -> if (answer.text.isEmpty()) state.text = o.optString("text").take(60)
            "error" -> { state.text = "Джарвис"; answer.text = o.optString("text") }
        }
        when (o.optString("type")) {
            "user" -> { live = false; orb.mode = OrbView.Mode.THINK }
            "say_part" -> orb.mode = OrbView.Mode.SPEAK
            "say", "error" -> { live = false; orbMode() }
        }
        arm()
    }

    /** Closes itself a few seconds after the answer and the voice are done. */
    fun arm() { h.removeCallbacks(check); h.postDelayed(check, 1500) }
    private val check = object : Runnable {
        override fun run() {
            if (closed) return
            cam.visibility = if (GestureCam.on) View.VISIBLE else View.GONE
            if (!live || Jarvis.speaking() || Jarvis.busy) orbMode()
            // 6.3: gestures work while the window is open, so it stays open while the camera is on
            if (Jarvis.busy || Jarvis.speaking() || GestureCam.on) { quietSince = 0; h.postDelayed(this, 1000); return }
            val now = SystemClock.elapsedRealtime()
            if (quietSince == 0L) quietSince = now
            if (now - quietSince > 5000) onClose() else h.postDelayed(this, 1000)
        }
    }
    fun dispose() { closed = true; h.removeCallbacksAndMessages(null) }
}

/** The floating window itself (TYPE_APPLICATION_OVERLAY). Needs «Поверх других окон». */
object Overlay {
    private val main = Handler(Looper.getMainLooper())
    private var panel: Panel? = null
    private var wm: WindowManager? = null
    @Volatile private var hintedWake = false
    /** 6.3: the floating window is on screen (gestures keep working while it is). */
    @Volatile var isShown = false; private set

    fun granted(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

    fun locked(ctx: Context) = (ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    /** The app on screen is a game: show the small variant. Needs the Accessibility service, otherwise false. */
    fun inGame(ctx: Context): Boolean = runCatching {
        val pkg = JarvisAccess.instance?.currentApp().orEmpty()
        if (pkg.isBlank()) return false
        val info = ctx.packageManager.getApplicationInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 26) info.category == android.content.pm.ApplicationInfo.CATEGORY_GAME
        else @Suppress("DEPRECATION") (info.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0
    }.getOrDefault(false)

    fun enabled() = Jarvis.prefs.overlay

    /** The wake word was heard: show the window or the lock-screen panel (nothing at all = old behaviour). */
    fun onWake(ctx: Context, heardText: String) {
        val a = ctx.applicationContext
        main.post {
            val ok = granted(a)
            when (WindowChoice.pick(enabled(), ok, MainActivity.visible, locked(a))) {
                "window" -> show(a, heardText)
                "lock" -> runCatching { a.startActivity(Intent(a, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_SHOW, heardText).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else -> if (enabled() && !ok && !Jarvis.prefs.overlayAsked && !hintedWake) {
                    hintedWake = true
                    Jarvis.say("Сэр, я могу отвечать в окне поверх приложений. Нажмите плитку или виджет Джарвиса, и я открою нужную настройку.")
                }
            }
        }
    }

    private fun show(ctx: Context, heardText: String) {
        hideNow()
        val compact = WindowChoice.compact(inGame(ctx))
        val p = Panel(ctx, compact, { mic(ctx) }, { openApp(ctx) }, { hide() })
        val d = ctx.resources.displayMetrics.density
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (compact) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(
            if (compact) WindowManager.LayoutParams.WRAP_CONTENT else WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            flags, PixelFormat.TRANSLUCENT)
        lp.gravity = if (compact) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM
        lp.y = (if (compact) 40 else 24) * d.toInt()
        if (!compact) { lp.x = 0 }
        val frame: View = if (compact) p.view else FrameLayout(ctx).apply { setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0); addView(p.view) }
        val w = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (runCatching { w.addView(frame, lp) }.isFailure) { p.dispose(); return }
        wm = w; panel = p; shown = frame; isShown = true
        p.listening(); if (heardText.isNotBlank()) { p.heard(heardText) }
        Jarvis.overlayHook = { o -> main.post { p.event(o) } }
        p.arm()
    }
    private var shown: View? = null

    fun hide() { main.post { hideNow() } }

    /** Main thread. show() calls it directly, so the removal of the old window can never land after the new one is added. */
    private fun hideNow() {
        Jarvis.overlayHook = null
        panel?.dispose(); panel = null
        val had = shown != null
        shown?.let { v -> runCatching { wm?.removeView(v) } }; shown = null; isShown = false
        if (had) GestureCam.checkVisible()
    }

    private fun openApp(ctx: Context) {
        hide()
        runCatching { ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }

    private fun mic(ctx: Context) {
        hide()
        runCatching { ctx.startActivity(Intent(ctx, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** First call without the permission: say why, open the settings page. */
    fun askPermission(ctx: Context) {
        Jarvis.prefs.set("overlayAsked", "true")
        Jarvis.say("Сэр, чтобы отвечать в окне поверх приложений, мне нужно разрешение «Поверх других окон». Открываю настройку, включите Джарвиса в списке.")
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/**
 * Light translucent screen for the tile and the widget: listens, shows the compact panel (also over the lock screen).
 * Without the overlay permission (or with the switch off) it does what it always did: opens the app.
 */
class QuickActivity : Activity() {
    companion object {
        const val EXTRA_SHOW = "show"
        /** 6.3: the light screen is open (gestures keep working while it is). */
        @Volatile var alive = 0
    }

    private var panel: Panel? = null
    private var rec: SpeechRecognizer? = null
    private var lastPartial = ""
    private var heardOnce = false
    private var locked = false
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Jarvis.init(this)
        alive++
        locked = Overlay.locked(this)
        val showOnly = intent.getStringExtra(EXTRA_SHOW)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        val granted = Overlay.granted(this)
        val choice = WindowChoice.pick(Overlay.enabled(), granted, false, locked)
        if (choice == "app" && showOnly == null) {
            if (Overlay.enabled() && !granted && !Jarvis.prefs.overlayAsked) { Overlay.askPermission(this); finish(); return }
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_LISTEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish(); return
        }
        val d = resources.displayMetrics.density
        val p = Panel(this, false, { listen() }, { openApp() }, { finish() })
        panel = p
        val root = FrameLayout(this)
        root.setOnClickListener { finish() }
        root.addView(p.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins((12 * d).toInt(), 0, (12 * d).toInt(), (24 * d).toInt())
        })
        setContentView(root)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        Jarvis.overlayHook = { o -> h.post { panel?.event(o) } }
        if (showOnly != null) { p.listening(); p.heard(showOnly); p.arm() } else listen()
    }

    private fun openApp() {
        val go = { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }
        if (locked && Build.VERSION.SDK_INT >= 26)
            (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { go() }
            })
        else go()
    }

    private fun listen() {
        val p = panel ?: return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_LISTEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { p.note("На телефоне нет распознавания речи."); p.arm(); return }
        if (rec == null) rec = runCatching { SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(l) } }.getOrNull()
        val r = rec ?: run { p.note("Не удалось включить распознавание речи."); p.arm(); return }
        lastPartial = ""
        p.listening()
        WakeService.hold(true)
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        h.postDelayed({ runCatching { r.startListening(i) }.onFailure { WakeService.hold(false); p.note("Микрофон занят."); p.arm() } }, if (WakeService.running) 300L else 0L)
    }

    private val HANDS = Regex("^\\s*(сам|сама|руками|сделай сам|сделай сама)[,:!. ]+", RegexOption.IGNORE_CASE)

    private fun got(text: String) {
        val p = panel ?: return
        if (text.isBlank()) { p.note("Не расслышал."); p.arm(); return }
        heardOnce = true
        p.heard(text)
        // the «Руки» mode drives other apps: that needs an unlocked phone
        if (locked && HANDS.containsMatchIn(text)) { Jarvis.say("Сэр, разблокируйте телефон, и я продолжу."); p.arm(); return }
        Jarvis.handle(text)
        p.arm()
    }

    private val l = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { panel?.level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { lastPartial = it; panel?.heard(it) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onError(error: Int) {
            WakeService.hold(false)
            if (lastPartial.isNotBlank()) { val t = lastPartial; lastPartial = ""; got(t); return }
            panel?.note(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "Не расслышал. Нажмите «Микрофон»." else "Распознавание не сработало ($error).")
            panel?.arm()
        }
        override fun onResults(results: Bundle?) {
            WakeService.hold(false)
            got(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: lastPartial)
        }
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        runCatching { rec?.destroy() }; rec = null
        WakeService.hold(false)
        Jarvis.overlayHook = null
        panel?.dispose()
        alive = (alive - 1).coerceAtLeast(0)
        GestureCam.checkVisible()
        super.onDestroy()
    }
}
