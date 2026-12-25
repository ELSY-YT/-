package com.jarvis.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Keeps the last notifications in memory (nothing is stored), reads them by app or sender, and can answer one by voice. */
class NotifService : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        // what is already in the shade counts too
        runCatching { activeNotifications?.sortedBy { it.postTime }?.forEach { add(it, false) } }
    }
    override fun onListenerDisconnected() { if (instance === this) instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) { add(sbn, true) }

    private fun add(sbn: StatusBarNotification, live: Boolean) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        // the «Ответить» button of a messenger: a free-form RemoteInput
        val reply = n.actions?.firstOrNull { a ->
            a.remoteInputs?.any { it.allowFreeFormInput } == true &&
                (Build.VERSION.SDK_INT < 28 || a.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY || a.semanticAction == Notification.Action.SEMANTIC_ACTION_NONE)
        }
        val line = Item(sbn.key, app, title, text.take(200), reply)
        synchronized(recent) {
            recent.removeAll { it.key == line.key }
            recent.add(line)
            while (recent.size > 30) recent.removeAt(0)
        }
        if (!live) return
        Jarvis.init(this)
        if (Jarvis.prefs.readNotifs) Jarvis.say(line.spoken() + if (Jarvis.prefs.drive) Drive.hint(line.reply != null) else "")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(recent) { recent.removeAll { it.key == sbn.key } }
    }

    class Item(val key: String, val app: String, val title: String, val text: String, val reply: Notification.Action? = null) {
        fun spoken() = app + ". " + listOf(title, text).filter { it.isNotEmpty() }.joinToString(". ")
    }

    companion object {
        @Volatile var instance: NotifService? = null
        private val recent = ArrayList<Item>()
        /** The notification «ответь ей» answers: the one just read. */
        @Volatile private var lastKey: String? = null

        fun enabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?.contains(ctx.packageName) == true

        private fun noAccess(ctx: Context): String {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return "Нужен доступ к уведомлениям. Открыл настройки: включите Джарвиса и повторите."
        }

        /** v = "" (newest 5) or "app=telegram", "who=маша;app=whatsapp", "n=5". Grouped by app, then by sender. */
        fun read(ctx: Context, v: String = ""): String {
            if (!enabled(ctx)) return noAccess(ctx)
            val f = v.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val all = synchronized(recent) { recent.toList() }.reversed()
            var l = all
            f["app"]?.let { a -> val keys = Brain.APP_LAT[a] ?: listOf(a); l = l.filter { i -> val la = Fuzzy.latin(i.app); keys.any { it in la } } }
            f["who"]?.let { w -> l = l.filter { Brain.nameMatch(w, it.title) } }
            if (l.isEmpty()) return when {
                f["who"] != null -> "Новых сообщений от «${f["who"]}» нет."
                f["app"] != null -> "В этом приложении новых уведомлений нет."
                else -> "Новых уведомлений нет."
            }
            l = l.take(f["n"]?.toIntOrNull()?.coerceIn(1, 15) ?: 5)
            lastKey = (if (f["who"] != null || l.size == 1) l.firstOrNull { it.reply != null } else null)?.key ?: l.firstOrNull { it.reply != null }?.key
            val more = if (f.isEmpty() && all.size > l.size) " Всего уведомлений: ${all.size}." else ""
            return Brain.notifSay(l.map { Triple(it.app, it.title, it.text) }) + more
        }

        /** «ответь ей ок» / «ответь Маше ок»: which notification and what text. null = nothing to answer. */
        fun findReply(last: Boolean, text0: String): Triple<Item, String, Boolean>? {
            val items = synchronized(recent) { recent.filter { it.reply != null } }.reversed()
            if (items.isEmpty()) return null
            val byLast = items.firstOrNull { it.key == lastKey }
            if (last) return Triple(byLast ?: items.first(), text0, byLast != null)
            val w0 = text0.substringBefore(' '); val rest = text0.substringAfter(' ', "").trim()
            if (rest.isNotEmpty()) items.firstOrNull { Brain.nameMatch(w0, it.title) }?.let { return Triple(it, rest, true) }
            return Triple(byLast ?: items.first(), text0, byLast != null)
        }

        /** v = key|text. Sends the answer through the messenger's own «Ответить» button; only after the user said «да». */
        fun reply(ctx: Context, v: String): String {
            val key = v.substringBefore('|'); val text = v.substringAfter('|', "")
            val it = synchronized(recent) { recent.firstOrNull { i -> i.key == key } } ?: return "Это уведомление уже исчезло, ответить из шторки не получится."
            val a = it.reply ?: return "На это уведомление нельзя ответить из шторки."
            return runCatching {
                val inputs = a.remoteInputs
                val b = Bundle(); for (ri in inputs) b.putCharSequence(ri.resultKey, text)
                val i = Intent(); RemoteInput.addResultsToIntent(inputs, i, b)
                a.actionIntent.send(ctx, 0, i)
                "Ответил: «$text»."
            }.getOrElse { "Не получилось ответить: приложение не приняло ответ." }
        }

        /** Notifications the user can still swipe away (not ongoing ones, not Jarvis's own); null without access. */
        fun unread(): Int? {
            val s = instance ?: return null
            return runCatching { s.activeNotifications.count { it.isClearable && !it.isOngoing && it.packageName != s.packageName } }.getOrNull()
        }

        fun clear(): String {
            val s = instance ?: return "Нет доступа к уведомлениям."
            runCatching { s.cancelAllNotifications() }
            synchronized(recent) { recent.clear() }
            lastKey = null
            return "Очистил."
        }
    }
}
