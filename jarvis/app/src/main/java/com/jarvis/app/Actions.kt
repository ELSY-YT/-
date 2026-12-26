package com.jarvis.app

import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Runs primitive steps on the phone. Every step returns a short Russian result line. */
class Actions(private val ctx: Context, private val store: CommandStore, private val say: (String) -> Unit) {

    private val notesFile = File(ctx.filesDir, "notes.json")
    @Volatile var stopped = false
    /** Set by Jarvis: (kind, value) -> result line. kind = "web" or "recon". */
    var research: ((String, String) -> String)? = null
    /** Set by Jarvis: shows the list of instant commands on the screen. */
    var onHelp: (() -> Unit)? = null
    /** Set by Jarvis: a close-but-not-sure match. Jarvis asks the question and runs the step on «да». */
    var onSuggest: ((Step, String) -> Unit)? = null
    /** 6.7: a full run waits for «да»: the Recon screen shows the question. */
    var onReconAsk: ((String) -> Unit)? = null
    /** 6.8: «Номер», «Дорки», «Фото»: Jarvis shows the card and says the short version. */
    var onOsint: ((String) -> String)? = null
    /** Set by Jarvis (6.3): turn the gesture camera on (true) or off (false); returns the sentence to say. */
    var onGestures: ((Boolean) -> String)? = null
    /** Set by Jarvis: a half-said command. Jarvis asks the question and the next phrase completes the prefix. */
    var onAsk: ((String, String) -> Unit)? = null
    /** Set by Jarvis: (shown line, foreign phrase, language code). Shows the line, speaks the phrase in that language. */
    var onForeign: ((String, String, String) -> Unit)? = null
    /** Set by Jarvis: «запомни, что…» facts. */
    var mem: MemStore? = null
    /** Set by Jarvis: the shopping list. */
    var shop: ShopList? = null
    /** Set by Jarvis: Settings → «Ночью убавлять яркость». */
    var nightDim: () -> Boolean = { false }
    /** A step waiting for a runtime permission: Jarvis runs it again once the user allows it (MainActivity asks). */
    @Volatile var permStep: Step? = null
    @Volatile private var lastAccessHint = 0L
    @Volatile private var exactHinted = false

    private fun start(i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: Exception) { false }

    /** A problem the user must hear about (not only see in the log): a missing permission, no app, no flash. */
    private fun warn(msg: String): String { say(msg); return msg }

    /** Screen buttons need the accessibility service; say so once and open the right settings page. */
    private fun needAccess(): String {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAccessHint < 15000) return "нет доступа «Руки»"
        lastAccessHint = now
        start(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        return warn("Для кнопок телефона включите Джарвиса в Спец. возможностях. Открыл эти настройки.")
    }

    /** Runs steps in order; "run" expands user commands (up to 3 levels deep, so commands can't loop forever). */
    fun runAll(steps: List<Step>, log: (String) -> Unit, depth: Int = 0) {
        for ((i, s) in steps.withIndex()) {
            if (stopped) { log("⏹ остановлено"); return }
            if (s.a == "run") {
                val c = store.get(s.v)
                if (c == null) { log("❓ нет команды «${s.v}»"); continue }
                if (depth >= 3) { log("⚠️ слишком глубокая вложенность команд"); continue }
                log("▶️ ${c.name}")
                runAll(c.steps, log, depth + 1)
                continue
            }
            val r = runCatching { run(s) }.getOrElse { "ошибка: ${it.message}" }
            log("• ${s.a} ${s.v}".trim() + " → " + r)
            // opening an app takes a moment; the next step (tap, type) needs its screen
            if (s.a in setOf("open_app", "open_url", "settings", "browser_search") && i < steps.size - 1) SystemClock.sleep(1500)
        }
    }

    fun run(s: Step): String = when (s.a) {
        "open_app" -> openApp(s.v)
        "flashlight" -> torch(s.v == "on")
        "volume" -> volume(s.v)
        "alarm" -> alarm(s.v)
        "timer" -> timer(s.v)
        "dnd" -> dnd(s.v == "on")
        "clock" -> clock(s.v)
        "media" -> media(s.v)
        "web_search" -> research?.invoke("web", s.v) ?: search(s.v)
        "browser_search" -> search(s.v)
        "recon" -> research?.invoke("recon", s.v) ?: "разведка недоступна"
        "open_url" -> openUrl(s.v)
        "dial" -> dial(s.v)
        "sms" -> sms(s.v)
        "settings" -> settings(s.v)
        "brightness" -> brightness(s.v)
        "battery" -> battery().also(say)
        "time" -> (if (s.v == "date") date() else time()).also(say)
        "note" -> note(s.v)
        "read_notes" -> readNotes().also(say)
        "read_notifs" -> NotifService.read(ctx, s.v).also(say)
        "reply" -> reply(s.v)
        "reply_send" -> NotifService.reply(ctx, s.v).also(say)
        "cal" -> calendar(s.v)
        "cal_add" -> calAdd(s.v)
        "alarm_q" -> alarmQ().also(say)
        "alarm_off" -> alarmOff(s.v)
        "alarm_off_do" -> alarmOffDo(s.v)
        "calls" -> calls(s.v)
        "rotate" -> rotate(s.v)
        "clip_set" -> clipSet(s.v)
        "clip" -> clip(s.v).also(say)
        "clear_notifs" -> NotifService.clear().also(say)
        "screen" -> JarvisAccess.instance?.let { if (it.global(s.v)) "ок" else "не получилось" } ?: needAccess()
        "tap" -> JarvisAccess.instance?.let { if (it.tapText(s.v)) "нажал «${s.v}»" else "не нашёл «${s.v}» на экране" } ?: needAccess()
        "type" -> JarvisAccess.instance?.let { if (it.type(s.v)) "ввёл" else "нет поля для ввода" } ?: needAccess()
        "scroll" -> JarvisAccess.instance?.let { if (it.scroll(s.v)) "ок" else "не листается" } ?: needAccess()
        "wait" -> { SystemClock.sleep((s.v.toIntOrNull() ?: 1).coerceIn(0, 30) * 1000L); "ок" }
        "say" -> { say(s.v); "ок" }
        "help" -> { onHelp?.invoke(); say(Brain.HELP_SAY); "список на экране" }
        "remind" -> remind(s.v)
        "reminders" -> (if (s.v == "cancel") Reminders.cancelAll(ctx) else Reminders.list(ctx)).also(say)
        "stopwatch" -> stopwatch(s.v).also(say)
        "days_to" -> Brain.daysSay(java.time.LocalDate.now(), s.v).also(say)
        "ask" -> { val pre = s.v.substringBefore('|'); val q = s.v.substringAfter('|', "Уточните, пожалуйста.")
            onAsk?.invoke(pre, q) ?: say(q); "спросил: $q" }
        "msg" -> msg(s.v)
        "msg_send" -> msgSend(s.v)
        "music" -> music(s.v)
        "route" -> route(s.v)
        "map" -> showMap(s.v)
        "phone" -> phoneState(s.v).also(say)
        "mem_put" -> (mem?.put(s.v)?.takeIf { it.isNotEmpty() }?.let { "Запомнил: $it." } ?: "Не понял, что запомнить.").also(say)
        "mem_forget" -> (mem?.forget(s.v) ?: 0).let { n -> if (n == 0) "Про это я ничего не помню." else if (s.v.startsWith("вс")) "Забыл всё, что помнил." else "Забыл." }.also(say)
        "shop" -> shopDo(s.v).also(say)
        "fx" -> fx(s.v).also(say)
        "weather" -> weather(s.v).also(say)
        "translate" -> translate(s.v)
        "news" -> news(s.v)
        "mynet" -> mynet()
        "archive" -> archive(s.v)
        "subs" -> subs(s.v)
        "sos" -> sos(s.v)
        "drive" -> drive(s.v)
        // 6.7: the full run asks once («Проверяю только открытые источники. Продолжить?») and starts only after a spoken «да»
        "recon_full" -> if (s.v.startsWith("go:")) research?.invoke("full", s.v.removePrefix("go:")) ?: "разведка недоступна" else {
            val t = s.v.removePrefix("ask:")
            onReconAsk?.invoke(t)
            onSuggest?.invoke(Step("recon_full", "go:$t"), FullRecon.ASK) ?: say(FullRecon.ASK); "спросил: полный разбор $t"
        }
        "recon_me" -> research?.invoke("me", "") ?: "разведка недоступна"
        "osint" -> onOsint?.invoke(s.v) ?: "недоступно"
        "battery_opt" -> run {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Открыл настройку, подтвердите там."
            }.getOrDefault("Не удалось открыть настройку батареи.")
        }.also(say)
        "findphone" -> run { FindPhone.start(ctx); "Сигнал включён. Скажите «стоп», когда найдёте." }.also(say)
        "routine" -> routine(s.v).also(say)
        "gestures" -> gestures(s.v)
        else -> "неизвестное действие"
    }

    // ---------- apps ----------

    private val ALIASES = mapOf(
        "ютуб" to "youtube", "ютюб" to "youtube", "телеграм" to "telegram", "телега" to "telegram", "тг" to "telegram",
        "вк" to "vk", "вконтакте" to "vk", "ватсап" to "whatsapp", "вотсап" to "whatsapp", "тикток" to "tiktok",
        "хром" to "chrome", "инстаграм" to "instagram", "инста" to "instagram", "спотифай" to "spotify",
        "дискорд" to "discord", "майнкрафт" to "minecraft", "бравл старс" to "brawl stars", "бравл" to "brawl stars",
        "стим" to "steam", "твич" to "twitch", "гугл" to "google", "плей маркет" to "play store", "плэй маркет" to "play store",
        "камера" to "camera", "карта" to "maps", "яндекс" to "yandex", "браузер" to "browser", "плеер" to "player", "галерея" to "gallery", "фото" to "photos", "калькулятор" to "calculator", "часы" to "clock",
        "календарь" to "calendar", "почта" to "gmail", "карты" to "maps", "музыка" to "music", "заметки" to "notes",
        "настройки" to "settings", "контакты" to "contacts", "сообщения" to "messages", "телефон" to "phone",
    )

    private fun latin(s: String) = Fuzzy.latin(s)

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it to it.loadLabel(pm).toString() }
        if (name.isBlank()) return "не понял, какое приложение"
        // "открой камеру": Russian endings change, so also try the name form ("камера")
        val n0 = name.lowercase().replace('ё', 'е').trim()
        val tries = listOf(n0, Brain.deacc(n0)).distinct().map { n -> openAppPick(apps, n) }
        val best = tries.filterNotNull().maxByOrNull { it.second }?.first
            ?: return openFuzzy(name, apps)
        val i = pm.getLaunchIntentForPackage(best.first.activityInfo.packageName) ?: return warn("Приложение «${best.second}» не запускается.")
        return if (start(i)) "открыл ${best.second}" else warn("Не удалось открыть «${best.second}».")
    }

    /** «открой телеграмм» → Telegram at once; «открой ватсапп» → «Ближе всего WhatsApp — открыть?». */
    private fun openFuzzy(name: String, apps: List<Pair<android.content.pm.ResolveInfo, String>>): String {
        val n0 = name.lowercase().replace('ё', 'е').trim()
        val labels = apps.map { it.second }
        val hit = listOf(n0, Brain.deacc(n0), ALIASES[n0] ?: n0).distinct()
            .mapNotNull { Fuzzy.best(it, labels) }.maxByOrNull { it.second }
            ?: return warn("Не нашёл приложение «$name».")
        val app = apps.first { it.second == hit.first }
        if (hit.second >= Fuzzy.SURE) {
            val i = ctx.packageManager.getLaunchIntentForPackage(app.first.activityInfo.packageName) ?: return warn("Приложение «${app.second}» не запускается.")
            return if (start(i)) "открыл ${app.second} (похоже на «$name»)" else warn("Не удалось открыть «${app.second}».")
        }
        val q = "Не нашёл «$name». Ближе всего «${app.second}» — открыть?"
        onSuggest?.invoke(Step("open_app", app.second), q) ?: say(q)
        return "спросил: ${app.second}?"
    }

    private fun openAppPick(apps: List<Pair<android.content.pm.ResolveInfo, String>>, n: String): Pair<Pair<android.content.pm.ResolveInfo, String>, Int>? {
        val want = ALIASES[n] ?: n
        val w1 = want.lowercase(); val w2 = latin(want); val w3 = latin(n)
        fun score(label: String): Int {
            val l = label.lowercase(); val ll = latin(label)
            return when {
                l == w1 || l == n -> 100
                ll.isNotEmpty() && (ll == w2 || ll == w3) -> 95
                l.startsWith(w1) || l.startsWith(n) -> 80
                ll.isNotEmpty() && (ll.startsWith(w2) || (w3.length >= 3 && ll.startsWith(w3))) -> 75
                l.contains(w1) || l.contains(n) -> 60
                ll.isNotEmpty() && w2.length >= 3 && ll.contains(w2) -> 55
                else -> 0
            }
        }
        val best = apps.maxByOrNull { score(it.second) } ?: return null
        val sc = score(best.second)
        return if (sc > 0) best to sc else null
    }

    // ---------- hardware ----------

    private fun torch(on: Boolean): String {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return warn("Фонарик недоступен.")
        return try {
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return warn("На этом телефоне нет вспышки.")
            cm.setTorchMode(id, on)
            if (on) "фонарик вкл" else "фонарик выкл"
        } catch (e: Exception) {
            warn("Фонарик сейчас занят камерой. Закройте камеру и повторите.")
        }
    }

    private fun volume(v: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val st = AudioManager.STREAM_MUSIC
        val flags = AudioManager.FLAG_SHOW_UI
        when (v) {
            "up" -> repeat(2) { am.adjustStreamVolume(st, AudioManager.ADJUST_RAISE, flags) }
            "down" -> repeat(2) { am.adjustStreamVolume(st, AudioManager.ADJUST_LOWER, flags) }
            "mute" -> {
                am.adjustStreamVolume(st, AudioManager.ADJUST_MUTE, flags)
                if (canDnd()) am.ringerMode = AudioManager.RINGER_MODE_VIBRATE   // the ringer needs DND access
            }
            "unmute" -> {
                am.adjustStreamVolume(st, AudioManager.ADJUST_UNMUTE, flags)
                if (canDnd()) am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            }
            else -> {
                val pct = (v.toIntOrNull() ?: return "не понял громкость").coerceIn(0, 100)
                val max = am.getStreamMaxVolume(st)
                // "минимальная громкость" must still be audible: at least one step unless 0 was asked
                am.setStreamVolume(st, if (pct == 0) 0 else (max * pct / 100).coerceIn(1, max), flags)
            }
        }
        return "громкость: $v"
    }

    private fun canDnd() = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted

    private fun dnd(on: Boolean): String {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return warn("Нужен доступ к режиму «Не беспокоить». Открыл настройки: включите Джарвиса и повторите.")
        }
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return if (on) "не беспокоить вкл" else "не беспокоить выкл"
    }

    private fun media(v: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val code = when (v) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return "медиа: $v"
    }

    private fun brightness(v: String): String {
        if (!Settings.System.canWrite(ctx)) {
            start(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
            return warn("Чтобы менять яркость, разрешите Джарвису изменять системные настройки. Открыл этот экран.")
        }
        val pct = when (v) {
            "up", "down" -> {
                val now = runCatching { Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128) * 100 / 255
                (now + if (v == "up") 20 else -20).coerceIn(5, 100)
            }
            else -> (v.toIntOrNull() ?: return "не понял яркость").coerceIn(0, 100)
        }
        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (pct * 255 / 100).coerceAtLeast(3))
        return "яркость $pct%"
    }

    private fun battery(): String {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return "Заряд $pct%" + if (bm.isCharging) ", заряжается." else "."
    }

    private fun date(): String = SimpleDateFormat("'Сегодня' EEEE, d MMMM yyyy", Locale("ru")).format(Date())

    private fun time(): String = SimpleDateFormat("'Сейчас' HH:mm, EEEE, d MMMM", Locale("ru")).format(Date())

    // ---------- clock ----------

    private fun alarm(v: String): String {
        if (v.startsWith("in:")) {
            // «разбуди меня через 8 часов»
            val secs = v.removePrefix("in:").toLongOrNull()?.coerceIn(60, 86400) ?: return "не понял время"
            val c = java.util.Calendar.getInstance().apply { timeInMillis = System.currentTimeMillis() + secs * 1000 }
            val hhmm = "%02d:%02d".format(c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
            val r = alarm(hhmm)
            if (r.startsWith("будильник")) say("Будильник на $hhmm, через ${Brain.dur(secs / 60 * 60, true)}.")
            return r
        }
        val m = Regex("(\\d{1,2}):(\\d{2})").find(v) ?: return "не понял время"
        val h = m.groupValues[1].toInt().coerceIn(0, 23); val mi = m.groupValues[2].toInt().coerceIn(0, 59)
        val ok = start(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, mi).putExtra(AlarmClock.EXTRA_MESSAGE, "Джарвис").putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return if (ok) "будильник %02d:%02d".format(h, mi) else warn("Не нашёл приложение часов для будильника.")
    }

    private fun clock(v: String): String {
        val (act, ok) = when (v) {
            "cancel_timer" -> "android.intent.action.DISMISS_TIMER" to "таймер отменён"
            "timers" -> "android.intent.action.SHOW_TIMERS" to "вот таймеры"
            else -> AlarmClock.ACTION_SHOW_ALARMS to "вот будильники"
        }
        return if (start(Intent(act))) ok else warn("Не нашёл приложение часов.")
    }

    private fun timer(v: String): String {
        val secs = v.endsWith("s")
        val n = (Regex("\\d+").find(v)?.value?.toIntOrNull() ?: return "не понял время").coerceIn(1, if (secs) 86400 else 1440)
        val min = n
        val ok = start(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, if (secs) n else n * 60)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Джарвис").putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return if (ok) (if (secs) "таймер на $n сек" else "таймер на $min мин") else warn("Не нашёл приложение часов для таймера.")
    }

    // ---------- reminders and stopwatch (no model) ----------

    private fun remind(v: String): String {
        val r = Reminders.add(ctx, v)
        say(r)
        if (!Reminders.exactOk(ctx) && !exactHinted && Build.VERSION.SDK_INT >= 31) {
            exactHinted = true
            if (start(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName))))
                say("Чтобы напоминания приходили минута в минуту, разрешите Джарвису будильники и напоминания. Открыл эту настройку.")
        }
        return r
    }

    private val swFile = File(ctx.filesDir, "stopwatch.txt")

    /** start | stop | reset | elapsed | show | lap. Start time, last lap and lap count are kept in a file, so they survive the app being closed. */
    private fun stopwatch(v: String): String {
        val l = runCatching { swFile.readLines() }.getOrDefault(emptyList())
        val began = l.getOrNull(0)?.trim()?.toLongOrNull()
        val now = System.currentTimeMillis()
        val laps = l.getOrNull(2)?.trim()?.toIntOrNull() ?: 0
        return when {
            v == "start" || (v == "show" && began == null) -> { swFile.writeText(now.toString()); if (began != null) "Секундомер запущен заново." else "Секундомер запущен." }
            began == null -> "Секундомер не запущен."
            v == "stop" -> { swFile.delete(); "Секундомер остановлен: " + Brain.dur((now - began) / 1000) + (if (laps > 0) ", кругов $laps." else ".") }
            v == "reset" -> { swFile.delete(); "Секундомер сброшен." }
            v == "lap" -> {
                val last = l.getOrNull(1)?.trim()?.toLongOrNull() ?: began
                swFile.writeText("$began\n$now\n${laps + 1}")
                "Круг ${laps + 1}: " + Brain.dur((now - last) / 1000) + ", всего " + Brain.dur((now - began) / 1000) + "."
            }
            else -> "На секундомере " + Brain.dur((now - began) / 1000) + "."
        }
    }

    // ---------- web ----------

    private fun search(q: String): String {
        if (start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))) return "ищу «$q»"
        return if (start(Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(q))))) "ищу «$q»" else "нет браузера"
    }

    private fun openUrl(u: String): String {
        val url = if (u.startsWith("http")) u else "https://" + u.trim()
        return if (start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) "открыл $url" else "нет браузера"
    }

    private fun settings(v: String): String {
        // 5.3: pages Android lets an app open but not switch by itself
        val extra = when (v) {
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS to "Открыл режим полёта: Android не даёт приложениям включать его самим."
            "dark" -> "android.settings.DARK_THEME_SETTINGS" to "Открыл настройки тёмной темы."
            "saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Открыл режим энергосбережения."
            "internet" -> (if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS) to ""
            "nfc" -> (if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS) to ""
            else -> null
        }
        if (extra != null) {
            if (start(Intent(extra.first)) || (v == "dark" && start(Intent(Settings.ACTION_DISPLAY_SETTINGS))) || start(Intent(Settings.ACTION_SETTINGS))) {
                if (extra.second.isNotEmpty()) say(extra.second); return "открыл настройки $v"
            }
            return warn("Настройки не открываются.")
        }
        val action = when (v) {
            "wifi" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return if (start(Intent(action))) "открыл настройки $v" else "не открываются"
    }

    // ---------- people ----------

    /** All contacts with a number: (name, number). Empty without the permission. */
    private fun contacts(): List<Pair<String, String>> {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use {
                while (it.moveToNext() && out.size < 5000) { val n = it.getString(0) ?: continue; val num = it.getString(1) ?: continue; out.add(n to num) }
            }
        }
        return out
    }

    /** "мама", "маме", "Саше": finds a contact by the first letters of the name (Russian endings change). */
    private fun phoneOf(who: String): String? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 3) return digits
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val w = who.lowercase().replace('ё', 'е').trim()
        val stem = if (w.length > 4) w.dropLast(1) else w
        val cur = ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null) ?: return null
        cur.use {
            var fallback: String? = null
            while (it.moveToNext()) {
                val name = (it.getString(0) ?: "").lowercase().replace('ё', 'е')
                val num = it.getString(1) ?: continue
                if (name == w) return num
                if (fallback == null && name.split(' ').any { p -> p.startsWith(stem.take(maxOf(3, stem.length - 1))) }) fallback = num
            }
            return fallback
        }
    }

    private fun dial(v: String): String {
        val speaker = v.endsWith("|speaker")
        val who = v.removeSuffix("|speaker").trim()
        val num = phoneOf(who)
        if (num == null) {
            // «позвони Сашу Петрову» with a typo or a recognizer slip → «Ближе всего Саша Петров — позвонить?»
            val book = contacts()
            val w = who.lowercase().replace('ё', 'е').trim()
            val hit = if (book.isEmpty()) null else listOf(w, Brain.deacc(w)).distinct()
                .mapNotNull { Fuzzy.best(it, book.map { c -> c.first }, 0.6) }.maxByOrNull { it.second }
            if (hit != null) {
                val q = "Не нашёл «$who» в контактах. Ближе всего «${hit.first}» — позвонить?"
                onSuggest?.invoke(Step("dial", hit.first + if (speaker) "|speaker" else ""), q) ?: say(q)
                return "спросил: ${hit.first}?"
            }
        }
        start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + (num ?: ""))))
        if (num != null && speaker) { say("Нажмите вызов, громкую связь включу сам."); speakerLater() }
        if (num != null) return "набор открыт, нажми вызов"
        return if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            warn("Открыл набор номера. Чтобы звонить по имени, дайте доступ к контактам: Настройки Джарвиса → Разрешения.")
        else warn("Не нашёл «$who» в контактах. Открыл набор номера.")
    }

    private fun sms(v: String): String {
        val who = v.substringBefore(':').trim()
        val text = if (':' in v) v.substringAfter(':').trim() else ""
        val num = phoneOf(who)
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + (num ?: ""))).putExtra("sms_body", text))
        return if (num != null) "черновик готов, нажми отправить" else "открыл SMS, получателя «$who» выбери сам"
    }

    // ---------- 4.9: messages by voice (always a draft: the user presses «Отправить» in the app) ----------

    private val TG = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus", "tw.nekomimi.nekogram")
    private val WA = listOf("com.whatsapp", "com.whatsapp.w4b")

    /** «напиши Маше в телеграм привет»: finds the contact, reads the draft back and waits for «да». Never sends by itself. */

    /** Rates of the Central Bank of Russia, cached for the day; offline falls back to the last saved rate with its date. */
    private fun fx(v: String): String {
        val p = v.split('|'); val amount = p[0].toDoubleOrNull() ?: return "Не понял сумму."
        val file = File(ctx.filesDir, "fx.json")
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        var cache = runCatching { JSONObject(file.readText()) }.getOrNull()
        var note = ""
        if (cache == null || cache.optString("day") != today) {
            val fresh = runCatching {
                val c = java.net.URL("https://www.cbr-xml-daily.ru/daily_json.js").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 6000
                val j = JSONObject(c.inputStream.bufferedReader().readText()).getJSONObject("Valute")
                val rates = JSONObject()
                for (k in j.keys()) { val o = j.getJSONObject(k); rates.put(k, o.getDouble("Value") / o.getDouble("Nominal")) }
                JSONObject().put("day", today).put("rates", rates).also { file.writeText(it.toString()) }
            }.getOrNull()
            if (fresh != null) cache = fresh
            else if (cache != null) note = ", по курсу ЦБ на " + cache.optString("day").split('-').reversed().joinToString(".") + ", интернета сейчас нет"
            else return "Нет интернета, а сохранённого курса у меня ещё нет."
        }
        val r = cache!!.getJSONObject("rates"); val m = HashMap<String, Double>()
        for (k in r.keys()) m[k] = r.getDouble(k)
        return Currency.say(amount, p[1], p[2], m, note)
    }

    /** 5.9: weather by voice. Open-Meteo, no key; the city is remembered in weather.json, last forecast is kept for offline. */
    private fun weather(v: String): String {
        val p = v.split('|'); val kind = p[0]; val d = p[1].toIntOrNull() ?: 0
        val file = File(ctx.filesDir, "weather.json")
        val st = runCatching { JSONObject(file.readText()) }.getOrNull() ?: JSONObject()
        val said = p.getOrElse(2) { "" }
        var city = said.ifEmpty { st.optString("home") }
        if (city.isEmpty()) return "Скажите, например: погода в Москве, сэр. Я запомню город."
        return runCatching {
            fun get(u: String): String {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 7000; c.setRequestProperty("User-Agent", "Jarvis/5.9")
                return c.inputStream.bufferedReader().readText()
            }
            var lat = 0.0; var lon = 0.0; var name = city
            val known = st.optJSONObject("geo")?.optJSONObject(city.lowercase())
            if (known != null) { lat = known.getDouble("lat"); lon = known.getDouble("lon"); name = known.getString("name") }
            else {
                var found = false
                for (cand in Weather.candidates(city)) {
                    val r = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&language=ru&name=" + java.net.URLEncoder.encode(cand, "UTF-8")))
                    val a = r.optJSONArray("results")
                    if (a != null && a.length() > 0) { val o = a.getJSONObject(0)
                        lat = o.getDouble("latitude"); lon = o.getDouble("longitude"); name = o.optString("name", cand); found = true
                        val geo = st.optJSONObject("geo") ?: JSONObject()
                        geo.put(city.lowercase(), JSONObject().put("lat", lat).put("lon", lon).put("name", name)); st.put("geo", geo)
                        break }
                }
                if (!found) return "Не нашёл город «$city», сэр. Назовите ещё раз."
            }
            if (said.isNotEmpty()) st.put("home", name)
            val j = JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=3&wind_speed_unit=ms"))
            file.writeText(st.toString())
            val cur = j.getJSONObject("current"); val dl = j.getJSONObject("daily")
            val i = d.coerceIn(0, dl.getJSONArray("time").length() - 1)
            val showCity = if (said.isNotEmpty()) name else ""
            Weather.say(kind, i, showCity, cur.getDouble("temperature_2m"), cur.getDouble("apparent_temperature"), cur.getInt("weather_code"),
                cur.getDouble("wind_speed_10m"), dl.getJSONArray("temperature_2m_max").getDouble(i), dl.getJSONArray("temperature_2m_min").getDouble(i),
                dl.getJSONArray("weather_code").getInt(i), dl.getJSONArray("precipitation_probability_max").optInt(i, 0), "")
        }.getOrElse { if (it is java.io.IOException || it is org.json.JSONException) "Не получилось узнать погоду: похоже, нет интернета, сэр." else "Не получилось узнать погоду, сэр." }
    }

    /** 6.0: translation by voice, MyMemory (no key). The phrase is also spoken in the target language when the engine has that voice. */
    private fun unesc(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")

    private fun translate(v: String): String {
        val tgt = v.substringBefore('|'); val text = v.substringAfter('|').trim()
        val src = Translate.source(text, tgt)
        if (src == tgt) { say("Это уже на этом языке, сэр."); return "перевод не нужен" }
        val out = runCatching {
            val u = "https://api.mymemory.translated.net/get?langpair=$src%7C$tgt&q=" + java.net.URLEncoder.encode(text, "UTF-8")
            val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 7000; c.setRequestProperty("User-Agent", "Jarvis/6.0")
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val r = unesc(j.getJSONObject("responseData").optString("translatedText").trim())
            if (r.isEmpty() || r.equals(text, true) || j.optInt("responseStatus", 200) != 200) null else r
        }.getOrElse { if (it is java.io.IOException) "" else null }
        if (out == null) { say("Не получилось перевести, сэр."); return "нет перевода" }
        if (out.isEmpty()) { say("Для перевода нужен интернет, сэр."); return "нет интернета" }
        val line = Translate.say(tgt, out)
        if (tgt == "ru") say(line) else { onForeign?.let { f -> f(line, out, tgt) } ?: say(line) }
        return line
    }

    /** 6.4: headlines from public RSS (Lenta, TASS). The last set is cached for offline. */
    private fun drive(v: String): String {
        val p = Jarvis.prefs
        if (v == "on") {
            if (!p.drive) { p.set("driveRead", p.readNotifs.toString()) }
            p.set("drive", "true"); p.set("readNotifs", "true"); p.set("speak", "true")
            val access = NotifService.enabled(ctx)
            if (!access) runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return Drive.onSay(p.driveRead, access).also(say)
        }
        if (p.drive) { p.set("drive", "false"); p.set("readNotifs", p.driveRead.toString()) }
        return Drive.offSay().also(say)
    }

    private fun sos(v: String): String {
        when {
            v == "on" -> {
                val ok = Sos.start(ctx)
                return (if (ok) "Мигаю фонариком: три коротких, три длинных, три коротких. Скажите «стоп», чтобы остановить." else "Не получилось: нет вспышки или её занимает камера.").also(say)
            }
            v == "off" -> { Sos.stop(ctx); return "Сигнал выключен.".also(say) }
            v.startsWith("dial:") -> {
                val n = v.substring(5)
                val q = "Набрать ${n}, вызвать ${Sos.who(n)}? Скажите «да». Нажать вызов нужно будет вам."
                onSuggest?.invoke(Step("sos", "dialyes:$n"), q) ?: say(q); return "спросил: набрать $n"
            }
            v.startsWith("dialyes:") -> {
                val n = v.substring(8)
                return runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Номер $n набран на экране. Нажмите зелёную кнопку вызова."
                }.getOrDefault("Не удалось открыть набор номера.").also(say)
            }
        }
        return "неизвестное действие"
    }

    private fun news(v: String): String {
        val n = v.toIntOrNull() ?: 5
        val file = File(ctx.filesDir, "news.json")
        var items: List<String> = emptyList(); var net = false
        for (u in News.FEEDS) {
            val r = runCatching {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 7000; c.setRequestProperty("User-Agent", "Jarvis/6.4")
                News.titles(c.inputStream.bufferedReader().readText(), 8)
            }
            if (r.isSuccess) { net = true; items = r.getOrThrow(); if (items.isNotEmpty()) break }
        }
        if (items.isNotEmpty()) {
            runCatching { file.writeText(JSONObject().put("t", java.text.SimpleDateFormat("d MMMM, HH:mm", java.util.Locale("ru")).format(java.util.Date())).put("i", org.json.JSONArray(items)).toString()) }
            val line = News.say(items.take(n)); say(line); return line
        }
        val old = runCatching { JSONObject(file.readText()) }.getOrNull()
        if (!net && old != null) {
            val a = old.getJSONArray("i"); val line = News.say((0 until a.length()).map { a.getString(it) }.take(n), "на " + old.optString("t"))
            say(line); return line
        }
        say(if (net) "Не получилось получить новости, сэр." else "Для новостей нужен интернет, сэр."); return "нет новостей"
    }

    private fun subs(host: String): String {
        val r = runCatching {
            val c = java.net.URL("https://crt.sh/?q=%25." + Uri.encode(host) + "&output=json&exclude=expired&deduplicate=Y").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", "Jarvis/7.5")
            c.inputStream.bufferedReader().readText().take(6_000_000)
        }
        val line = if (r.isFailure) (if (r.exceptionOrNull() is java.io.IOException && r.exceptionOrNull() !is java.net.SocketTimeoutException) Subs.OFFLINE else Subs.FAIL)
            else FullRecon.crtNames(r.getOrThrow(), host, 200).let { Subs.speech(host, it.first, it.second) }
        say(line); return line
    }

    private fun archive(host: String): String {
        val r = runCatching {
            val c = java.net.URL("https://archive.org/wayback/available?url=" + Uri.encode(host)).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", "Jarvis/7.4")
            JSONObject(c.inputStream.bufferedReader().readText())
        }
        if (r.isFailure) { say(Archive.OFFLINE); return Archive.OFFLINE }
        val (line, url) = Archive.result(host, r.getOrThrow())
        say(line)
        if (url != null) start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        return line
    }

    private fun mynet(): String {
        val r = runCatching {
            val c = java.net.URL("http://ip-api.com/json/?fields=status,country,city,isp,mobile,proxy,hosting,query&lang=ru").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 6000; c.setRequestProperty("User-Agent", "Jarvis/7.2")
            JSONObject(c.inputStream.bufferedReader().readText())
        }
        val line = if (r.isFailure) MyNet.OFFLINE else (MyNet.speech(r.getOrThrow()) ?: MyNet.FAIL)
        say(line); return line
    }

    private fun shopDo(v: String): String {
        val sh = shop ?: return "Список покупок сейчас недоступен."
        val kind = v.substringBefore('|'); val items = v.substringAfter('|', "").split(';').filter { it.isNotBlank() }
        return when (kind) {
            "add" -> { val a = sh.add(items)
                if (a.isEmpty()) "Это уже в списке покупок." else "Добавил в список покупок: " + a.joinToString(", ") + ". Всего " + sh.countWord(sh.total()) + "." }
            "del" -> { val n = sh.remove(items); if (n == 0) "Такого в списке покупок нет." else "Вычеркнул. Осталось " + sh.countWord(sh.total()) + "." }
            "clear" -> { val n = sh.total()
                if (n == 0) "Список покупок и так пуст." else {
                    val q = "Очистить список покупок, " + sh.countWord(n) + "? Скажите да."
                    onSuggest?.invoke(Step("shop", "clearyes"), q) ?: say(q); "спросил: очистить покупки" } }
            "clearyes" -> { sh.clear(); "Список покупок очищен." }
            else -> sh.say()
        }
    }

    private fun msg(v: String): String {
        val p = v.split('|', limit = 3)
        if (p.size < 3) return "не понял сообщение"
        val (app, who, text) = p
        var name = who; var num = phoneOf(who)
        if (num == null) {
            val book = contacts()
            val w = who.lowercase().replace('ё', 'е')
            listOf(w, Brain.deacc(w)).distinct().mapNotNull { Fuzzy.best(it, book.map { c -> c.first }, 0.6) }.maxByOrNull { it.second }?.let { hit ->
                name = hit.first; num = book.firstOrNull { it.first == hit.first }?.second
            }
        }
        val appN = when (app) { "tg" -> "Telegram"; "wa" -> "WhatsApp"; else -> "SMS" }
        val to = if (name.equals(who, true)) who else name
        val q = "Написать $to в $appN: «$text»? Скажите «да», и я открою черновик."
        onSuggest?.invoke(Step("msg_send", listOf(app, num ?: "", text, to).joinToString("|")), q) ?: say(q)
        return "спросил: $appN $to"
    }

    private fun msgSend(v: String): String {
        val p = v.split('|', limit = 4)
        if (p.size < 4) return "не понял сообщение"
        val (app, num, text, who) = p
        val digits = num.filter { it.isDigit() }.let { if (it.length == 11 && it.startsWith("8")) "7" + it.drop(1) else it }
        fun share(pkgs: List<String>) = pkgs.any { start(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(it)) }
        return when (app) {
            "wa" -> {
                val ok = (digits.length >= 10 && WA.any { start(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=" + Uri.encode(text))).setPackage(it)) }) || share(WA)
                if (!ok) warn("WhatsApp не установлен.") else { say(if (digits.length >= 10) "Черновик готов. Нажмите «Отправить»." else "Выберите $who в WhatsApp и нажмите «Отправить»."); "открыл WhatsApp" }
            }
            "tg" -> if (share(TG)) { say("Выберите $who в Telegram и нажмите «Отправить»."); "открыл Telegram" } else warn("Telegram не установлен.")
            else -> {
                start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + num)).putExtra("sms_body", text))
                say(if (num.isNotEmpty()) "Черновик SMS готов. Нажмите «Отправить»." else "Выберите получателя и нажмите «Отправить»."); "открыл SMS"
            }
        }
    }

    // ---------- 4.9: music and maps ----------

    private val MUSIC_APPS = listOf("ru.yandex.music" to "Яндекс Музыке", "com.spotify.music" to "Spotify", "com.google.android.apps.youtube.music" to "YouTube Music")

    /** «включи музыку Queen»: the music app's own search-and-play, then any player that takes the request, then YouTube search. */
    private fun music(v: String): String {
        val q = v.substringBefore('|').trim()
        val want = v.substringAfter('|', "")
        fun play(pkg: String?): Boolean {
            val i = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(SearchManager.QUERY, q).putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            if (pkg != null) i.setPackage(pkg)
            return start(i)
        }
        fun yt(): Boolean = start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))))
        if (q.isEmpty()) {
            val pkg = when (want) { "spotify" -> "com.spotify.music"; "ytmusic" -> "com.google.android.apps.youtube.music"; else -> "com.google.android.youtube" }
            val i = ctx.packageManager.getLaunchIntentForPackage(pkg)
            return if (i != null && start(i)) "открыл плеер" else warn("Это приложение не установлено.")
        }
        val order = when (want) {
            "spotify" -> listOf("com.spotify.music" to "Spotify")
            "ytmusic" -> listOf("com.google.android.apps.youtube.music" to "YouTube Music")
            "youtube" -> emptyList()
            else -> MUSIC_APPS
        }
        for ((pkg, label) in order) if (play(pkg)) { say("Включаю «$q» в $label."); return "музыка: $q ($label)" }
        if (want.isEmpty() && play(null)) { say("Ищу «$q»."); return "музыка: $q" }
        if (yt()) { say("Открываю «$q» на YouTube."); return "YouTube: $q" }
        return warn("Не нашёл, чем включить музыку.")
    }

    /** «маршрут до вокзала»: Яндекс Навигатор / Карты if installed, else Google Maps directions, else any map app. */
    private fun route(dest: String): String {
        val e = Uri.encode(dest)
        if (start(Intent(Intent.ACTION_VIEW, Uri.parse("yandexnavi://map_search?text=$e")).setPackage("ru.yandex.yandexnavi"))) { say("Ищу «$dest» в Навигаторе. Выберите место, и маршрут построится."); return "Навигатор: $dest" }
        if (start(Intent(Intent.ACTION_VIEW, Uri.parse("yandexmaps://maps.yandex.ru/?text=$e")).setPackage("ru.yandex.yandexmaps"))) { say("Нашёл «$dest» в Яндекс Картах. Нажмите «Маршрут»."); return "Яндекс Карты: $dest" }
        if (start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$e")).setPackage("com.google.android.apps.maps"))) { say("Строю маршрут до «$dest»."); return "Google Maps: $dest" }
        if (start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$e")))) { say("Открыл «$dest» на карте."); return "карта: $dest" }
        return if (start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$e")))) "маршрут в браузере" else warn("Не нашёл приложение карт.")
    }

    private fun showMap(q: String): String {
        val e = Uri.encode(q)
        return if (start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$e"))) || start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=$e"))))
            "карта: $q" else warn("Не нашёл приложение карт.")
    }

    // ---------- 4.9: phone state, no model ----------

    private fun gb(b: Long): String = String.format(Locale.US, "%.1f", b / 1_073_741_824.0).replace('.', ',')

    private fun phoneState(k: String): String = when (k) {
        "storage" -> {
            val st = android.os.StatFs(android.os.Environment.getDataDirectory().path)
            "Свободно ${gb(st.availableBytes)} ГБ из ${gb(st.totalBytes)} ГБ."
        }
        "ram" -> {
            val mi = android.app.ActivityManager.MemoryInfo()
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
            val used = mi.totalMem - mi.availMem
            "Оперативной памяти занято ${gb(used)} ГБ из ${gb(mi.totalMem)}, свободно ${gb(mi.availMem)} ГБ" + (if (mi.lowMemory) ", памяти мало." else ".")
        }
        "android" -> "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}."
        "wifi" -> wifiState()
        "charging" -> {
            val i = ctx.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plug = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val pct = (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            when {
                st == BatteryManager.BATTERY_STATUS_FULL && plug != 0 -> "Заряжен полностью, $pct%."
                plug != 0 -> "Да, заряжается" + when (plug) { BatteryManager.BATTERY_PLUGGED_USB -> " от USB"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> " без провода"; else -> "" } + ", $pct%."
                else -> "Нет, не заряжается. Заряд $pct%."
            }
        }
        else -> "Не понял, что проверить."
    }

    @Suppress("DEPRECATION")
    private fun wifiState(): String {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Интернета сейчас нет."
        val net = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
            val mob = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
            return (if (mob) "Wi-Fi не подключён, работает мобильный интернет" else "Wi-Fi не подключён") + (if (net) "." else ", но интернет не отвечает.")
        }
        val wi = runCatching { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo }.getOrNull()
        val ssid = wi?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" && it != "0x" }
        val lvl = wi?.rssi?.let { android.net.wifi.WifiManager.calculateSignalLevel(it, 5) }
        val sig = when (lvl) { null -> ""; 4 -> ", сигнал отличный"; 3 -> ", сигнал хороший"; 2 -> ", сигнал средний"; else -> ", сигнал слабый" }
        return (if (ssid != null) "Подключён к Wi-Fi «$ssid»" else "Wi-Fi подключён (название сети Android показывает только с доступом к геолокации)") + sig + (if (net) "." else ", но интернет не отвечает.")
    }

    // ---------- 4.9: morning and night ----------

    private fun nextAlarm(): Long? = runCatching { (ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).nextAlarmClock?.triggerTime }.getOrNull()

    private fun hm(t: Long) = SimpleDateFormat("HH:mm", Locale("ru")).format(Date(t))

    private fun routine(k: String): String {
        val now = System.currentTimeMillis()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val p = ArrayList<String>()
        val day = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 23); set(java.util.Calendar.MINUTE, 59); set(java.util.Calendar.SECOND, 59) }.timeInMillis
        if (k == "morning") {
            if (canDnd()) runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
            p.add("Доброе утро. " + SimpleDateFormat("'Сейчас' HH:mm, EEEE, d MMMM.", Locale("ru")).format(Date(now)))
            p.add(battery())
            val today = Reminders.all(ctx).filter { it.at in now..day }.sortedBy { it.at }
            p.add(if (today.isEmpty()) "На сегодня напоминаний нет." else "Сегодня напоминаний: ${today.size}. " + today.take(3).joinToString("; ") { "в ${hm(it.at)} ${it.text}" } + ".")
            nextAlarm()?.takeIf { it - now < 24 * 3600_000L }?.let { p.add("Следующий будильник в ${hm(it)}.") }
            NotifService.unread()?.let { n -> p.add(if (n == 0) "Новых уведомлений нет." else "Уведомлений в шторке: $n. Скажите «прочитай уведомления».") }
        } else {
            p.add(if (canDnd()) { runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }; "Включил «не беспокоить»." }
                else "«Не беспокоить» не включил: нет доступа, он есть в настройках Джарвиса.")
            runCatching { torchQuiet() }
            val a = nextAlarm()
            p.add(if (a != null && a - now < 24 * 3600_000L) "Будильник на ${hm(a)}." else "Будильник не стоит. Скажите «будильник на 7», если нужен.")
            val tomorrow = Reminders.all(ctx).count { it.at in day + 1..day + 86_400_000L }
            if (tomorrow > 0) p.add("Завтра напоминаний: $tomorrow.")
            if (nightDim() && Settings.System.canWrite(ctx)) runCatching {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 8)
                p.add("Яркость на минимум.")
            }
            p.add("Спокойной ночи.")
        }
        return p.joinToString(" ")
    }

    /** Night routine: the flashlight off, without a spoken warning when there is no flash. */
    private fun torchQuiet() {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }?.let { cm.setTorchMode(it, false) }
    }

    // ---------- 5.3: runtime permissions, asked the first time a command needs one ----------

    private val askedFile = File(ctx.filesDir, "perms_asked.txt")
    private fun has(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Says why, opens the Jarvis window that asks, and keeps the step to run once allowed. false = already asked once (the caller falls back). */
    private fun askPerm(p: String, why: String, step: Step): Boolean {
        val asked = runCatching { askedFile.readLines() }.getOrDefault(emptyList())
        if (p in asked) return false
        runCatching { askedFile.appendText(p + "\n") }
        permStep = step
        say(why)
        start(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_PERM, p).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        return true
    }

    /** 6.3: «Джарвис, жесты». The camera permission is asked the first time, with a spoken reason. */
    private fun gestures(v: String): String {
        val f = onGestures ?: return warn("Жесты недоступны.")
        if (v == "off") return f(false).also(say)
        if (!has(android.Manifest.permission.CAMERA)) {
            if (askPerm(android.Manifest.permission.CAMERA, "Сэр, для жестов мне нужна камера. Она включается только по команде «жесты», кадры не сохраняются и никуда не отправляются. Разрешите доступ.", Step("gestures", "on")))
                return "спросил доступ к камере"
            return warn("Без доступа к камере жесты не работают. Его можно дать в настройках Джарвиса, раздел Разрешения.")
        }
        return f(true).also(say)
    }

    private fun dayLabel(t: Long): String {
        val d = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(),
            java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).toLocalDate())
        return when (d) { 0L -> "сегодня"; 1L -> "завтра"; 2L -> "послезавтра"; -1L -> "вчера"; else -> SimpleDateFormat("d MMMM", Locale("ru")).format(Date(t)) }
    }

    private fun whenSay(t: Long) = dayLabel(t) + " в " + hm(t)

    // ---------- 5.3: notifications by voice ----------

    /** «ответь ей ок»: reads the answer back and waits for «да». Never sends by itself. */
    private fun reply(v: String): String {
        if (!NotifService.enabled(ctx)) return NotifService.read(ctx).also(say)
        val (it, text, _) = NotifService.findReply(v.substringBefore('|') == "last", v.substringAfter('|').trim())
            ?: return warn("Нет уведомлений, на которые можно ответить из шторки.")
        if (text.isBlank()) return warn("Не понял, что ответить.")
        val q = "Ответить «${it.title.ifBlank { it.app }}» в ${it.app}: «$text»? Скажите «да»."
        onSuggest?.invoke(Step("reply_send", it.key + "|" + text), q) ?: say(q)
        return "спросил: ответ ${it.app}"
    }

    // ---------- 5.3: calendar ----------

    /** «что у меня завтра»: the day's events, if the user allowed reading the calendar. */
    private fun calendar(v: String): String {
        val d = (v.toIntOrNull() ?: 0).coerceIn(0, 7)
        val c = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, d)
        }
        val from = c.timeInMillis; c.add(java.util.Calendar.DAY_OF_YEAR, 1); val to = c.timeInMillis
        val label = when (d) { 0 -> "Сегодня"; 1 -> "Завтра"; 2 -> "Послезавтра"; else -> "В этот день" }
        if (!has(android.Manifest.permission.READ_CALENDAR)) {
            if (askPerm(android.Manifest.permission.READ_CALENDAR, "Чтобы прочитать ваши планы, мне нужен доступ к календарю. Разрешите его в окне Джарвиса.", Step("cal", v))) return "спросил доступ к календарю"
            start(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/$from")))
            return warn("Доступа к календарю нет, открыл календарь. Доступ можно дать в настройках Джарвиса, раздел Разрешения.")
        }
        val b = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
        android.content.ContentUris.appendId(b, from); android.content.ContentUris.appendId(b, to)
        val day = java.time.LocalDate.now().plusDays(d.toLong())
        val ev = ArrayList<String>()
        runCatching {
            ctx.contentResolver.query(b.build(), arrayOf(android.provider.CalendarContract.Instances.TITLE, android.provider.CalendarContract.Instances.BEGIN,
                android.provider.CalendarContract.Instances.ALL_DAY), null, null, android.provider.CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
                while (cur.moveToNext() && ev.size < 8) {
                    val title = cur.getString(0)?.trim().orEmpty().ifEmpty { "без названия" }
                    val begin = cur.getLong(1)
                    if (cur.getInt(2) == 1) {
                        // all-day events are stored at UTC midnight
                        if (java.time.Instant.ofEpochMilli(begin).atZone(java.time.ZoneOffset.UTC).toLocalDate() != day) continue
                        ev.add("весь день: $title")
                    } else ev.add("в ${hm(begin)} $title")
                }
            }
        }
        val r = if (ev.isEmpty()) "$label в календаре ничего нет."
            else "$label ${ev.size} " + Brain.plural(ev.size.toLong(), "событие", "события", "событий") + ": " + ev.joinToString("; ") + "."
        say(r); return r
    }

    /** «добавь встречу завтра в 15 с Петей»: the calendar app opens with it filled in; the user presses «Сохранить». */
    private fun calAdd(v: String): String {
        val title = v.substringAfter('|', "Событие").ifBlank { "Событие" }
        val at = Brain.remindTime(v.substringBefore('|'), System.currentTimeMillis()) ?: return warn("Не понял время встречи.")
        val i = Intent(Intent.ACTION_INSERT).setData(android.provider.CalendarContract.Events.CONTENT_URI)
            .putExtra(android.provider.CalendarContract.Events.TITLE, title)
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, at)
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, at + 3600_000L)
        if (!start(i)) return warn("Не нашёл приложение календаря.")
        say("Открыл календарь: «$title», ${whenSay(at)}. Проверьте и нажмите «Сохранить».")
        return "календарь: $title"
    }

    // ---------- 5.3: alarms ----------

    private fun alarmQ(): String {
        val a = nextAlarm() ?: return "Будильников не вижу. Скажите, например, «будильник на 7»."
        return "Следующий будильник ${whenSay(a)}. Все будильники — скажите «покажи будильники»."
    }

    /** Turning an alarm off waits for «да»: a wrong guess could make the user oversleep. */
    private fun alarmOff(mode: String): String {
        val a = nextAlarm()
        if (mode != "all" && a == null) {
            val q = "Будильников не вижу. Открыть список будильников?"
            onSuggest?.invoke(Step("clock", "alarms"), q) ?: say(q); return "спросил: открыть будильники"
        }
        val q = if (mode == "all") "Отключить все будильники? Скажите «да»." else "Отключить будильник ${whenSay(a!!)}? Скажите «да»."
        onSuggest?.invoke(Step("alarm_off_do", mode), q) ?: say(q)
        return "спросил: отключить будильник"
    }

    private fun alarmOffDo(mode: String): String {
        val i = Intent(AlarmClock.ACTION_DISMISS_ALARM).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE,
            if (mode == "all") AlarmClock.ALARM_SEARCH_MODE_ALL else AlarmClock.ALARM_SEARCH_MODE_NEXT)
        if (start(i)) { say("Передал часам. Если они спросят, подтвердите на экране."); return "будильник: отключение" }
        start(Intent(AlarmClock.ACTION_SHOW_ALARMS))
        return warn("Часы не умеют отключать будильник по команде. Открыл список будильников.")
    }

    // ---------- 5.3: calls ----------

    /** «кто звонил» / «перезвони последнему»: the call log if allowed, else the dialer's own list. Calls are never placed by Jarvis: the dialer opens with the number. */
    private fun calls(v: String): String {
        if (!has(android.Manifest.permission.READ_CALL_LOG)) {
            if (askPerm(android.Manifest.permission.READ_CALL_LOG, "Чтобы сказать, кто звонил, мне нужен доступ к журналу звонков. Разрешите его в окне Джарвиса.", Step("calls", v))) return "спросил доступ к звонкам"
            start(Intent(Intent.ACTION_VIEW).setType(android.provider.CallLog.Calls.CONTENT_TYPE))
            return warn("Доступа к журналу звонков нет, открыл список звонков.")
        }
        class C(val num: String, val name: String, val type: Int, val date: Long)
        val list = ArrayList<C>()
        runCatching {
            ctx.contentResolver.query(android.provider.CallLog.Calls.CONTENT_URI, arrayOf(android.provider.CallLog.Calls.NUMBER,
                android.provider.CallLog.Calls.CACHED_NAME, android.provider.CallLog.Calls.TYPE, android.provider.CallLog.Calls.DATE),
                null, null, android.provider.CallLog.Calls.DATE + " DESC")?.use { c ->
                while (c.moveToNext() && list.size < 10) list.add(C(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getInt(2), c.getLong(3)))
            }
        }
        if (list.isEmpty()) return warn("Журнал звонков пуст.")
        fun who(c: C) = c.name.ifBlank { c.num }.ifBlank { "скрытый номер" }
        val out = android.provider.CallLog.Calls.OUTGOING_TYPE
        if (v == "redial") {
            val last = list.firstOrNull { it.type != out && it.num.isNotBlank() } ?: list.firstOrNull { it.num.isNotBlank() }
                ?: return warn("Последний номер скрыт, перезвонить не получится.")
            start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(last.num))))
            say("Набираю ${who(last)}. Нажмите вызов."); return "перезвонить: ${who(last)}"
        }
        val missed = list.count { it.type == android.provider.CallLog.Calls.MISSED_TYPE && System.currentTimeMillis() - it.date < 86_400_000L }
        val r = list.take(3).joinToString("; ") { c ->
            val kind = when (c.type) {
                android.provider.CallLog.Calls.MISSED_TYPE -> "пропущенный от"; android.provider.CallLog.Calls.INCOMING_TYPE -> "входящий от"
                out -> "вы звонили"; android.provider.CallLog.Calls.REJECTED_TYPE -> "отклонённый от"; else -> "звонок"
            }
            "$kind ${who(c)} ${whenSay(c.date)}"
        }.replaceFirstChar { it.uppercase() } + "." + (if (missed > 0) " Пропущенных за сутки: $missed. Скажите «перезвони последнему»." else "")
        say(r); return r
    }

    /** «позвони маме по громкой»: once the call connects, the speaker goes on (the dialer's own button when «Руки» are on). */
    private fun speakerLater() {
        Thread {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (i in 0 until 90) {
                SystemClock.sleep(1000)
                if (am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_IN_COMMUNICATION) continue
                SystemClock.sleep(1500)
                @Suppress("DEPRECATION") if (am.isSpeakerphoneOn) return@Thread
                val acc = JarvisAccess.instance
                if (acc != null) { if (listOf("Динамик", "Громкая связь", "Громкоговоритель", "Speaker").any { acc.tapText(it) }) return@Thread }
                @Suppress("DEPRECATION") runCatching { am.isSpeakerphoneOn = true }
                return@Thread
            }
        }.apply { isDaemon = true }.start()
    }

    // ---------- 5.3: auto-rotate, clipboard ----------

    private fun rotate(v: String): String {
        if (!Settings.System.canWrite(ctx)) {
            start(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
            return warn("Чтобы менять автоповорот, разрешите Джарвису изменять системные настройки. Открыл этот экран.")
        }
        val cur = Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        val on = when (v) { "on" -> true; "off" -> false; else -> !cur }
        Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
        return (if (on) "Автоповорот включён." else "Автоповорот выключен.").also(say)
    }

    private fun clipboard() = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

    private fun clipSet(text: String): String {
        clipboard().setPrimaryClip(android.content.ClipData.newPlainText("Джарвис", text))
        say("Скопировал: «${text.take(80)}».")
        return "в буфере ${text.length} симв."
    }

    /** Android lets an app read the clipboard only while its window is on screen. */
    private fun clip(v: String): String {
        val t = runCatching { clipboard().primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()
            ?: return "Буфер пуст или недоступен: Android даёт прочитать его, только когда Джарвис открыт на экране."
        if (t.isBlank()) return "Буфер обмена пуст."
        return if (v == "words") Brain.textStats(t) else "В буфере: " + t.take(400) + if (t.length > 400) "… и ещё ${t.length - 400} символов." else ""
    }

    // ---------- notes ----------

    private fun notes(): JSONArray = runCatching { JSONArray(notesFile.readText()) }.getOrElse { JSONArray() }

    private fun note(text: String): String {
        val a = notes()
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("text", text))
        notesFile.writeText(a.toString())
        return "записал"
    }

    fun notesJson(): JSONArray = notes()

    private fun readNotes(): String {
        val a = notes()
        if (a.length() == 0) return "Заметок нет."
        return (maxOf(0, a.length() - 5) until a.length()).joinToString(". ") { a.getJSONObject(it).optString("text") }
    }
}
