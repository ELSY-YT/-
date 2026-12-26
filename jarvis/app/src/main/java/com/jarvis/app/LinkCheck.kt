package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * 7.1: link check, fully offline: looks only at the text of the URL (nothing is opened, no network).
 * Shortener, IP instead of a name, punycode / mixed alphabets, «@» in the address, odd zones, foreign brand in the name.
 * Only a lead: the answer is never «safe», only «no obvious signs».
 */
object LinkCheck {
    const val NEED = "Скопируйте ссылку или назовите её и повторите, сэр."
    const val NOTE = "Разбор только по тексту ссылки, без перехода по ней. Отсутствие признаков не гарантирует безопасность."

    data class Res(val ok: Boolean, val url: String = "", val host: String = "", val flags: List<String> = emptyList(), val score: Int = 0)

    private val SHORT = setOf("bit.ly", "t.co", "tinyurl.com", "goo.gl", "is.gd", "cutt.ly", "clck.ru", "vk.cc", "ow.ly", "rebrand.ly", "shorturl.at", "tiny.cc", "u.to", "qr.net", "buff.ly")
    private val BAD_TLD = setOf("zip", "mov", "top", "xyz", "click", "icu", "tk", "gq", "ml", "cf", "ga", "work", "rest", "country", "kim", "loan", "support", "monster", "cyou")
    private val BRAND_DOMAINS = mapOf(
        "sberbank" to listOf("sberbank.ru", "sber.ru"), "sber" to listOf("sberbank.ru", "sber.ru"), "tinkoff" to listOf("tinkoff.ru", "tbank.ru"),
        "vtb" to listOf("vtb.ru"), "alfabank" to listOf("alfabank.ru"), "gosuslugi" to listOf("gosuslugi.ru"), "paypal" to listOf("paypal.com"),
        "apple" to listOf("apple.com", "icloud.com"), "google" to listOf("google.com", "google.ru", "goo.gl", "gmail.com"), "microsoft" to listOf("microsoft.com", "live.com"),
        "amazon" to listOf("amazon.com"), "netflix" to listOf("netflix.com"), "telegram" to listOf("telegram.org", "t.me"), "whatsapp" to listOf("whatsapp.com"),
        "instagram" to listOf("instagram.com"), "facebook" to listOf("facebook.com"), "yandex" to listOf("yandex.ru", "yandex.com", "ya.ru"),
        "avito" to listOf("avito.ru"), "ozon" to listOf("ozon.ru"), "wildberries" to listOf("wildberries.ru"), "cdek" to listOf("cdek.ru"), "pochta" to listOf("pochta.ru"),
    )
    private val LURE = Regex("login|signin|sign-in|verify|confirm|secure|account|update|bonus|prize|gift|wallet|auth")

    private val URL = Regex("(?i)\\b(?:https?://|www\\.)[^\\s<>\"']+|[^\\s<>\"'@/]*[a-z0-9][a-z0-9\\-]*(?:\\.[a-z0-9\\-]+)*\\.[a-z]{2,24}(?:/[^\\s<>\"']*)?")

    fun extract(raw: String): String? {
        val m = URL.find(raw.replace(" точка ", ".").replace(" слэш ", "/")) ?: return null
        return m.value.trimEnd('.', ',', ')', '!', '?').takeIf { it.isNotBlank() }
    }

    fun hostOf(url: String): String? {
        val u = if (Regex("(?i)^[a-z][a-z0-9+.\\-]*://").containsMatchIn(url)) url else "http://$url"
        val h = Regex("(?i)^[a-z][a-z0-9+.\\-]*://(?:[^/?#]*@)?(\\[[0-9a-f:]+\\]|[^/:?#]+)").find(u)?.groupValues?.get(1)
        return h?.lowercase()?.trimEnd('.')?.takeIf { it.contains('.') || it.startsWith("[") }
    }

    private fun base(h: String): String { val p = h.split('.'); return if (p.size >= 3 && p[p.size - 2].length <= 3 && p.last().length == 2) p.takeLast(3).joinToString(".") else p.takeLast(2).joinToString(".") }

    fun analyze(raw: String): Res {
        val url = extract(raw) ?: return Res(false)
        val host = hostOf(url) ?: return Res(false)
        val f = ArrayList<String>(); var score = 0
        fun add(s: String, w: Int) { f.add(s); score += w }
        val lower = url.lowercase()
        val authority = Regex("(?i)^(?:[a-z][a-z0-9+.\\-]*://)?([^/?#]*)").find(url)?.groupValues?.get(1).orEmpty()
        val b = base(host)
        if (authority.contains('@')) add("В адресе есть «@»: настоящий сайт идёт после него, а то, что до него, лишь маскировка.", 3)
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host) || host.startsWith("[")) add("Вместо названия сайта указан IP-адрес.", 3)
        if (lower.startsWith("http://")) add("Нет шифрования (http, а не https).", 1)
        if (b in SHORT || host in SHORT) add("Сокращённая ссылка: настоящий адрес скрыт.", 2)
        if (host.split('.').any { it.startsWith("xn--") }) add("Адрес в кодировке punycode: возможна подмена букв похожими.", 3)
        else if (Regex("[^\\x00-\\x7F]").containsMatchIn(host) && Regex("[a-z]").containsMatchIn(host)) add("В названии смешаны латиница и другие алфавиты.", 3)
        val tld = host.substringAfterLast('.')
        if (tld in BAD_TLD) add("Зона .$tld часто встречается в мошеннических сайтах.", 1)
        val labels = host.split('.')
        if (labels.size >= 5) add("Очень много уровней в названии (${labels.size}): настоящий сайт — последние два.", 2)
        if (host.count { it == '-' } >= 3) add("Много дефисов в названии сайта.", 1)
        val low = host.replace("0", "o").replace("1", "l")
        for ((br, doms) in BRAND_DOMAINS) {
            if (br in low) {
                val ok = doms.any { b == it || host.endsWith(".$it") }
                if (!ok) { add("В названии есть «$br», но сайт принадлежит не ему: настоящий адрес — $b.", 3); break }
            }
        }
        if (Regex("%[0-9a-f]{2}").findAll(lower).count() >= 4) add("В ссылке много закодированных символов.", 1)
        val path = lower.substringAfter(host, "").substringBefore('#')
        if (f.isNotEmpty() && LURE.containsMatchIn(path)) add("В пути ссылки слова вроде вход, подтверждение или бонус.", 1)
        return Res(true, url, host, f, score)
    }

    fun verdict(r: Res) = when { r.score >= 4 -> "danger"; r.score >= 2 -> "warn"; r.score >= 1 -> "weak"; else -> "ok" }

    fun speech(r: Res): String {
        if (!r.ok) return NEED
        val head = when (verdict(r)) {
            "danger" -> "Осторожно, сэр: ссылка на ${r.host} выглядит опасной."
            "warn" -> "Ссылка на ${r.host} вызывает вопросы."
            "weak" -> "Ссылка на ${r.host}: есть мелкое замечание."
            else -> "Явных признаков обмана в ссылке на ${r.host} нет, но это не гарантия."
        }
        val first = r.flags.firstOrNull()?.let { " $it" }.orEmpty()
        return "$head$first Подробности на экране."
    }

    fun json(r: Res): JSONObject {
        val o = JSONObject().put("ok", r.ok)
        if (!r.ok) return o.put("error", NEED)
        val scan = "https://urlscan.io/search/#" + URLEncoder.encode("domain:" + r.host, "UTF-8").replace("+", "%20")
        return o.put("url", r.url).put("host", r.host).put("verdict", verdict(r)).put("flags", JSONArray(r.flags)).put("note", NOTE)
            .put("archive", "https://web.archive.org/web/*/" + r.host).put("urlscan", scan)
    }

    private val CMD = Regex("^(?:(?:проверь|проанализируй|разбери|изучи|глянь|посмотри|оцени)\\s+(?:мне\\s+)?(?:эту\\s+|вот эту\\s+|подозрительную\\s+|мою\\s+)?(?:ссылк\\p{L}*|линк\\p{L}*)(?:\\s+(?:из буфера|в буфере|из буфера обмена|на фишинг))?|" +
        "(?:безопасна|опасна|настоящая|поддельная|мошенническая|фишинговая)\\s+ли\\s+(?:эта\\s+)?(?:ссылка|линк)(?:\\s+из буфера)?|" +
        "эта\\s+ссылка\\s+(?:безопасна|опасна|мошенническая|фишинговая)|(?:это\\s+)?фишинговая\\s+ссылка)$")
    private val CMD_URL = Regex("^(?:проверь|проанализируй|разбери)\\s+(?:ссылку|линк)\\s+(.+)$")

    fun parse(raw: String): Step? {
        var s = raw.lowercase().replace('ё', 'е').trim()
        s = s.replace(Regex("^(?:(?:джарвис|jarvis|ну|слушай|эй)[,!.\\s]+)+"), "").replace(Regex("\\s+"), " ").trim().trim(',', '!', '?', '.', ' ')
        if (CMD.matches(s)) return Step("osint", "link|")
        CMD_URL.find(s)?.let { m -> val u = extract(m.groupValues[1]); if (u != null && hostOf(u) != null) return Step("osint", "link|$u") }
        return null
    }
}
