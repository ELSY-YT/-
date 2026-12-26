package com.jarvis.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

class MainActivity : Activity() {
    companion object {
        private const val PICK_MODEL = 2
        private const val SAVE_REPORT = 3
        private const val PICK_PHOTO = 4
        private const val SAVE_CLEAN = 5
        const val EXTRA_PHOTO = "photo"                         // 6.8: «разбери фото» / «убери геометку»: open the photo picker here
        private const val REQ_MIC = 10
        @Volatile var visible = false
        /** 6.3: the app is on screen (started, maybe under a dialog); gestures turn off when it is not. */
        @Volatile var started = false
        const val EXTRA_LISTEN = "listen"
        const val EXTRA_PERM = "perm"                           // a command needs a runtime permission: ask it here
        private const val REQ_RUNTIME = 20
        const val ACTION_LISTEN = "com.jarvis.app.LISTEN"       // widget and the «Спросить голосом» shortcut
        const val ACTION_COMMANDS = "com.jarvis.app.COMMANDS"   // the «Команды» shortcut
    }

    private lateinit var web: WebView
    private var recognizer: SpeechRecognizer? = null
    private var pageReady = false
    private var listenWhenReady = false
    private var tabWhenReady: String? = null
    private var listenAt = 0L
    private var listening = false          // one recognition at a time: a second tap stops it instead of crashing into ERROR_RECOGNIZER_BUSY
    private var mode = 0                   // 0 = the user asked, 1 = the one retry after «не расслышал», 2 = a follow-up after an answer
    private var lastPartial = ""
    private var resumed = false
    private var photoMode = "analyze"
    @Volatile private var cleanPending: ByteArray? = null
    private var voiceAt = 0L               // when the last command came from this mic: then the follow-up listens here
    private val followPoll = object : Runnable {
        override fun run() {
            if (!resumed || listening || android.os.SystemClock.elapsedRealtime() - voiceAt > 120_000) return
            if (Jarvis.takeFollow()) { listen(2); return }
            if (!Jarvis.busy && !Jarvis.followWaiting()) return   // a command, not a question: nothing to follow
            web.postDelayed(this, 400)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#05080f")
        window.navigationBarColor = Color.parseColor("#05080f")
        Jarvis.init(this)

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(Color.parseColor("#05080f"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "J")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, req.url)) }
                return true
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                tabWhenReady?.let { tabWhenReady = null; event("tab", "t" to it) }
                if (listenWhenReady) { listenWhenReady = false; listen() }
            }
        }
        Jarvis.listener = { ev -> runOnUiThread { js("onJ(" + JSONObject.quote(ev.toString()) + ")") } }
        web.loadUrl("file:///android_asset/www/index.html")
        if (Jarvis.prefs.wake && !WakeService.running) WakeService.start(this)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /** Tile, widget, shortcut, headset button or "assist" gesture: start listening right away. */
    private fun handleIntent(i: Intent?) {
        i?.getStringExtra(EXTRA_PERM)?.let { p ->
            i.removeExtra(EXTRA_PERM)
            if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) Jarvis.afterPerm(true)
            else requestPermissions(arrayOf(p), REQ_RUNTIME)
            return
        }
        i?.getStringExtra(EXTRA_PHOTO)?.let { m -> i.removeExtra(EXTRA_PHOTO); pickPhoto(m); return }
        if (i?.action == ACTION_COMMANDS) { if (pageReady) event("tab", "t" to "cmd") else tabWhenReady = "cmd"; return }
        val wantListen = i?.getBooleanExtra(EXTRA_LISTEN, false) == true || i?.action == ACTION_LISTEN ||
            i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND
        if (!wantListen) return
        if (pageReady) listen() else listenWhenReady = true
    }

    override fun onDestroy() {
        runCatching { recognizer?.destroy() }; recognizer = null; listening = false
        WakeService.hold(false)
        Jarvis.listener = null
        super.onDestroy()
    }

    private fun js(code: String) { if (pageReady) web.evaluateJavascript(code, null) }

    private fun event(type: String, vararg kv: Pair<String, Any?>) {
        val o = JSONObject().put("type", type); for ((k, v) in kv) o.put(k, v)
        js("onJ(" + JSONObject.quote(o.toString()) + ")")
    }

    // ---------- voice ----------

    private fun listen(m: Int = 0) {
        if (m == 0) web.removeCallbacks(followPoll)
        if (listening) {
            if (android.os.SystemClock.elapsedRealtime() - listenAt < 15000) { runCatching { recognizer?.stopListening() }; return }
            // the recognizer never answered: start over with a fresh one
            listening = false; runCatching { recognizer?.destroy() }; recognizer = null
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            event("error", "text" to "На телефоне нет распознавания речи. Поставь «Google» или пиши текстом."); return
        }
        if (recognizer == null) {
            recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(listenerObj) } }.getOrNull()
                ?: run { event("error", "text" to "Не удалось включить распознавание речи. Пиши текстом."); return }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)   // offline if the Russian voice pack is installed
            // end of speech a little sooner after a pause (recognizers that ignore these keep their own timing)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
        listening = true; listenAt = android.os.SystemClock.elapsedRealtime()
        mode = m; lastPartial = ""
        event("listening", "on" to true)
        if (m == 2) event("hint", "text" to "Слушаю продолжение…")
        // the wake-word listener holds the mic: let it step aside first, then start
        val wasWaking = WakeService.running
        WakeService.hold(true)
        web.postDelayed({
            if (!listening) return@postDelayed
            runCatching { recognizer?.startListening(i) }.onFailure {
                listening = false; WakeService.hold(false); event("listening", "on" to false)
                event("hint", "text" to "Микрофон занят. Повтори через секунду.")
            }
        }, if (wasWaking) 300L else 0L)
    }

    private val listenerObj = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { event("rms", "v" to rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { event("listening", "on" to false) }
        override fun onError(error: Int) {
            listening = false
            WakeService.hold(false)
            event("listening", "on" to false)
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                runCatching { recognizer?.destroy() }; recognizer = null   // a fresh one next time
            }
            val miss = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            // the recognizer showed words on the way but gave no final text: take them
            Trace.add("asr", "ошибка $error, частично: «$lastPartial»")
            if (miss && lastPartial.isNotBlank()) { val p = lastPartial; lastPartial = ""; voiceAt = android.os.SystemClock.elapsedRealtime(); Jarvis.handle(p); startFollowPoll(); return }
            if (miss && mode == 2) { event("hint", "text" to "Нажми и говори"); return }   // no follow-up came: just stop quietly
            if (miss && mode == 0) {
                // one more try, with a short spoken hint; the mic opens after the voice is done, so it does not hear itself
                event("hint", "text" to "Не расслышал. Повторите…")
                Jarvis.say("Не расслышал, повторите.")
                retryAfterVoice(0)
                return
            }
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не расслышал."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Нет сети для распознавания. Скачай русский офлайн-пакет: Настройки Google → Голосовой ввод."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет доступа к микрофону. Настройки Джарвиса → Разрешения → Микрофон."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознавание было занято. Нажми ещё раз."
                SpeechRecognizer.ERROR_CLIENT -> "Остановлено."
                else -> "Ошибка распознавания ($error)."
            }
            event("hint", "text" to msg)
        }
        override fun onResults(results: Bundle?) {
            listening = false
            WakeService.hold(false)
            event("listening", "on" to false)
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() } ?: lastPartial
            if (text.isBlank()) return
            voiceAt = android.os.SystemClock.elapsedRealtime()
            Jarvis.handle(text)
            startFollowPoll()
        }
        override fun onPartialResults(partial: Bundle?) {
            partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { lastPartial = it; event("partial", "text" to it) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RUNTIME) Jarvis.afterPerm(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        if (requestCode == REQ_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (Jarvis.prefs.wake && !WakeService.running) WakeService.start(this) else listen()
        } else if (requestCode == REQ_MIC) {
            event("hint", "text" to "Без микрофона я понимаю только текст. Доступ: Настройки Джарвиса → Разрешения → Микрофон.")
        }
        event("perms")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == PICK_MODEL && resultCode == RESULT_OK && uri != null) Jarvis.models.import(contentResolver, uri)
        if (requestCode == PICK_PHOTO && resultCode == RESULT_OK && uri != null) { val m = photoMode; Thread { Jarvis.photoPicked(uri, m) }.start() }
        if (requestCode == SAVE_CLEAN) {
            val data = cleanPending; cleanPending = null
            val ok = resultCode == RESULT_OK && uri != null && data != null &&
                runCatching { contentResolver.openOutputStream(uri)?.use { it.write(data) } != null }.getOrDefault(false)
            if (ok) PhotoTool.cleanUri = uri
            event("osint", "ev" to "cleaned", "ok" to ok, "where" to "выбранную папку")
        }
        // 6.7: «Сохранить отчёт»: the Markdown goes where the user chose (Загрузки by default)
        if (requestCode == SAVE_REPORT && resultCode == RESULT_OK && uri != null) {
            val ok = runCatching { contentResolver.openOutputStream(uri)?.use { it.write((Jarvis.reportMarkdown() ?: "").toByteArray()) } != null }.getOrDefault(false)
            event("recon", "ev" to "saved", "ok" to ok)
        }
    }

    /** 6.8: the system photo picker (no gallery permission); older phones get the document picker for images. */
    private fun pickPhoto(mode: String) {
        photoMode = if (mode == "clean") "clean" else "analyze"
        val picker = Build.VERSION.SDK_INT >= 33 ||
            (Build.VERSION.SDK_INT >= 30 && android.os.ext.SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2)
        val i = if (picker) Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
            else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        runCatching {
            @Suppress("DEPRECATION") startActivityForResult(i, PICK_PHOTO)
        }.onFailure {
            runCatching { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK_PHOTO) }
        }
    }

    override fun onResume() {
        super.onResume(); resumed = true; visible = true; Overlay.hide(); event("perms"); event("vis", "on" to true)
        if (Jarvis.prefs.wake && !WakeService.running) WakeService.start(this)
    }

    override fun onStart() { super.onStart(); started = true }

    override fun onStop() { started = false; GestureCam.checkVisible(); super.onStop() }

    override fun onPause() { resumed = false; visible = false; web.removeCallbacks(followPoll); event("vis", "on" to false); super.onPause() }

    /** After a spoken answer to a voice question: listen once more without a tap (Settings → Поведение). */
    private fun startFollowPoll() {
        web.removeCallbacks(followPoll)
        if (Jarvis.prefs.followUp) web.postDelayed(followPoll, 600)
    }

    /** Opens the mic for the retry once the hint has been said (gives up after ~6 s of waiting for the voice). */
    private fun retryAfterVoice(tries: Int) {
        web.postDelayed({
            if (!resumed || listening) return@postDelayed
            if (Jarvis.speaking() && tries < 15) retryAfterVoice(tries + 1) else listen(1)
        }, if (tries == 0) 700L else 400L)
    }

    // ---------- page bridge ----------

    private fun perms(): JSONObject {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return JSONObject()
            .put("access", JarvisAccess.enabled)
            .put("mic", has(Manifest.permission.RECORD_AUDIO))
            .put("contacts", has(Manifest.permission.READ_CONTACTS))
            .put("dnd", nm.isNotificationPolicyAccessGranted)
            .put("write", Settings.System.canWrite(this))
            .put("listen", NotifService.enabled(this))
            .put("notif", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS))
            .put("calendar", has(Manifest.permission.READ_CALENDAR))
            .put("calls", has(Manifest.permission.READ_CALL_LOG))
            .put("camera", has(Manifest.permission.CAMERA))
    }

    /** The log with a header: app and Android version, phone, model, memory. */
    private fun traceText(): String {
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        @Suppress("DEPRECATION") val vc = pi?.versionCode ?: 0
        val mi = android.app.ActivityManager.MemoryInfo().also { (getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it) }
        val head = "Джарвис ${pi?.versionName} ($vc), Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}, " +
            "RAM ${mi.totalMem / 1048576} МБ (свободно ${mi.availMem / 1048576}), мозг: ${Jarvis.prefs.backend} ${Jarvis.prefs.localModel.substringAfterLast('/')}, " +
            "потоки ${Jarvis.prefs.threads}, ctx ${Jarvis.prefs.nCtx}, Руки ${if (JarvisAccess.enabled) "вкл" else "выкл"}"
        return head + "\n" + Trace.text().ifEmpty { "(журнал пуст)" }
    }

    inner class Bridge {
        @JavascriptInterface fun send(text: String) = Jarvis.handle(text)
        @JavascriptInterface fun hands(text: String) = Jarvis.handle(text, handsMode = true)
        @JavascriptInterface fun listen() = runOnUiThread { this@MainActivity.listen() }
        @JavascriptInterface fun stopListen() = runOnUiThread { recognizer?.stopListening() }
        @JavascriptInterface fun stop() = Jarvis.stop()
        @JavascriptInterface fun busy() = Jarvis.busy
        @JavascriptInterface fun gestures() = GestureCam.on
        @JavascriptInterface fun waking() = WakeService.running
        // 7.5: looks only: the avatar shows «Говорю» and honours the system «remove animations»
        @JavascriptInterface fun speaking() = Jarvis.speaking()
        @JavascriptInterface fun reduceMotion() = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)

        @JavascriptInterface fun commands(): String = Jarvis.store.toJson().toString()
        @JavascriptInterface fun saveCommand(json: String): String = runCatching {
            val c = UserCommand.of(JSONObject(json))
            if (c.name.isBlank()) return "нужно имя"
            if (c.steps.isEmpty()) return "нужен хотя бы один шаг"
            Jarvis.store.put(c); ""
        }.getOrElse { "ошибка: ${it.message}" }
        @JavascriptInterface fun deleteCommand(name: String) = Jarvis.store.remove(name)
        @JavascriptInterface fun runCommand(name: String) = Jarvis.runCommand(name)
        @JavascriptInterface fun confirm(json: String) = Jarvis.confirm(json)
        @JavascriptInterface fun discard() = Jarvis.discard()
        @JavascriptInterface fun actions(): String = org.json.JSONArray(Brain.ACTIONS.map {
            JSONObject().put("name", it.name).put("arg", it.arg).put("about", it.about) }).toString()
        @JavascriptInterface fun notes(): String = Jarvis.actions.notesJson().toString()
        @JavascriptInterface fun history(): String = Jarvis.history.toJson().toString()
        @JavascriptInterface fun memory(): String = Jarvis.memory.toJson().toString()
        @JavascriptInterface fun forgetFact(text: String) { Jarvis.memory.removeExact(text) }
        /** Instant commands by group plus the user's own, for «что ты умеешь». */
        @JavascriptInterface fun help(): String {
            val arr = org.json.JSONArray(Brain.HELP.map { (g, l) -> JSONObject().put("group", g).put("items", org.json.JSONArray(l)) })
            val own = Jarvis.store.all().map { it.triggers.firstOrNull() ?: it.name }
            if (own.isNotEmpty()) arr.put(JSONObject().put("group", "Свои команды").put("items", org.json.JSONArray(own)))
            return arr.toString()
        }

        // 5.3: the debug log (Settings → «Журнал»)
        @JavascriptInterface fun trace(): String = traceText()
        @JavascriptInterface fun clearTrace() { Trace.clear(); Thread { Trace.flush() }.start() }
        @JavascriptInterface fun shareTrace() = runOnUiThread {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Джарвис: журнал").putExtra(Intent.EXTRA_TEXT, traceText()), "Отправить лог"))
            }
        }

        // 6.7: the Recon screen
        @JavascriptInterface fun reconLast(): String = Jarvis.reconLast()?.toString() ?: ""
        @JavascriptInterface fun saveReport() = runOnUiThread {
            if (Jarvis.reportMarkdown() == null) return@runOnUiThread
            runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/markdown").putExtra(Intent.EXTRA_TITLE, Jarvis.reportName()), SAVE_REPORT)
            }.onFailure { shareReport() }
        }
        @JavascriptInterface fun shareReport() = runOnUiThread {
            val md = Jarvis.reportMarkdown() ?: return@runOnUiThread
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, Jarvis.reportName()).putExtra(Intent.EXTRA_TEXT, md), "Поделиться отчётом"))
            }
        }

        // 6.8: «Номер», «Дорки», «Фото» in Recon
        @JavascriptInterface fun phoneCheck(num: String, bank: Boolean): String {
            val d = num.replace(Regex("[^0-9]"), "")
            return PhoneCheck.json(PhoneCheck.check(num, bank, codeAsk = !num.trim().startsWith("+") && d.length <= 5)).toString()
        }
        @JavascriptInterface fun dorks(domain: String): String {
            val d = Dorks.target(domain) ?: return JSONObject().put("error", Dorks.ONLY_DOMAIN).toString()
            return Dorks.json(d).put("first", !Jarvis.prefs.dorkWarned).toString()
        }
        @JavascriptInterface fun analyzeAll(text: String) = Jarvis.analyzeAll(text)
        @JavascriptInterface fun linkCheck(text: String): String = LinkCheck.json(LinkCheck.analyze(text)).toString()
        @JavascriptInterface fun mailCheck(text: String): String = MailHdr.json(MailHdr.analyze(text)).toString()
        @JavascriptInterface fun dorkUrl(engine: String, q: String): String = Dorks.url(engine, q)
        @JavascriptInterface fun openExt(url: String) = runOnUiThread {
            if (url.startsWith("https://") || url.startsWith("http://") || url.startsWith("geo:"))
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
        @JavascriptInterface fun openMap(lat: String, lon: String) = runOnUiThread {
            val la = lat.toDoubleOrNull() ?: return@runOnUiThread; val lo = lon.toDoubleOrNull() ?: return@runOnUiThread
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$la,$lo?q=$la,$lo(Фото)"))) }.onFailure {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=$la,$lo"))) }
            }
        }
        @JavascriptInterface fun pickPhoto(mode: String) = runOnUiThread { this@MainActivity.pickPhoto(mode) }
        @JavascriptInterface fun photoLast(): String = PhotoTool.last?.toString() ?: ""
        @JavascriptInterface fun cleanPhoto() {
            val u = PhotoTool.current ?: return
            if (Build.VERSION.SDK_INT >= 29) { Thread { Jarvis.photoClean() }.start(); return }
            Thread {
                val data = runCatching { PhotoTool.cleanBytes(this@MainActivity, u) }.getOrNull()
                runOnUiThread {
                    if (data == null) { event("osint", "ev" to "cleaned", "ok" to false); return@runOnUiThread }
                    cleanPending = data
                    runCatching {
                        @Suppress("DEPRECATION")
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("image/jpeg").putExtra(Intent.EXTRA_TITLE, PhotoTool.cleanName()), SAVE_CLEAN)
                    }
                }
            }.start()
        }
        /** Only on the user's tap: the clean copy into the system share sheet (Google Lens, Яндекс, messengers). */
        @JavascriptInterface fun shareClean() = runOnUiThread {
            val u = PhotoTool.cleanUri ?: return@runOnUiThread
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Отправить чистую копию"))
            }
        }

        @JavascriptInterface fun prefs(): String = Jarvis.prefs.toJson().toString()
        @JavascriptInterface fun setPref(key: String, value: String) {
            Jarvis.prefs.set(key, value)
            if (key == "ttsEngine") Jarvis.initTts() else if (key.startsWith("voice")) Jarvis.applyVoice()
            if (key == "overlay" && value == "true") runOnUiThread { if (!Overlay.granted(this@MainActivity)) Overlay.askPermission(this@MainActivity) }
            if (key == "wake") runOnUiThread {
                if (value != "true") WakeService.stop(this@MainActivity)
                else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                else WakeService.start(this@MainActivity)
            }
        }
        @JavascriptInterface fun voices(): String = Jarvis.voicesJson().toString()
        @JavascriptInterface fun engines(): String = Jarvis.enginesJson().toString()
        @JavascriptInterface fun testVoice() = Jarvis.testVoice()
        @JavascriptInterface fun models(): String = Jarvis.models.state().toString()
        @JavascriptInterface fun download(id: String): String = Jarvis.models.download(id) ?: ""
        @JavascriptInterface fun cancelDownload() = Jarvis.models.cancel()
        @JavascriptInterface fun deleteModel(path: String) = Jarvis.models.delete(path)
        @JavascriptInterface fun useModel(path: String) { LlamaBridge.unload(); Jarvis.prefs.set("localModel", path); Jarvis.prefs.set("backend", "local"); Jarvis.warm() }
        @JavascriptInterface fun pickModel() = runOnUiThread {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_MODEL)
        }

        @JavascriptInterface fun perms(): String = this@MainActivity.perms().toString()
        @JavascriptInterface fun perm(name: String) = runOnUiThread {
            when (name) {
                "access" -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                "restricted" -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                "mic" -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                "contacts" -> requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 11)
                "notif" -> if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12)
                "calendar" -> requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 13)
                "calls" -> requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 14)
                "camera" -> requestPermissions(arrayOf(Manifest.permission.CAMERA), 15)
                "listen" -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                "dnd" -> startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                "write" -> startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }
}

/** Quick Settings tile: pull down the shade, tap «Джарвис», speak. */
class JarvisTile : TileService() {
    override fun onStartListening() {
        runCatching {
            qsTile?.let { t ->
                t.state = android.service.quicksettings.Tile.STATE_INACTIVE; t.label = "Джарвис"
                if (Build.VERSION.SDK_INT >= 29) t.subtitle = "Спросить голосом"
                t.updateTile()
            }
        }
    }

    // on the lock screen: unlock first, then listen
    override fun onClick() { if (isLocked) unlockAndRun { go() } else go() }

    private fun go() {
        val i = Intent(this, QuickActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
