package com.jarvis.app

import org.json.JSONObject

/** 7.4: «есть ли архив сайта example.com», «как выглядел сайт X раньше». One passive request to the Wayback availability API (no key). */
object Archive {
    private val HOST = "((?:[a-z0-9а-я](?:[a-z0-9а-я\\-]*[a-z0-9а-я])?\\.)+[a-zа-я]{2,24})(?:/\\S*)?"
    private val R = Regex("^(?:покажи |открой |найди |дай )?(?:(?:есть ли |найди )?(?:архив(?:ная копия| копия| версия)?|старая версия|архивную копию|старую версию)(?: страницы| сайта)?|как выглядел сайт|как выглядела страница|что было на сайте)\\s+(?:сайта |страницы |у |для )?(?:https?://)?(?:www\\.)?$HOST(?: раньше| в прошлом)?$")
    private val R2 = Regex("^(?:как выглядел|как выглядела|что было на)\\s+(?:сайт |страница |сайте )?(?:https?://)?(?:www\\.)?$HOST(?: раньше| в прошлом)?$")

    fun parse(t: String): String? {
        val s = t.trim().trim('?', '!', '.', ' ').lowercase().replace('ё', 'е')
        val h = (R.matchEntire(s) ?: R2.matchEntire(s))?.groupValues?.get(1) ?: return null
        return h
    }

    const val OFFLINE = "Для архива нужен интернет, сэр."
    const val NONE = "В архиве этого сайта нет, сэр."
    const val FAIL = "Архив не ответил, сэр."

    fun stamp(ts: String): String? {
        if (ts.length < 8 || !ts.take(8).all { it.isDigit() }) return null
        val m = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")
        val mo = ts.substring(4, 6).toIntOrNull() ?: return null
        if (mo !in 1..12) return null
        return "${ts.substring(6, 8).toInt()} ${m[mo - 1]} ${ts.take(4)}"
    }

    /** availability JSON -> (spoken line, snapshot url or null). */
    fun result(host: String, j: JSONObject): Pair<String, String?> {
        val c = j.optJSONObject("archived_snapshots")?.optJSONObject("closest")
        if (c == null || !c.optBoolean("available", false)) return NONE to null
        val d = stamp(c.optString("timestamp")) ?: return FAIL to null
        val u = c.optString("url").replace("http://", "https://")
        if (u.isBlank()) return FAIL to null
        return "Ближайший снимок $host от $d. Открываю, сэр." to u
    }
}
