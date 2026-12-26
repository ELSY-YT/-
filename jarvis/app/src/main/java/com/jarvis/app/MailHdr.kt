package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 7.0: email header analysis, fully offline: the user pastes headers (or copies them), nothing is sent anywhere.
 * SPF/DKIM/DMARC verdicts, sender IP, the hop chain with delays, mismatches From / Return-Path / Reply-To.
 * No lookups of people, no network.
 */
object MailHdr {
    const val NEED = "Скопируйте заголовки письма («Показать оригинал» в почте) и повторите, сэр."
    val PUBLIC_NOTE = "Разбор только по тексту заголовков, без запросов в сеть. Заголовки легко подделать, кроме верхних Received вашего почтового сервера."

    data class Hop(val by: String, val from: String, val ip: String, val time: Long?, val delaySec: Long?)
    data class Res(
        val ok: Boolean, val from: String = "", val fromDomain: String = "", val subject: String = "",
        val spf: String = "", val dkim: String = "", val dmarc: String = "",
        val originIp: String = "", val hops: List<Hop> = emptyList(), val flags: List<String> = emptyList(), val totalSec: Long? = null,
    )

    fun looksLikeHeaders(t: String): Boolean {
        val l = t.lowercase()
        return Regex("(?m)^(received|from|authentication-results|return-path|message-id|dkim-signature|received-spf):").findAll(l).count() >= 2
    }

    /** Unfolds continuation lines and returns (lowercase name -> values in order). */
    fun parseHeaders(raw: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var name = ""; val sb = StringBuilder()
        fun flush() { if (name.isNotEmpty()) out.add(name to sb.toString().replace(Regex("\\s+"), " ").trim()); name = ""; sb.setLength(0) }
        for (line in raw.replace("\r", "").lines()) {
            if (line.isBlank()) { if (name.isNotEmpty() || out.isNotEmpty()) { flush(); if (out.size > 3) break } ; continue }
            if ((line.startsWith(" ") || line.startsWith("\t")) && name.isNotEmpty()) { sb.append(' ').append(line.trim()); continue }
            val m = Regex("^([A-Za-z][A-Za-z0-9\\-]*):\\s?(.*)$").find(line)
            if (m != null) { flush(); name = m.groupValues[1].lowercase(); sb.append(m.groupValues[2]) }
        }
        flush()
        return out
    }

    private val IP4 = Regex("(?<![\\d.])((?:\\d{1,3}\\.){3}\\d{1,3})(?![\\d.])")
    private val IP6 = Regex("(?i)(?<![0-9a-f:])((?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4})(?![0-9a-f:])")

    fun isPrivate(ip: String): Boolean {
        if (ip.contains(':')) { val l = ip.lowercase(); return l == "::1" || l.startsWith("fe80") || l.startsWith("fc") || l.startsWith("fd") }
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || p.any { it !in 0..255 }) return true
        return p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) || (p[0] == 169 && p[1] == 254) || (p[0] == 100 && p[1] in 64..127)
    }

    private fun ips(s: String): List<String> {
        val a = (IP4.findAll(s).map { it.groupValues[1] } + IP6.findAll(s).map { it.groupValues[1] }.filter { "::" in it || it.count { c -> c == ':' } == 7 }).toList()
        return a.filter { !isPrivate(it) }
    }

    private fun domainOf(addr: String): String {
        val m = Regex("@([A-Za-z0-9.\\-]+)").find(addr) ?: return ""
        return m.groupValues[1].lowercase().trimEnd('.')
    }

    private fun parseDate(s: String): Long? {
        val t = s.trim().replace(Regex("\\s*\\(.*?\\)\\s*$"), "").trim()
        return runCatching { ZonedDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(t).toEpochSecond() }.getOrNull()
    }

    private fun verdict(s: String, key: String): String {
        val m = Regex("(?i)\\b$key\\s*=\\s*([a-z]+)").find(s) ?: return ""
        return m.groupValues[1].lowercase()
    }

    fun analyze(raw: String): Res {
        val h = parseHeaders(raw)
        if (h.size < 2) return Res(false)
        fun first(n: String) = h.firstOrNull { it.first == n }?.second ?: ""
        val from = first("from"); val fromDom = domainOf(from)
        val rp = first("return-path"); val rpDom = domainOf(rp)
        val reply = first("reply-to"); val replyDom = domainOf(reply)
        val auth = h.filter { it.first == "authentication-results" }.joinToString(" ; ") { it.second }
        val rspf = h.filter { it.first == "received-spf" }.joinToString(" ") { it.second }
        var spf = verdict(auth, "spf"); if (spf.isEmpty()) spf = Regex("(?i)^\\s*([a-z]+)").find(rspf)?.groupValues?.get(1)?.lowercase() ?: ""
        val dkim = verdict(auth, "dkim"); val dmarc = verdict(auth, "dmarc")

        // Received headers go newest first; the origin is the last one
        val rec = h.filter { it.first == "received" }.map { it.second }
        val hops = ArrayList<Hop>()
        val chron = rec.reversed()
        var prev: Long? = null
        for (r in chron) {
            val by = Regex("(?i)\\bby\\s+([^\\s;()]+)").find(r)?.groupValues?.get(1) ?: ""
            val fr = Regex("(?i)\\bfrom\\s+([^\\s;()]+)").find(r)?.groupValues?.get(1) ?: ""
            val ip = ips(r.substringBefore(" by ").substringBefore(';')).firstOrNull() ?: ""
            val t = parseDate(r.substringAfterLast(';', ""))
            hops.add(Hop(by, fr, ip, t, if (t != null && prev != null) t - prev else null))
            if (t != null) prev = t
        }
        val originIp = (first("x-originating-ip").let { ips(it).firstOrNull() }) ?: hops.firstOrNull { it.ip.isNotEmpty() }?.ip ?: ""
        val times = hops.mapNotNull { it.time }
        val total = if (times.size >= 2) times.last() - times.first() else null

        val flags = ArrayList<String>()
        if (spf == "fail" || spf == "softfail") flags.add("SPF не пройден: сервер не числится отправителем домена")
        if (dkim == "fail") flags.add("DKIM не пройден: подпись письма не сходится")
        if (dmarc == "fail") flags.add("DMARC не пройден: письмо выдаёт себя за домен отправителя")
        if (auth.isEmpty() && rspf.isEmpty()) flags.add("Нет результатов проверки (Authentication-Results): заголовки неполные или проверок не было")
        if (fromDom.isNotEmpty() && rpDom.isNotEmpty() && !sameOrg(fromDom, rpDom)) flags.add("Адрес «От» ($fromDom) и обратный адрес ($rpDom) разные")
        if (fromDom.isNotEmpty() && replyDom.isNotEmpty() && !sameOrg(fromDom, replyDom)) flags.add("Ответ уйдёт на другой домен ($replyDom), не на $fromDom")
        val slow = hops.filter { (it.delaySec ?: 0) > 3600 }
        if (slow.isNotEmpty()) flags.add("Задержка на пересылке больше часа (${slow.size} шаг.)")
        if (hops.any { (it.delaySec ?: 0) < -300 }) flags.add("Время в цепочке идёт назад: часы на сервере сбиты или заголовки подделаны")
        return Res(true, from, fromDom, first("subject"), spf, dkim, dmarc, originIp, hops, flags, total)
    }

    private fun sameOrg(a: String, b: String): Boolean {
        fun base(d: String): String { val p = d.split('.'); return if (p.size >= 2) p.takeLast(2).joinToString(".") else d }
        return a == b || base(a) == base(b)
    }

    private fun ru(v: String) = when (v) { "pass" -> "пройден"; "fail" -> "не пройден"; "softfail" -> "под вопросом"; "neutral" -> "нейтрально"; "none" -> "нет записи"; "" -> "нет данных"; else -> v }

    fun dur(sec: Long): String = when {
        sec < 0 -> "−" + dur(-sec)
        sec < 90 -> "$sec с"
        sec < 5400 -> "${(sec + 30) / 60} мин"
        sec < 172800 -> "${(sec + 1800) / 3600} ч"
        else -> "${sec / 86400} дн"
    }

    fun speech(r: Res): String {
        if (!r.ok) return NEED
        val head = "SPF ${ru(r.spf)}, DKIM ${ru(r.dkim)}, DMARC ${ru(r.dmarc)}"
        val ip = if (r.originIp.isNotEmpty()) " Первый внешний адрес ${r.originIp}." else ""
        val bad = r.flags.firstOrNull { !it.startsWith("Нет результатов") }
        val tail = if (bad != null) " Внимание: $bad." else if (r.spf == "pass" && r.dkim == "pass") " Явных признаков подделки нет." else ""
        return "$head.$ip$tail Подробности на экране, сэр."
    }

    fun json(r: Res): JSONObject {
        val o = JSONObject().put("ok", r.ok)
        if (!r.ok) return o.put("error", NEED)
        o.put("from", r.from).put("subject", r.subject).put("spf", ru(r.spf)).put("dkim", ru(r.dkim)).put("dmarc", ru(r.dmarc))
            .put("spfRaw", r.spf).put("dkimRaw", r.dkim).put("dmarcRaw", r.dmarc)
            .put("originIp", r.originIp).put("total", r.totalSec?.let { dur(it) } ?: "").put("note", PUBLIC_NOTE)
        o.put("flags", JSONArray(r.flags))
        val a = JSONArray()
        r.hops.forEachIndexed { i, hp ->
            a.put(JSONObject().put("n", i + 1).put("from", hp.from).put("by", hp.by).put("ip", hp.ip).put("delay", hp.delaySec?.let { dur(it) } ?: ""))
        }
        return o.put("hops", a)
    }

    private val CMD = Regex("^(?:(?:разбери|разбор|проверь|проанализируй|анализ|изучи|посмотри|глянь)\\s+(?:мне\\s+)?(?:эти\\s+|этот\\s+|это\\s+|мои\\s+)?(?:заголовк\\p{L}*|шапк\\p{L}*)(?:\\s+(?:письма|почты|емейла|email|мейла|e-mail|сообщения))?|" +
        "(?:разбери|проверь|проанализируй|разбор|анализ)\\s+(?:это\\s+|подозрительное\\s+)?(?:письмо|емейл|имейл|email)(?:\\s+по заголовкам)?|" +
        "(?:проверь|разбери)\\s+(?:spf|dkim|dmarc)(?:\\s+(?:письма|в письме))?|" +
        "(?:настоящее|подлинное|поддельное|фишинговое)\\s+ли\\s+(?:это\\s+)?письмо|откуда\\s+(?:это\\s+)?письмо|это\\s+фишинг|заголовки\\s+письма)$")

    fun parse(raw: String): Step? {
        var s = raw.lowercase().replace('ё', 'е').trim()
        s = s.replace(Regex("^(?:(?:джарвис|jarvis|ну|слушай|эй)[,!.\\s]+)+"), "").replace(Regex("\\s+"), " ").trim().trim(',', '!', '?', '.', ' ')
        return if (CMD.matches(s)) Step("osint", "mail|") else null
    }
}
