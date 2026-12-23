package com.jarvis.app

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Keeps the last few notifications in memory (nothing is stored) and can read new ones aloud. */
class NotifService : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val line = Item(sbn.key, app, title, text.take(200))
        synchronized(recent) {
            recent.removeAll { it.key == line.key }
            recent.add(line)
            while (recent.size > 15) recent.removeAt(0)
        }
        Jarvis.init(this)
        if (Jarvis.prefs.readNotifs) Jarvis.say(line.spoken())
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(recent) { recent.removeAll { it.key == sbn.key } }
    }

    class Item(val key: String, val app: String, val title: String, val text: String) {
        fun spoken() = app + ". " + listOf(title, text).filter { it.isNotEmpty() }.joinToString(". ")
    }

    companion object {
        @Volatile var instance: NotifService? = null
        private val recent = ArrayList<Item>()

        fun enabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?.contains(ctx.packageName) == true

        /** Last three notifications, newest first, as one phrase. */
        fun read(ctx: Context): String {
            if (!enabled(ctx)) {
                runCatching {
                    ctx.startActivity(android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return "Нужен доступ к уведомлениям. Открыл настройки."
            }
            val l = synchronized(recent) { recent.takeLast(3).reversed() }
            if (l.isEmpty()) return "Новых уведомлений нет."
            return l.joinToString(". ") { it.spoken() }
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
            return "Очистил."
        }
    }
}
