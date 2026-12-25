package com.jarvis.app

/** 6.4: «новости», «что нового в мире», «последние 3 новости». Plain Kotlin (JVM-tested); online part is public RSS, no key. */
object News {
    val FEEDS = listOf("https://lenta.ru/rss/news", "https://tass.ru/rss/v2.xml")
    private val R = Regex("^(?:(?:джарвис )?(?:скажи |расскажи |прочитай |озвучь |покажи |дай )?(?:мне )?)?(?:(?:последние|свежие|главные|утренние) )?(?:(\\d{1,2}) )?(?:(?:последние|свежие|главные) )?новост[иь](?: (?:дня|сегодня|в мире|в стране|за сегодня))?$|^что (?:нового|новенького|происходит) (?:в мире|в стране|сегодня)$|^что (?:сегодня )?в мире (?:происходит|творится)$")

    /** v = number of headlines (1..8), or null when it is not a news request. «что нового в телеграме» is not matched (notifications, 5.3). */
    fun parse(t: String): String? {
        val m = R.find(t.trim()) ?: return null
        val n = m.groupValues.getOrNull(1)?.toIntOrNull() ?: 5
        return n.coerceIn(1, 8).toString()
    }

    private fun clean(s: String): String = s.replace(Regex("<!\\[CDATA\\[|\\]\\]>"), "").replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ").trim()

    /** Item titles of an RSS document, newest first as in the feed. */
    fun titles(xml: String, n: Int): List<String> =
        Regex("<item\\b[^>]*>(.*?)</item>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .mapNotNull { Regex("<title\\b[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(it.groupValues[1])?.groupValues?.get(1) }
            .map { clean(it) }.filter { it.length > 8 }.distinct().take(n).toList()

    fun say(items: List<String>, stale: String = ""): String {
        if (items.isEmpty()) return "Новостей сейчас нет, сэр."
        val head = if (stale.isEmpty()) "Главное, сэр." else "Интернета нет, сэр. Последние новости, что я запомнил $stale."
        return head + " " + items.mapIndexed { i, s -> (i + 1).toString() + ". " + s.trimEnd('.') + "." }.joinToString(" ")
    }
}
