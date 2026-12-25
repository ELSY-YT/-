package com.jarvis.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reminders without the model: AlarmManager + a notification, and Jarvis reads the text aloud.
 * Kept in reminders.json, so they are set again after a reboot (BootReceiver).
 */
object Reminders {
    const val ACTION_FIRE = "com.jarvis.app.REMIND"
    private const val CH = "reminders"

    class Item(val id: Int, val at: Long, val text: String)

    private fun file(ctx: Context) = File(ctx.filesDir, "reminders.json")

    @Synchronized fun all(ctx: Context): List<Item> = runCatching {
        val a = JSONArray(file(ctx).readText())
        (0 until a.length()).map { val o = a.getJSONObject(it); Item(o.getInt("id"), o.getLong("at"), o.optString("text")) }
    }.getOrElse { emptyList() }

    @Synchronized private fun save(ctx: Context, items: List<Item>) {
        file(ctx).writeText(JSONArray(items.map { JSONObject().put("id", it.id).put("at", it.at).put("text", it.text) }).toString())
    }

    /** False on Android 12+ when exact alarms are not allowed: the reminder still comes, a few minutes late at most. */
    fun exactOk(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        runCatching { (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms() }.getOrDefault(false)

    private fun pi(ctx: Context, it: Item): PendingIntent = PendingIntent.getBroadcast(ctx, it.id,
        Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra("id", it.id).putExtra("text", it.text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(ctx: Context, it: Item) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(ctx, it)
        try {
            if (exactOk(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, it.at, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, it.at, p)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, it.at, p)
        }
    }

    /** v = "in:600|выключить плиту" (see Brain.remindArg). Returns the line Jarvis says. */
    fun add(ctx: Context, v: String): String {
        val spec = v.substringBefore('|')
        val text = v.substringAfter('|', "").trim().ifBlank { "напоминание" }
        val now = System.currentTimeMillis()
        val at = Brain.remindTime(spec, now) ?: return "Не понял, когда напомнить."
        val list = all(ctx)
        var id = ((now / 1000) % 1_000_000_000L).toInt()
        while (list.any { it.id == id }) id++
        val item = Item(id, at, text)
        save(ctx, list.filter { it.at > now - 60_000 } + item)
        schedule(ctx, item)
        val whenText = if (spec.startsWith("in:")) "через " + Brain.dur((at - now) / 1000, acc = true) else whenOf(at)
        return "Напомню $whenText: $text."
    }

    private fun whenOf(at: Long): String {
        val c = Calendar.getInstance(); val t = Calendar.getInstance().apply { timeInMillis = at }
        val hm = SimpleDateFormat("HH:mm", Locale("ru")).format(Date(at))
        val days = ((t.apply { set(Calendar.HOUR_OF_DAY, 12) }.timeInMillis - c.apply { set(Calendar.HOUR_OF_DAY, 12) }.timeInMillis) / 86_400_000L)
        return when (days) {
            0L -> "в $hm"
            1L -> "завтра в $hm"
            else -> SimpleDateFormat("d MMMM", Locale("ru")).format(Date(at)) + " в $hm"
        }
    }

    fun list(ctx: Context): String {
        val now = System.currentTimeMillis()
        val l = all(ctx).filter { it.at > now }.sortedBy { it.at }
        if (l.isEmpty()) return "Напоминаний нет."
        return "Напоминания: " + l.take(8).joinToString("; ") { whenOf(it.at) + " — " + it.text } + "."
    }

    fun cancelAll(ctx: Context): String {
        val l = all(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (it in l) runCatching { am.cancel(pi(ctx, it)) }
        save(ctx, emptyList())
        val n = l.count { it.at > System.currentTimeMillis() }
        return if (n == 0) "Напоминаний не было." else "Отменил напоминания: $n."
    }

    /** After a reboot or an update: set the future ones again, show the ones missed while the phone was off. */
    fun restore(ctx: Context) {
        val now = System.currentTimeMillis()
        val l = all(ctx)
        for (it in l) if (it.at > now) schedule(ctx, it) else notify(ctx, it.id, it.text, missed = true)
        save(ctx, l.filter { it.at > now })
    }

    fun fire(ctx: Context, id: Int, text0: String, done: () -> Unit) {
        val text = text0.ifBlank { all(ctx).firstOrNull { it.id == id }?.text ?: "напоминание" }
        save(ctx, all(ctx).filter { it.id != id })
        notify(ctx, id, text, missed = false)
        speak(ctx, text, done)
    }

    private fun notify(ctx: Context, id: Int, text: String, missed: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "Напоминания", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 30, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(if (missed) "Пропущенное напоминание" else "Напоминание").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true).setContentIntent(open).build()
        nm.notify(id, n)
    }

    /** Reads the reminder aloud: through Jarvis when the app is alive, otherwise with a short-lived speech engine (no model is loaded). */
    private fun speak(ctx: Context, text: String, done: () -> Unit) {
        val p = Prefs(File(ctx.filesDir, "prefs.json"))
        val msg = (if (p.sir) "Напоминаю, сэр: " else "Напоминаю: ") + text.trimEnd('.') + "."
        if (Jarvis.inited) { Jarvis.announce(msg); done(); return }
        if (!p.speak) { done(); return }
        val h = Handler(Looper.getMainLooper())
        val fin = AtomicBoolean(false)
        var tts: TextToSpeech? = null
        fun end() { if (fin.compareAndSet(false, true)) { h.post { runCatching { tts?.shutdown() } }; done() } }
        h.postDelayed({ end() }, 25_000)
        val l = TextToSpeech.OnInitListener { st ->
            val t = tts
            if (st != TextToSpeech.SUCCESS || t == null) { end(); return@OnInitListener }
            runCatching {
                t.language = Locale("ru", "RU")
                if (p.voiceName.isNotBlank()) t.voices?.firstOrNull { it.name == p.voiceName }?.let { t.voice = it }
                t.setPitch(p.voicePitch); t.setSpeechRate(p.voiceRate)
            }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = end()
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = end()
            })
            if (t.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "remind") != TextToSpeech.SUCCESS) end()
        }
        tts = runCatching { if (p.ttsEngine.isBlank()) TextToSpeech(ctx, l) else TextToSpeech(ctx, l, p.ttsEngine) }.getOrNull()
        if (tts == null) end()
    }
}

/** A reminder is due. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Reminders.ACTION_FIRE) return
        val pr = goAsync()
        runCatching {
            Reminders.fire(context.applicationContext, intent.getIntExtra("id", 0), intent.getStringExtra("text") ?: "") { runCatching { pr.finish() } }
        }.onFailure { runCatching { pr.finish() } }
    }
}

/** The phone restarted or Jarvis was updated: alarms are gone, set the reminders again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.intent.action.QUICKBOOT_POWERON"))
            runCatching { Reminders.restore(context.applicationContext) }
        // 6.2: the wake word comes back after a reboot (Android 14 may refuse a microphone service from here: then a tap on the notification)
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.intent.action.QUICKBOOT_POWERON"))
            runCatching { if (Prefs(java.io.File(context.filesDir, "prefs.json")).wake) WakeService.start(context.applicationContext) }
    }
}

/** Home screen widget: one microphone button that starts listening. */
class JarvisWidget : android.appwidget.AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: android.appwidget.AppWidgetManager, ids: IntArray) {
        val i = Intent(context, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val p = PendingIntent.getActivity(context, 20, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val v = android.widget.RemoteViews(context.packageName, R.layout.widget_mic)
        v.setOnClickPendingIntent(R.id.w_root, p)
        for (id in ids) manager.updateAppWidget(id, v)
    }
}
