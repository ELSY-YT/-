package com.jarvis.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** The whole assistant in one place; the screen (MainActivity) only shows its events. */
object Jarvis {
    lateinit var prefs: Prefs; private set
    lateinit var store: CommandStore; private set
    lateinit var models: Models; private set
    lateinit var actions: Actions; private set
    private lateinit var brain: Brain
    lateinit var memory: MemStore; private set
    lateinit var shopList: ShopList; private set
    lateinit var history: History; private set
    private lateinit var hands: Hands
    private lateinit var app: Context
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile var inited = false; private set
    private val queued = java.util.concurrent.ConcurrentLinkedQueue<String>()   // reminders that came before the voice was ready

    @Volatile var busy = false; private set
    @Volatile private var pending: UserCommand? = null      // a new command waiting for "да"
    var listener: ((JSONObject) -> Unit)? = null
    /** 6.2: the floating window / light screen also gets every event. */
    @Volatile var overlayHook: ((JSONObject) -> Unit)? = null
    fun forgetChat() = brain.forget()

    /** 6.2: the first time the wake-word service runs, offer to leave battery optimization; only «да» opens the system dialog. */
    fun offerBattery(ctx: Context) {
        if (prefs.batteryAsked) return
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (Build.VERSION.SDK_INT < 23 || pm.isIgnoringBatteryOptimizations(ctx.packageName)) return
        prefs.set("batteryAsked", "true")
        suggested = Step("battery_opt", ""); suggestedAt = android.os.SystemClock.elapsedRealtime()
        say("Сэр, чтобы я не засыпал в фоне и слышал слово «Джарвис», лучше исключить меня из экономии батареи. Открыть настройку? Скажите «да».")
    }

    private const val CH = "jarvis"
    private const val NOTE_ID = 7
    const val ACTION_STOP = "com.jarvis.app.STOP"

    @Synchronized
    fun init(ctx: Context) {
        if (inited) return
        app = ctx.applicationContext
        // 5.3: the debug log survives restarts and crashes (Settings → «Журнал»)
        Trace.load(File(app.filesDir, "trace.txt"))
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            runCatching { Trace.add("crash", "${th.name}: $e " + e.stackTrace.take(4).joinToString(" < ")); Trace.flush() }
            prev?.uncaughtException(th, e)
        }
        LlamaBridge.init(app.applicationInfo.nativeLibraryDir)
        prefs = Prefs(File(app.filesDir, "prefs.json"))
        store = CommandStore(File(app.filesDir, "commands.json"))
        models = Models(File(app.filesDir, "models"), prefs)
        brain = Brain(store)
        memory = MemStore(File(app.filesDir, "memory.json"))
        history = History(File(app.filesDir, "history.json"))
        brain.mem = memory
        shopList = ShopList(File(app.filesDir, "shop.json"))
        brain.shop = shopList
        actions = Actions(app, store) { say(it) }
        actions.mem = memory
        actions.shop = shopList
        actions.nightDim = { prefs.nightDim }
        actions.onAsk = { prefix, question -> asked = prefix; askedAt = android.os.SystemClock.elapsedRealtime(); say(question); askFollow() }
        actions.research = { kind, v -> when (kind) { "web" -> webAnswer(v); "full" -> fullRecon(v); "me" -> meCheck(); else -> recon(v) } }
        actions.onReconAsk = { t -> emit("recon", "ev" to "ask", "target" to t, "q" to FullRecon.ASK) }
        actions.onHelp = { emit("help") }
        actions.onOsint = { v -> osint(v) }
        actions.onForeign = { line, phrase, lang -> foreign(line, phrase, lang) }
        actions.onSuggest = { step, question -> suggested = step; suggestedAt = android.os.SystemClock.elapsedRealtime(); say(question); askFollow() }
        // 6.3: hand gestures through the camera (on only by voice)
        actions.onGestures = { want -> if (want) GestureCam.start(app) { say(it) } else if (GestureCam.on) { GestureCam.stop("голос"); "Жесты выключены, камера отключена." } else "Жесты и так выключены." }
        GestureCam.onGesture = { g -> gesture(g) }
        GestureCam.onState = { on -> emit("gestures", "on" to on) }
        GestureCam.onIdleOff = { say("Две минуты без жестов, выключил камеру.") }
        hands = Hands({ llm() }, actions, { prefs.handsSteps }, { prefs.backend == "local" && "0.5B" in prefs.localModel })
        initTts()
        if (Build.VERSION.SDK_INT >= 26) {
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CH, "Джарвис работает", NotificationManager.IMPORTANCE_LOW))
        }
        // low on memory: let go of the model (about 0.4-1 GB) instead of getting the whole app killed; it loads again on the next question
        app.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) releaseModel()
            }
            override fun onLowMemory() = releaseModel()
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
        })
        inited = true
        warm()
    }

    /** Frees the local model when the phone runs out of memory. Runs on the worker, so never in the middle of an answer. */
    fun releaseModel() {
        if (busy || !LlamaBridge.isLoaded) return
        runCatching { worker.execute { if (!busy) runCatching { LlamaBridge.unload() } } }
    }

    /** Loads the local model in the background so the first answer does not wait for it. */
    fun warm() {
        worker.execute {
            runCatching {
                if (prefs.backend == "local" && prefs.localModel.isNotEmpty() && File(prefs.localModel).exists())
                    LlamaBridge.ensure(prefs.localModel, prefs.nCtx, prefs.threads)
            }
        }
        idleLater()
    }

    // ---------- free the model after a quiet spell (Settings → Поведение) ----------
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleR = Runnable { if (!busy) releaseModel() }

    /** Called after every task: N minutes later, if nothing else happened, the model leaves RAM (it loads again on the next question). */
    private fun idleLater() {
        main.removeCallbacks(idleR)
        val m = prefs.idleMin
        if (m > 0) main.postDelayed(idleR, m * 60_000L)
    }

    // ---------- follow-up without the wake word ----------
    @Volatile private var followAt = 0L

    /** After an answer or a question back: the next phrase within a few seconds needs no «Джарвис». */
    private fun askFollow() { if (prefs.followUp) followAt = android.os.SystemClock.elapsedRealtime() }

    /** For the mic (screen or wake-word service): true once, when the answer has been said and a follow-up may come. */
    @Synchronized fun takeFollow(): Boolean {
        val at = followAt
        if (at == 0L || busy || speaking()) return false
        followAt = 0L
        return android.os.SystemClock.elapsedRealtime() - at < 120_000
    }

    fun followWaiting() = followAt != 0L

    /** (Re)creates the speech engine with the chosen engine, voice, pitch and rate. */
    fun initTts() {
        ttsReady = false
        tts?.shutdown()
        val listener = TextToSpeech.OnInitListener { st ->
            if (st == TextToSpeech.SUCCESS) { applyVoice(); ttsReady = true; while (true) say(queued.poll() ?: break) }
        }
        tts = if (prefs.ttsEngine.isBlank()) TextToSpeech(app, listener) else TextToSpeech(app, listener, prefs.ttsEngine)
    }

    fun applyVoice() {
        val t = tts ?: return
        t.language = Locale("ru", "RU")
        if (prefs.voiceName.isNotBlank()) runCatching { t.voices?.firstOrNull { it.name == prefs.voiceName }?.let { t.voice = it } }
        t.setPitch(prefs.voicePitch)
        t.setSpeechRate(prefs.voiceRate)
    }

    /** Russian voices of the current engine, for the settings screen. */
    fun voicesJson(): org.json.JSONArray {
        val arr = org.json.JSONArray()
        runCatching {
            tts?.voices?.filter { it.locale.language == "ru" }?.sortedBy { it.name }?.forEach {
                arr.put(JSONObject().put("name", it.name).put("net", it.isNetworkConnectionRequired)
                    .put("q", it.quality).put("male", it.name.contains("male", true) && !it.name.contains("female", true)))
            }
        }
        return arr
    }

    fun enginesJson(): org.json.JSONArray {
        val arr = org.json.JSONArray()
        runCatching { tts?.engines?.forEach { arr.put(JSONObject().put("pkg", it.name).put("label", it.label)) } }
        return arr
    }

    fun testVoice() {
        if (!ttsReady) return
        applyVoice()
        tts?.speak(if (prefs.sir) "Все системы в норме, сэр. Чем могу помочь?" else "Все системы в норме. Чем могу помочь?",
            TextToSpeech.QUEUE_FLUSH, null, "test")
    }

    fun speaking() = runCatching { tts?.isSpeaking == true }.getOrDefault(false)

    fun llm(): Llm = if (prefs.backend == "ollama") OllamaLlm(prefs) else LocalLlm(prefs)

    /** Step lines go to the screen and to the debug log. */
    private val stepLog: (String) -> Unit = { emit("step", "text" to it); Trace.add("step", it) }

    /** A permission dialog was answered: the command that asked runs again, or the user hears how to allow it later. */
    fun afterPerm(granted: Boolean) {
        val s = actions.permStep ?: return
        actions.permStep = null
        Trace.add("perm", "${s.a} " + if (granted) "разрешено" else "отказано")
        if (!granted) { say("Хорошо. Без доступа это не получится, его можно дать в настройках Джарвиса, раздел Разрешения."); return }
        runSteps(listOf(s))
    }

    /** Runs steps on the worker, one task at a time like handle(). */
    fun runSteps(steps: List<Step>, tries: Int = 0) {
        val free = synchronized(this) { if (busy) false else { busy = true; true } }
        if (!free) { if (tries < 20) main.postDelayed({ runSteps(steps, tries + 1) }, 500); return }
        emit("busy", "on" to true)
        worker.execute {
            try { actions.stopped = false; actions.runAll(steps, stepLog) }
            catch (e: Exception) { Trace.add("error", e.toString()); emit("error", "text" to (e.message ?: e.toString())) }
            finally { busy = false; emit("busy", "on" to false); Trace.flush() }
        }
    }

    private fun emit(type: String, vararg kv: Pair<String, Any?>) {
        val o = JSONObject().put("type", type)
        for ((k, v) in kv) o.put(k, v)
        listener?.invoke(o)
        overlayHook?.invoke(o)
    }

    @Volatile private var lastSaid = ""
    private val SHUT = setOf("замолчи", "хватит", "тихо", "помолчи", "не говори", "перестань говорить", "молчи", "заткнись", "умолкни")
    private val STOP = setOf("стоп", "остановись", "прекрати", "отставить", "стой", "хватит", "перестань")
    private val REPEAT = setOf("повтори", "повтори ещё раз", "повтори еще раз", "что ты сказал", "что ты сказала", "ещё раз", "еще раз", "не расслышал")

    fun say(raw: String) {
        if (raw.isBlank()) return
        // Jarvis manner: short replies end with "сэр"
        val text = if (prefs.sir && raw.length < 70 && !raw.contains("сэр", true) && raw.trimEnd().last() in ".!")
            raw.trimEnd().dropLast(1) + ", сэр" + raw.trimEnd().last() else raw
        emit("say", "text" to text)
        Trace.add("say", text)
        if (!raw.startsWith("Не понял")) lastSaid = text
        if (prefs.speak && ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "j" + System.nanoTime())
    }

    @Volatile private var tts2: TextToSpeech? = null
    /** 6.0: shows a translation and speaks the phrase with a second engine in the target language; falls back to the Russian voice. */
    fun foreign(line: String, phrase: String, lang: String) {
        emit("say", "text" to line); Trace.add("say", line); lastSaid = line
        if (!prefs.speak) return
        runCatching { tts2?.shutdown() }
        var t: TextToSpeech? = null
        t = TextToSpeech(app) { st ->
            val e = t ?: return@TextToSpeech
            val ok = st == TextToSpeech.SUCCESS && runCatching { e.setLanguage(Locale.forLanguageTag(lang)) }.getOrDefault(-2) >= TextToSpeech.LANG_AVAILABLE
            if (ok) { e.setSpeechRate(prefs.voiceRate * 0.9f); e.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "f" + System.nanoTime()) }
            else { e.shutdown(); if (ttsReady) tts?.speak(line, TextToSpeech.QUEUE_ADD, null, "j" + System.nanoTime()) }
        }
        tts2 = t
    }

    /** A reminder is due: show it and say it, even if the voice is still starting. */
    fun announce(text: String) { if (ttsReady) say(text) else { emit("say", "text" to text); queued.add(text) } }

    // «Не нашёл X, ближе всего Y — открыть?»: the step waiting for «да»
    @Volatile private var suggested: Step? = null
    @Volatile private var suggestedAt = 0L
    // «На сколько поставить таймер?»: the phrase waiting for its missing part
    @Volatile private var asked: String? = null
    @Volatile private var askedAt = 0L
    private val YES_STEP = setOf("отправь", "отправляй", "пиши", "открой черновик", "да отправь", "да напиши", "открой", "открывай", "звони", "позвони", "набери", "конечно", "да давай", "да открой", "да позвони", "верно", "правильно")

    /** A streamed model answer: each finished sentence is spoken at once, the full text is shown and remembered. */
    private fun speakAnswer(prompt: String, maxTokens: Int): String {
        val ss = SentenceStream(3)
        var spoke = false
        fun part(s: String) {
            val c = brain.sane(brain.calmPart(s))
            if (c.isBlank() || actions.stopped) return
            spoke = true
            emit("say_part", "text" to c)
            if (prefs.speak && ttsReady) tts?.speak(c, TextToSpeech.QUEUE_ADD, null, "s" + System.nanoTime())
        }
        val raw = llm().chatStream(prompt, maxTokens) { full ->
            for (x in ss.update(full)) part(x)
            !ss.done && !actions.stopped
        }
        ss.finish(raw)?.let { part(it) }
        val a = brain.calm(raw).let { if (brain.sane(it).isEmpty()) "Прошу прощения, сэр, не смог сформулировать ответ. Спросите, пожалуйста, иначе." else it }
        if (!spoke) { say(a); return a }
        emit("say", "text" to a)
        lastSaid = a
        return a
    }

    private val HANDS = Regex("^(сам|сама|руками|сделай сам|сделай сама)[,:!. ]+", RegexOption.IGNORE_CASE)
    private val YES = setOf("да", "ага", "сохрани", "сохраняй", "ок", "окей", "давай", "подтверждаю")
    private val NO = setOf("нет", "отмена", "не надо", "не сохраняй", "отмени")

    /** One phrase from the user (typed, spoken, or from the tile). hands = forced hands mode. */
    fun handle(text: String, handsMode: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty()) return
        Trace.add("heard", t)
        // "Джарвис, хватит", "замолчи, пожалуйста" count too
        val nq = runCatching { Brain.norm(brain.tidy(brain.clean(t))) }.getOrDefault(Brain.norm(t)).trim()
        if (FindPhone.active && FindPhone.isOff(nq)) { FindPhone.stop(null); emit("user", "text" to t); say("Сигнал выключен."); return }
        if (Sos.active && (FindPhone.isOff(nq) || nq in STOP)) { Sos.stop(null); emit("user", "text" to t); say("Сигнал выключен."); return }
        if (nq in STOP && busy) { emit("user", "text" to t); stop(); return }
        if (nq in SHUT || (nq in STOP && speaking())) { runCatching { tts?.stop() }; emit("user", "text" to t); return }
        if (nq in REPEAT && !busy) {
            emit("user", "text" to t)
            if (lastSaid.isBlank()) say("Повторять пока нечего.") else {
                emit("say", "text" to lastSaid)
                if (prefs.speak && ttsReady) tts?.speak(lastSaid, TextToSpeech.QUEUE_FLUSH, null, "r" + System.nanoTime())
            }
            return
        }
        // the mic button, the wake word and the text field can fire at once: only one task at a time
        val free = synchronized(this) { if (busy) false else { busy = true; true } }
        if (!free) { emit("error", "text" to "Я ещё выполняю прошлую задачу. Скажите «стоп» или нажмите «Стоп», если надо прервать."); return }
        emit("user", "text" to t)
        runCatching { history.add(t) }
        emit("busy", "on" to true)
        followAt = 0L
        main.removeCallbacks(idleR)
        worker.execute {
            try {
                val n = Brain.norm(brain.clean(t))
                val p = pending
                val sg = suggested?.takeIf { android.os.SystemClock.elapsedRealtime() - suggestedAt < 90_000 }
                suggested = null
                brain.routines = prefs.routines
                // the answer to «На сколько поставить таймер?»: «на 5 минут» completes the asked phrase (a full command of its own wins)
                val ak = asked?.takeIf { android.os.SystemClock.elapsedRealtime() - askedAt < 60_000 }
                asked = null
                val askStep = if (ak != null && n !in NO && brain.rule(t) == null && brain.match(t) == null) brain.resolveAsk(ak, t) else null
                when {
                    ak != null && n in NO -> say("Хорошо.")
                    askStep != null -> { actions.stopped = false; Trace.add("route", "ask→${askStep.a}"); actions.runAll(listOf(askStep), stepLog) }
                    sg != null && (n in YES || n in YES_STEP) -> { actions.stopped = false; Trace.add("route", "yes→${sg.a}"); actions.runAll(listOf(sg), stepLog) }
                    sg != null && n in NO -> say("Хорошо.")
                    p != null && n in YES -> { store.put(p); pending = null; say("Сохранил команду «${p.name}».") ; emit("commands") }
                    p != null && n in NO -> { pending = null; say("Не сохраняю.") }
                    handsMode || HANDS.containsMatchIn(brain.clean(t)) -> {
                        val goal = brain.clean(t).replace(HANDS, "").ifBlank { t }
                        notifyRunning(goal)
                        actions.stopped = false
                        Trace.add("route", "hands")
                        say(hands.run(goal, stepLog))
                    }
                    !brain.isCreate(t) && brain.deleteTarget(t) == null && brain.isChat(t) -> {
                        pending = null
                        actions.stopped = false
                        val q = brain.clean(t)
                        brain.chatBudget = ((prefs.nCtx - 200) * 2).coerceIn(900, 14000)
                        val t0 = android.os.SystemClock.elapsedRealtime()
                        val a = try { speakAnswer(brain.promptChat(q), 160) } catch (e: IllegalStateException) {
                            // a long talk filled n_ctx: start the memory over instead of failing
                            if (e.message?.contains("контекст") == true && brain.historySize() > 0) { brain.forget(); speakAnswer(brain.promptChat(q), 160) } else throw e
                        }
                        brain.remember(q, a)
                        Trace.add("route", "chat ${android.os.SystemClock.elapsedRealtime() - t0} ms, ${a.length} симв.")
                        if (!actions.stopped) askFollow()
                    }
                    else -> {
                        pending = null
                        val plan = brain.think(t) { prompt, grammar ->
                            val t0 = android.os.SystemClock.elapsedRealtime()
                            llm().gen(prompt, grammar, 220).also { Trace.add("model", "${android.os.SystemClock.elapsedRealtime() - t0} ms: " + it.take(160)) }
                        }
                        Trace.add("route", plan.src.joinToString(" ").ifEmpty { if (plan.newCommand != null) "create" else if (plan.matched != null) "cmd:${plan.matched}" else "—" })
                        val nc = plan.newCommand
                        if (nc != null) {
                            if (nc.steps.isEmpty()) say("Не понял, из каких действий собрать команду. Скажи, например: создай команду кино: громкость 70 и открой ютуб.")
                            else { pending = nc; emit("new_command", "cmd" to nc.toJson()); say("Сохранить команду «${nc.name}»? Скажи «да» или нажми «Сохранить».") }
                        } else {
                            if (plan.matched != null) emit("step", "text" to "⚡ своя команда «${plan.matched}»")
                            actions.stopped = false
                            if (plan.steps.size > 1) notifyRunning(t)
                            actions.runAll(plan.steps, stepLog)
                            say(plan.say)
                            if (plan.steps.isEmpty() && plan.say.isBlank()) say(brain.fallback(t))
                        }
                    }
                }
            } catch (e: Exception) {
                Trace.add("error", e.toString())
                emit("error", "text" to (e.message ?: e.toString()))
            } finally {
                Trace.flush()
                busy = false
                cancelNotice()
                emit("busy", "on" to false)
                idleLater()
            }
        }
    }

    // ---------- search and ReconAI, built in ----------

    private fun step(t: String) = emit("step", "text" to t)

    /** Searches DuckDuckGo, reads the top page and lets the model answer in a sentence or three. */
    private fun webAnswer(q: String): String {
        step("🔎 ищу: $q")
        val res = Recon.webSearch(q, 5)
        val arr = res as? org.json.JSONArray
        if (arr == null || arr.length() == 0) {
            say("Поиск сейчас не отвечает, сэр. Открываю его в браузере.")
            actions.run(Step("browser_search", q)); return "поиск недоступен, открыл браузер"
        }
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            step("${i + 1}. ${r.optString("title")} — ${r.optString("url")}")
            sb.append("[${i + 1}] ").append(r.optString("title")).append(": ").append(r.optString("snippet").take(300)).append('\n')
        }
        runCatching {
            val page = Recon.fetchUrl(arr.getJSONObject(0).optString("url")) as JSONObject
            sb.append("\nТекст первой страницы: ").append(page.optString("text").take(1200))
        }
        if (actions.stopped) return "остановлено"
        runCatching { speakAnswer(brain.promptAnswer(q, sb.toString()), 160) }
            .onSuccess { if (!actions.stopped) askFollow() }
            .onFailure { say("Нашёл несколько результатов, сэр, они на экране.") }
        return "ответил по ${arr.length()} результатам"
    }

    private fun j(x: Any?): JSONObject = x as? JSONObject ?: JSONObject()

    /** ReconAI inside Jarvis: picks the tools by the target, shows details on screen and says the short version. */
    private fun recon(v: String): String {
        val mode = v.substringBefore(' ').takeIf { it in setOf("auto", "whois", "dns", "subdomains", "shodan", "wayback", "headers", "urlscan") } ?: "auto"
        val target = if (mode == "auto" && !v.startsWith("auto ")) v.trim() else v.substringAfter(' ').trim()
        if (target.isEmpty()) { say("Что проверить, сэр? Назовите домен, IP, почту или номер."); return "нет цели" }
        val isEmail = '@' in target
        val isIp = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(target)
        val isPhone = !isEmail && !isIp && Regex("^[+\\d\\s()-]{9,}$").matches(target)
        val host = target.lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/').removePrefix("www.")
        val tools = when {
            mode != "auto" -> listOf(when (mode) { "whois" -> "whois_lookup"; "dns" -> "dns_lookup"; "headers" -> "http_headers"; else -> mode })
            isEmail -> listOf("breach_check")
            isPhone -> listOf("phone_info")
            isIp -> listOf("ip_info", "shodan")
            else -> listOf("whois_lookup", "dns_lookup", "ip_info", "shodan", "subdomains")
        }
        step("🛰 разведка: $target")
        val out = mutableMapOf<String, Any>()
        for (t in tools) {
            if (actions.stopped) return "остановлено"
            val arg = when (t) { "breach_check", "phone_info" -> target; "http_headers", "wayback" -> target; else -> host }
            val r = Recon.run(t, JSONObject().put(Recon.paramOf(t) ?: "q", arg))
            out[t] = r
            step("• $t → " + Recon.toText(r, 700))
        }
        say(reconSummary(target, out))
        return "разведка: ${tools.joinToString()}"
    }

    // ---------- 6.7: «полный разбор» and «проверь меня» ----------

    @Volatile private var lastReport: JSONObject? = null
    private fun reconDir() = File(app.filesDir, "recon").apply { mkdirs() }
    private fun reconNow() = java.text.SimpleDateFormat("d MMMM yyyy, HH:mm", java.util.Locale("ru")).format(java.util.Date())

    private fun online(): Boolean = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val n = cm.activeNetwork ?: return@runCatching false
        cm.getNetworkCapabilities(n)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /** Offline or every source silent: the last report for this target, if there is one. */
    private fun reconCached(cache: File, label: String, why: String): String {
        val old = runCatching { JSONObject(cache.readText()) }.getOrNull()
        if (old != null) {
            old.put("offline", true); lastReport = old
            emit("recon", "ev" to "done", "report" to old)
            say("$why Показываю прошлый отчёт по $label от ${old.optString("when")}, сэр.")
            return "прошлый отчёт"
        }
        emit("recon", "ev" to "fail", "text" to why)
        say("$why Прошлого отчёта по $label нет, сэр.")
        return "нет данных"
    }

    private fun reconRun(srcs: List<FullRecon.Src>, label: String): List<FullRecon.Res>? {
        emit("recon", "ev" to "start", "target" to label, "total" to srcs.size)
        val rs = FullRecon.runAll(srcs, { actions.stopped }) { done, total, r ->
            emit("recon", "ev" to "progress", "done" to done, "total" to total, "title" to r.title, "status" to r.status)
        }
        if (actions.stopped) { emit("recon", "ev" to "fail", "text" to "Остановлено."); return null }
        return rs
    }

    private fun reconDone(rep: JSONObject, cache: File, said: String) {
        lastReport = rep
        runCatching { cache.writeText(rep.toString()) }
        emit("recon", "ev" to "done", "report" to rep)
        say(said)
    }

    /** Domain, IP or URL: every public passive source, 4 at a time, 8 s each; the summary is a template over the data, the model is not asked. */
    private fun fullRecon(v: String): String {
        val t = FullRecon.target(v.trim()) ?: run { say(FullRecon.NOT_INFRA); return "не цель" }
        val cache = File(reconDir(), FullRecon.fileName(t.raw) + ".json")
        emit("tab", "t" to "recon")
        if (!online()) return reconCached(cache, t.raw, "Интернета нет.")
        step("🛰 полный разбор: ${t.raw}, только открытые источники")
        val ips = if (t.kind == "ip") emptyList() else runCatching { FullRecon.Ctx().doh(t.host, "A") }.getOrDefault(emptyList())
        val rs = reconRun(FullRecon.sources(t, ips), t.raw) ?: return "остановлено"
        if (rs.none { it.status == "ок" || it.status == "частично" }) return reconCached(cache, t.raw, "Источники не ответили.")
        val said = FullRecon.speech(t.raw, rs, prefs.sir)
        reconDone(FullRecon.report("Разбор ${t.raw}", t.raw, rs, said, reconNow()), cache, said)
        Trace.add("recon", "${t.raw}: " + rs.joinToString(" ") { it.id + "=" + it.status })
        return "полный разбор: ${rs.size} источников"
    }

    /** «проверь меня»: only the email and nick the user saved in Settings as their own; a spoken email or nick is never taken. */
    private fun meCheck(): String {
        val e = prefs.myEmail; val n = prefs.myNick
        FullRecon.meRefusal(e, n)?.let { emit("recon", "ev" to "fail", "text" to it); say(it); return "нет своих данных" }
        val cache = File(reconDir(), "me.json")
        emit("tab", "t" to "recon")
        if (!online()) return reconCached(cache, "вам", "Интернета нет.")
        step("🛰 проверяю себя: " + listOfNotNull(e.takeIf { it.isNotBlank() }?.let { "почта" }, n.takeIf { it.isNotBlank() }?.let { "ник" }).joinToString(" и "))
        val rs = reconRun(FullRecon.meSources(e, n), "проверка себя") ?: return "остановлено"
        if (rs.none { it.status == "ок" }) return reconCached(cache, "вам", "Источники не ответили.")
        val said = FullRecon.meSpeech(rs, prefs.sir)
        reconDone(FullRecon.report("Проверка себя", "me", rs, said, reconNow()), cache, said)
        return "проверка себя: ${rs.size} источников"
    }

    /** The last report for the Recon screen (also after a restart). */
    fun reconLast(): JSONObject? = lastReport ?: runCatching {
        reconDir().listFiles()?.filter { it.name.endsWith(".json") }?.maxByOrNull { it.lastModified() }?.let { JSONObject(it.readText()) }
    }.getOrNull()

    fun reportName(): String {
        val r = reconLast() ?: return "recon.md"
        return "recon-" + FullRecon.fileName(r.optString("target")) + "-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".md"
    }

    fun reportMarkdown(): String? = reconLast()?.let { FullRecon.markdown(it) }

    /** A short spoken summary built from the results, so it never invents anything. */
    private fun reconSummary(target: String, o: Map<String, Any>): String {
        val parts = mutableListOf<String>()
        o["breach_check"]?.let { val b = j(it)
            return when {
                b.has("error") -> "Не удалось проверить почту: ${b.optString("error")}."
                b.optBoolean("found") -> "Почта $target встречается в ${b.optInt("count")} известных утечках. Список на экране, сэр. Советую сменить пароли и включить двухфакторную защиту."
                else -> "В известных утечках почта $target не найдена, сэр."
            } }
        o["phone_info"]?.let { val p = j(it)
            if (p.has("error")) return "Это не похоже на номер телефона, сэр."
            return "Номер ${p.optString("international")}: ${p.optString("type")}, ${p.optString("country")}, регион ${p.optString("region")}, исходный оператор ${p.optString("carrier")}. Ссылки для поиска на экране." }
        o["whois_lookup"]?.let { val w = j(it)
            if (w.has("error")) parts.add("WHOIS недоступен")
            else listOfNotNull(w.optString("registrar").takeIf { s -> s.isNotBlank() && s != "null" }?.let { s -> "регистратор $s" },
                w.optString("creation_date").takeIf { s -> s.isNotBlank() && s != "null" }?.let { s -> "создан ${s.take(10)}" },
                w.optString("expiration_date").takeIf { s -> s.isNotBlank() && s != "null" }?.let { s -> "оплачен до ${s.take(10)}" }).let { l -> if (l.isNotEmpty()) parts.add(l.joinToString(", ")) } }
        o["dns_lookup"]?.let { val d = j(it); d.optJSONArray("A")?.let { a -> if (a.length() > 0) parts.add("адрес ${a.getString(0)}") }
            if (d.has("MX")) parts.add("есть почтовый сервер") }
        o["ip_info"]?.let { val i = j(it); if (i.optBoolean("success", true)) {
            val org = i.optJSONObject("connection")?.optString("org").orEmpty()
            parts.add(listOf(org, i.optString("country"), i.optString("city")).filter { s -> s.isNotBlank() }.joinToString(", ").let { s -> if (o.containsKey("dns_lookup")) "хостинг $s" else "IP ${i.optString("ip")}: $s" }) } }
        o["shodan"]?.let { val s = j(it)
            s.optJSONArray("ports")?.let { p -> if (p.length() > 0) parts.add("открытые порты ${(0 until minOf(p.length(), 8)).joinToString(", ") { k -> p.get(k).toString() }}") }
            s.optJSONArray("vulns")?.let { v -> if (v.length() > 0) parts.add("известных уязвимостей ${v.length()}") } }
        o["subdomains"]?.let { (it as? org.json.JSONArray)?.let { a -> parts.add("поддоменов в сертификатах ${a.length()}") } }
        o["http_headers"]?.let { val h = j(it); parts.add("ответ ${h.optInt("status")}, сервер ${h.optJSONObject("headers")?.optString("server")?.ifBlank { "не указан" } ?: "не указан"}") }
        o["wayback"]?.let { (it as? org.json.JSONArray)?.let { a -> parts.add("снимков в архиве ${a.length()}" + if (a.length() > 0) ", первый ${a.getJSONObject(0).optString("time").take(4)} года" else "") } }
        o["urlscan"]?.let { val u = j(it); parts.add("публичных сканов ${u.optInt("total")}") }
        return if (parts.isEmpty()) "По $target ничего не нашлось, сэр. Подробности на экране."
        else "$target: " + parts.joinToString("; ") + ". Подробности на экране, сэр."
    }

    // ---------- 6.8: «Номер», «Дорки», «Фото» (no model: the text comes from the data) ----------

    @Volatile private var lastPhone = ""

    private fun osint(v: String): String {
        val kind = v.substringBefore('|'); val rest = v.substringAfter('|', "")
        when (kind) {
            "phone" -> {
                val flags = rest.substringBefore('|')
                val num = rest.substringAfter('|', "").trim().ifEmpty { lastPhone }
                val scam = "scam" in flags
                if (num.isEmpty()) { actions.onAsk?.invoke(if (scam) "это мошенники" else "проверь номер", PhoneCheck.ASK_NUMBER) ?: say(PhoneCheck.ASK_NUMBER); return "спросил номер" }
                val r = PhoneCheck.check(num, "bank" in flags, "code" in flags)
                if (r.ok && !r.codeOnly) lastPhone = num
                emit("tab", "t" to "recon")
                emit("osint", "ev" to "phone", "data" to PhoneCheck.json(r))
                say(PhoneCheck.speech(r, scam))
                Trace.add("osint", "номер ${r.e164} ${r.typeCode} признаков ${r.signs.size}")
                return "номер ${r.e164.ifEmpty { "?" }}"
            }
            "mail" -> {
                val t = runCatching {
                    (app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
                }.getOrNull().orEmpty()
                emit("tab", "t" to "recon")
                if (!MailHdr.looksLikeHeaders(t)) { emit("osint", "ev" to "mail", "data" to JSONObject().put("ok", false).put("error", MailHdr.NEED)); say(MailHdr.NEED); return "нет заголовков в буфере" }
                val r = MailHdr.analyze(t)
                emit("osint", "ev" to "mail", "data" to MailHdr.json(r))
                say(MailHdr.speech(r))
                Trace.add("osint", "заголовки: spf=${r.spf} dkim=${r.dkim} dmarc=${r.dmarc} признаков ${r.flags.size}")
                return "разбор заголовков"
            }
            "link" -> {
                val t = rest.ifBlank { runCatching {
                    (app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
                }.getOrNull().orEmpty() }
                emit("tab", "t" to "recon")
                val r = LinkCheck.analyze(t)
                emit("osint", "ev" to "link", "data" to LinkCheck.json(r))
                say(LinkCheck.speech(r))
                Trace.add("osint", "ссылка ${r.host} признаков ${r.flags.size}")
                return if (r.ok) "ссылка ${r.host}" else "нет ссылки"
            }
            "all" -> return allCheck(rest)
            "allgo" -> return allGo()
            "dorks" -> {
                if (rest.isEmpty()) { actions.onAsk?.invoke("дорки для", Dorks.ASK) ?: say(Dorks.ASK); return "спросил домен" }
                val first = !prefs.dorkWarned
                if (first) prefs.set("dorkWarned", "true")
                emit("tab", "t" to "recon")
                emit("osint", "ev" to "dorks", "data" to Dorks.json(rest))
                say(Dorks.speech(rest, first))
                return "дорки для $rest"
            }
            "photo" -> {
                val mode = if (rest == "clean") "clean" else "analyze"
                val ok = runCatching {
                    app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_PHOTO, mode)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)); true
                }.getOrDefault(false)
                say(if (ok) PhotoMeta.PICK_SAY else "Не удалось открыть выбор фото. Откройте Recon, вкладку «Фото».")
                return "выбор фото: $mode"
            }
        }
        return "неизвестно"
    }

    // ---------- 7.3: «разбери это» — one input, every tool that fits ----------

    @Volatile private var allText: String? = null

    private fun clip(): String = runCatching {
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
    }.getOrNull().orEmpty()

    /** From the Recon field («Разобрать всё»); an empty text means the clipboard. */
    fun analyzeAll(text: String) { allInput = text.take(60_000); runSteps(listOf(Step("osint", if (text.isBlank()) "all|" else "all|@поле"))) }
    @Volatile private var allInput = ""

    private fun today() = java.time.LocalDate.now().toString()

    /** Offline tools run at once; the open-source part waits for the spoken «да», like 6.7. */
    private fun allCheck(rest: String): String {
        val text = if (rest == "@поле") allInput.also { allInput = "" } else rest.ifBlank { clip() }
        emit("tab", "t" to "recon")
        if (text.isBlank()) { emit("allck", "ev" to "fail", "text" to AllCheck.NEED); say(AllCheck.NEED); return "нечего разбирать" }
        val ents = AllCheck.extract(text)
        if (ents.isEmpty()) { emit("allck", "ev" to "fail", "text" to AllCheck.NOTHING); say(AllCheck.NOTHING); return "сущностей нет" }
        val bank = AllCheck.bankContext(text)
        val off = ents.flatMap { AllCheck.offline(it, bank) }
        val net = netTargets(ents)
        Trace.add("osint", "единый разбор: " + ents.joinToString(" ") { it.kind } + ", сеть ${net.size}")
        if (net.isNotEmpty() && online()) {
            allText = text
            val secs = off + net.map { AllCheck.pendingSection(it.first, it.second, AllCheck.NET_WAIT) }
            val rep = AllCheck.report(ents, secs, AllCheck.speech(ents, secs, prefs.sir), reconNow())
            lastReport = rep
            emit("allck", "ev" to "ask", "report" to rep, "q" to FullRecon.ASK)
            actions.onSuggest?.invoke(Step("osint", "allgo|"), FullRecon.ASK) ?: say(FullRecon.ASK)
            return "единый разбор: офлайн готов, спросил про сеть"
        }
        val secs = off + net.map { AllCheck.pendingSection(it.first, it.second, AllCheck.NET_OFF) }
        allFinish(ents, secs)
        return "единый разбор: ${ents.size} объектов"
    }

    /** (label, mxOnly) for each target that needs the 6.7 sources: one run per host. */
    private fun netTargets(ents: List<AllCheck.Ent>): List<Pair<String, Boolean>> {
        val out = LinkedHashMap<String, Boolean>()
        for (e in ents) {
            if (!AllCheck.needsNet(e)) continue
            val t = FullRecon.target(e.value) ?: continue
            val key = if (t.kind == "ip") t.host else t.host.removePrefix("www.")
            val mx = e.kind == "maildomain"
            out[key] = (out[key] ?: true) && mx
        }
        return out.map { it.key to it.value }
    }

    private fun allGo(): String {
        val text = allText ?: run { say("Нечего продолжать, сэр. Скажите «разбери это»."); return "нет ожидания" }
        allText = null
        val ents = AllCheck.extract(text)
        val off = ents.flatMap { AllCheck.offline(it, AllCheck.bankContext(text)) }
        val net = netTargets(ents)
        if (!online()) { allFinish(ents, off + net.map { AllCheck.pendingSection(it.first, it.second, AllCheck.NET_OFF) }); return "нет сети" }
        step("🛰 единый разбор: открытые источники, целей ${net.size}")
        val t0 = net.map { (label, mx) ->
            val t = FullRecon.target(label)!!
            val ips = if (t.kind == "ip") emptyList() else runCatching { FullRecon.Ctx().doh(t.host, "A") }.getOrDefault(emptyList())
            Triple(label, mx, FullRecon.sources(t, ips).let { s -> if (mx) s.filter { it.id == "dns" } else s })
        }
        val total = t0.sumOf { it.third.size }
        var base = 0
        emit("allck", "ev" to "start", "total" to total)
        val netSecs = ArrayList<AllCheck.Sec>()
        for ((label, mx, srcs) in t0) {
            if (actions.stopped) break
            val rs = FullRecon.runAll(srcs, { actions.stopped }) { done, _, r ->
                emit("allck", "ev" to "progress", "done" to base + done, "total" to total, "title" to "$label · ${r.title}", "status" to r.status)
            }
            base += srcs.size
            netSecs.add(AllCheck.netSection(label, rs, mx, today(), if (mx) "" else "full"))
            Trace.add("recon", "$label: " + rs.joinToString(" ") { it.id + "=" + it.status })
        }
        if (actions.stopped) { emit("allck", "ev" to "fail", "text" to "Остановлено."); return "остановлено" }
        allFinish(ents, off + netSecs)
        return "единый разбор: ${ents.size} объектов, сеть ${net.size}"
    }

    private fun allFinish(ents: List<AllCheck.Ent>, secs: List<AllCheck.Sec>) {
        val said = AllCheck.speech(ents, secs, prefs.sir)
        val rep = AllCheck.report(ents, secs, said, reconNow())
        lastReport = rep
        runCatching { File(reconDir(), "all.json").writeText(rep.toString()) }
        emit("allck", "ev" to "done", "report" to rep)
        say(said)
    }

    /** 6.8: a photo came from the picker. Reads EXIF offline; «убери геометку» also saves a clean copy. */
    fun photoPicked(uri: android.net.Uri, mode: String) {
        val r = runCatching { PhotoTool.analyze(app, uri) }.getOrElse { JSONObject().put("error", "Не удалось прочитать фото.") }
        emit("tab", "t" to "recon")
        emit("osint", "ev" to "photo", "data" to r)
        if (r.has("error")) { say(r.optString("error")); return }
        if (mode == "clean") { photoClean(); return }
        say(PhotoMeta.speech(r.optInt("w"), r.optInt("h"), r.optString("date"), r.optString("camera"), !r.isNull("gps")))
    }

    /** Saves a copy without metadata to Pictures/Jarvis (Android 10+). The original stays as it was. Returns the line for the log. */
    fun photoClean(): String {
        val u = PhotoTool.current ?: run { say("Сначала выберите фото, сэр."); return "нет фото" }
        if (Build.VERSION.SDK_INT < 29) { emit("osint", "ev" to "cleanSaf"); say("Нажмите «Очистить метаданные» на экране и выберите, куда сохранить копию."); return "нужен выбор места" }
        val data = runCatching { PhotoTool.cleanBytes(app, u) }.getOrNull()
            ?: run { emit("osint", "ev" to "cleaned", "ok" to false); say("Не получилось прочитать фото, сэр."); return "ошибка очистки" }
        val saved = runCatching { PhotoTool.saveClean(app, data) }.getOrNull()
        if (saved == null) { emit("osint", "ev" to "cleaned", "ok" to false); say("Не получилось сохранить чистую копию, сэр."); return "ошибка очистки" }
        val clean = PhotoTool.verify(app, saved)
        emit("osint", "ev" to "cleaned", "ok" to clean, "where" to "Pictures/Jarvis", "kb" to data.size / 1024)
        say(if (clean) "Сохранил копию без метаданных и геометки в Pictures/Jarvis. Оригинал не тронут. Отправляйте копию."
            else "Копию сохранил, но проверка нашла остатки метаданных. Лучше не отправляйте её, сэр.")
        Trace.add("osint", "чистая копия ${data.size / 1024} КБ, проверка ${if (clean) "ок" else "нет"}")
        return "чистая копия"
    }

    /** The new command shown on screen was confirmed (maybe edited) by the button. */
    fun confirm(json: String?) {
        val c = if (json.isNullOrBlank()) pending else runCatching { UserCommand.of(JSONObject(json)) }.getOrNull()
        pending = null
        if (c == null || c.name.isBlank()) return
        store.put(c); say("Сохранил команду «${c.name}»."); emit("commands")
    }

    fun discard() { pending = null }

    /** 6.3: a held hand gesture. Only what a voice word would do here; nothing destructive, «да» only where «да» is awaited and safe. */
    fun gesture(g: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val sg = suggested?.takeIf { now - suggestedAt < 90_000 }
        val ak = asked?.takeIf { now - askedAt < 60_000 }
        val p = pending
        val st = GestureRules.State(speaking = speaking(), waitYes = sg != null || p != null,
            yesSafe = p != null || GestureRules.yesSafe(sg?.a), busy = busy, finding = FindPhone.active, asking = ak != null)
        val act = GestureRules.map(g, st) ?: return
        Trace.add("gesture", "$g → $act")
        emit("step", "text" to "✋ " + GestureRules.gestureName(g) + " → " + GestureRules.actionName(act))
        when (act) {
            "shut" -> runCatching { tts?.stop() }
            "pause" -> if (!busy) runSteps(listOf(Step("media", "pause")))
            "next" -> if (!busy) runSteps(listOf(Step("media", "next")))
            "stop" -> stop()
            "find_off" -> { FindPhone.stop(null); say("Сигнал выключен.") }
            "yes" -> handle("да")
            "no" -> handle("нет")
            "yes_voice" -> say("Это подтвердите голосом: скажите «да».")
        }
    }

    fun runCommand(name: String) = handle(name)

    fun stop() {
        actions.stopped = true; hands.stopped = true
        LlamaBridge.stop()
        tts?.stop()
    }

    // a notification with a Stop button: in hands mode Jarvis works inside other apps
    private fun notifyRunning(what: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val stop = PendingIntent.getBroadcast(app, 1, Intent(app, StopReceiver::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = (if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(app, CH) else @Suppress("DEPRECATION") android.app.Notification.Builder(app))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Джарвис работает").setContentText(what.take(80))
            .setOngoing(true).addAction(android.app.Notification.Action.Builder(null, "Стоп", stop).build())
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, b.build())
    }

    private fun cancelNotice() = (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTE_ID)
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Jarvis.ACTION_STOP -> Jarvis.stop()
            WakeService.ACTION_OFF -> { Jarvis.init(context); Jarvis.prefs.set("wake", "false"); WakeService.stop(context) }
        }
    }
}
