package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * 7.3: «единый разбор»: one input (pasted text, the clipboard), every entity in it found (up to 10)
 * and run through the tools that already exist, nothing new is looked up:
 *  - URL → проверка ссылки 7.1 + полный разбор 6.7 + дорки 6.8; домен → 6.7 + дорки; IP → 6.7;
 *  - номер → разбор номера 6.8 (страна, тип, оператор, признаки мошенничества), never its owner;
 *  - заголовки письма → 7.0, and the sender domains / first IP / links found in them too;
 *  - почта → only its domain (MX, SPF, DMARC), never the person.
 * The verdict «безопасно / подозрительно / опасно» and the spoken summary are templates over the data: the model is not asked.
 * Pure Kotlin + org.json + libphonenumber: JVM-tested.
 */
object AllCheck {
    const val MAX = 10
    const val NEED = "Скопируйте текст, ссылку, номер или заголовки письма и повторите, сэр. Для фото скажите «разбери фото»."
    const val NOTHING = "Не нашёл, что разбирать: ни ссылки, ни домена, ни IP, ни номера, ни заголовков письма, сэр."
    const val NET_WAIT = "ждёт «да»"
    const val NET_OFF = "пропущено: нет сети"

    data class Ent(val kind: String, val value: String, val from: String = "")
    data class Sec(val title: String, val status: String, val lines: List<String>, val level: Int = 0, val reasons: List<String> = emptyList(),
                   val openP: String = "", val openV: String = "")

    // ---------- the command ----------

    private val CMD = Regex("^(?:(?:разбери|разобрать|разберись с|проверь|проанализируй|прогони)\\s+(?:мне\\s+)?(?:это|все|вот это|все это|это все|все сразу|все подряд|буфер|буфер обмена|из буфера|текст|этот текст|это сообщение|по всем вариантам)" +
            "(?:\\s+(?:из буфера|в буфере|из буфера обмена|сразу|целиком|по всем вариантам))?|единый разбор|разбор всего|разобрать все|общий разбор|разбор буфера)$")

    fun parse(raw: String): Step? {
        var s = raw.lowercase().replace('ё', 'е').trim()
        s = s.replace(Regex("^(?:(?:джарвис|jarvis|ну|слушай|эй)[,!.\\s]+)+"), "").replace(Regex("\\s+"), " ").trim().trim(',', '!', '?', '.', ' ')
        return if (CMD.matches(s)) Step("osint", "all|") else null
    }

    // ---------- what is in the input ----------

    private val EMAIL = Regex("[A-Za-z0-9._%+\\-]+@((?:[A-Za-z0-9\\-]+\\.)+[A-Za-z]{2,24})")
    private val URL = Regex("(?i)\\b(?:https?://|www\\.)[^\\s<>\"'«»]+")
    private val IP4 = Regex("(?<![\\d.])((?:\\d{1,3}\\.){3}\\d{1,3})(?![\\d.])")
    private val DOMAIN = Regex("(?i)(?<![\\p{L}\\d@._\\-/])((?:[\\p{L}\\d](?:[\\p{L}\\d\\-]{0,61}[\\p{L}\\d])?\\.)+(?:[a-z]{2,24}|рф|рус|москва))(/[^\\s<>\"'«»]*)?(?![\\p{L}\\d_\\-])")
    private val PHONE = Regex("(?<![\\w+])(\\+?\\d[\\d\\s()\\-]{8,20}\\d)(?![\\w])")
    private val TLD = setOf("com", "net", "org", "info", "biz", "io", "app", "dev", "xyz", "top", "online", "site", "shop", "store", "live", "tech", "space",
        "website", "click", "icu", "pro", "club", "work", "rest", "kim", "loan", "support", "monster", "cyou", "link", "page", "cloud", "online", "mobi",
        "name", "tel", "travel", "wiki", "email", "news", "blog", "gov", "edu", "mil", "int", "bank", "money", "finance", "sbs", "lol", "fun", "art",
        "рф", "рус", "москва")
    private val FILE_EXT = setOf("jpg", "jpeg", "png", "gif", "pdf", "txt", "doc", "docx", "xls", "xlsx", "mp3", "mp4", "apk", "exe", "html", "htm", "json",
        "md", "py", "kt", "sh", "js", "rs", "zip", "rar", "csv", "log", "ini", "xml", "heic", "webp", "mov", "avi", "wav", "ogg")

    private fun blank(sb: StringBuilder, r: IntRange) { for (i in r) if (i < sb.length) sb.setCharAt(i, ' ') }

    private fun okTld(t: String): Boolean { val l = t.lowercase(); return l !in FILE_EXT && (l in TLD || Regex("^[a-z]{2}$").matches(l)) }

    private fun cleanUrl(u: String) = u.trimEnd('.', ',', ')', '!', '?', ';', ':', '»', '"')

    /** Every entity in the input, in the order they appear, at most [MAX]. An email becomes its domain only. */
    fun extract(text: String): List<Ent> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<Pair<Int, Ent>>()
        if (MailHdr.looksLikeHeaders(text)) {
            out.add(0 to Ent("headers", text))
            val h = MailHdr.parseHeaders(text)
            val r = MailHdr.analyze(text)
            var pos = 1
            for (name in listOf("from", "return-path", "reply-to")) {
                val v = h.firstOrNull { it.first == name }?.second ?: continue
                val d = EMAIL.find(v)?.groupValues?.get(1)?.lowercase()?.trimEnd('.') ?: continue
                out.add(pos++ to Ent("maildomain", d, "заголовки"))
            }
            if (r.originIp.isNotEmpty() && !r.originIp.contains(':')) out.add(pos++ to Ent("ip", r.originIp, "заголовки"))
            for (m in URL.findAll(text)) out.add(1000 + m.range.first to Ent("url", cleanUrl(m.value), "письмо"))
            return finish(out)
        }
        val sb = StringBuilder(text)
        for (m in URL.findAll(sb.toString())) { out.add(m.range.first to Ent("url", cleanUrl(m.value))); blank(sb, m.range) }
        for (m in EMAIL.findAll(sb.toString())) { out.add(m.range.first to Ent("maildomain", m.groupValues[1].lowercase())); blank(sb, m.range) }
        for (m in IP4.findAll(sb.toString())) {
            val ip = m.groupValues[1]
            if (ip.split('.').all { (it.toIntOrNull() ?: 999) <= 255 } && !MailHdr.isPrivate(ip)) out.add(m.range.first to Ent("ip", ip))
            blank(sb, m.range)
        }
        for (m in DOMAIN.findAll(sb.toString())) {
            val host = m.groupValues[1].trimEnd('.')
            if (!okTld(host.substringAfterLast('.')) || !Regex("\\p{L}").containsMatchIn(host.substringBeforeLast('.'))) continue
            val path = m.groupValues[2]
            out.add(m.range.first to if (path.length > 1) Ent("url", cleanUrl(host + path)) else Ent("domain", host.lowercase().removePrefix("www.")))
            blank(sb, m.range)
        }
        for (m in PHONE.findAll(sb.toString())) {
            val v = m.groupValues[1].trim()
            val d = v.filter { it.isDigit() }
            val ok = (v.startsWith("+") && d.length in 10..15) || (d.length == 11 && (d[0] == '7' || d[0] == '8'))
            if (ok) out.add(m.range.first to Ent("phone", v))
        }
        return finish(out)
    }

    private fun hostOf(e: Ent): String = when (e.kind) {
        "url" -> FullRecon.target(e.value)?.host ?: LinkCheck.hostOf(e.value) ?: e.value
        "domain", "maildomain" -> e.value.lowercase().removePrefix("www.")
        else -> e.value
    }

    private fun finish(list: List<Pair<Int, Ent>>): List<Ent> {
        val sorted = list.sortedBy { it.first }.map { it.second }
        val seen = HashSet<String>(); val res = ArrayList<Ent>()
        val urlHosts = sorted.filter { it.kind == "url" }.map { hostOf(it) }.toSet()
        val siteHosts = urlHosts + sorted.filter { it.kind == "domain" }.map { hostOf(it) }
        for (e in sorted) {
            val key = when (e.kind) { "phone" -> "p:" + e.value.filter { it.isDigit() }.let { if (it.length == 11 && it[0] == '8') "7" + it.drop(1) else it }; "url" -> "u:" + e.value.lowercase(); else -> e.kind + ":" + hostOf(e) }
            if (e.kind == "domain" && hostOf(e) in urlHosts) continue
            if (e.kind == "maildomain" && hostOf(e) in siteHosts) continue
            if (seen.add(key)) res.add(e)
            if (res.size >= MAX) break
        }
        return res
    }

    /** headers | url | domain | ip | phone | email | mixed | none */
    fun detect(text: String): String {
        val e = extract(text)
        return when {
            e.isEmpty() -> "none"
            e[0].kind == "headers" -> "headers"
            e.size == 1 -> if (e[0].kind == "maildomain") "email" else e[0].kind
            else -> "mixed"
        }
    }

    /** The existing tools for one entity. Never an owner lookup, a leak base or a people search. */
    fun plan(e: Ent): List<String> = when (e.kind) {
        "url" -> listOf("link", "full", "dorks")
        "domain" -> listOf("full", "dorks")
        "ip" -> listOf("full")
        "maildomain" -> listOf("mx")
        "phone" -> listOf("phone")
        "headers" -> listOf("mail")
        else -> emptyList()
    }

    fun needsNet(e: Ent) = plan(e).any { it == "full" || it == "mx" }

    fun kindName(k: String) = when (k) { "url" -> "Ссылка"; "domain" -> "Домен"; "ip" -> "IP"; "maildomain" -> "Почтовый домен"; "phone" -> "Номер"; "headers" -> "Заголовки письма"; else -> k }

    private val BANK = Regex("(?i)банк|полици|госуслуг|следовател|служба безопасности|фсб|мвд|сбер|тинькофф|т-банк|втб|альфа")
    fun bankContext(text: String) = BANK.containsMatchIn(text)

    // ---------- offline parts ----------

    /** Sections that need no network: link check, phone, email headers, dorks. */
    fun offline(e: Ent, bank: Boolean): List<Sec> {
        val out = ArrayList<Sec>()
        for (tool in plan(e)) when (tool) {
            "link" -> {
                val r = LinkCheck.analyze(e.value)
                if (!r.ok) continue
                val v = LinkCheck.verdict(r)
                val lvl = when (v) { "danger" -> 2; "warn" -> 1; else -> 0 }
                val head = when (v) { "danger" -> "Похоже на обман"; "warn" -> "Есть сомнения"; "weak" -> "Мелкое замечание"; else -> "Явных признаков обмана нет" }
                val l = listOf("Сайт: ${r.host}", head) + r.flags.map { "⚠ $it" } + LinkCheck.NOTE
                out.add(Sec("Ссылка: ${r.host}", "ок", l, lvl, if (lvl > 0) r.flags.take(2).map { "ссылка на ${r.host}: " + it.trimEnd('.').replaceFirstChar { c -> c.lowercase() } } else emptyList(), "link", r.url))
            }
            "phone" -> {
                val r = PhoneCheck.check(e.value, bank)
                if (!r.ok) {
                    val plus8 = r.error == PhoneCheck.PLUS8
                    out.add(Sec("Номер: ${e.value}", "ок", listOf(if (plus8) PhoneCheck.PLUS8 else "Не похоже на номер телефона: ${r.error}."), if (plus8) 2 else 0,
                        if (plus8) listOf("номер ${e.value}: формат +8 вместо +7, похоже на подмену") else emptyList(), "phone", e.value))
                    continue
                }
                val strong = r.typeCode == "premium" || (r.bank && r.regionCode.isNotEmpty() && r.regionCode != "RU")
                val lvl = when { strong -> 2; r.signs.isNotEmpty() -> 1; else -> 0 }
                val l = mutableListOf<String>()
                listOf("Страна" to r.country, "Регион" to r.region, "Тип" to r.type, "Оператор (исходный)" to r.carrier).forEach { (k, v) -> if (v.isNotEmpty()) l.add("$k: $v") }
                l.add("Формат: " + if (r.valid) "корректный" else "не по плану нумерации")
                if (r.hints.isEmpty()) l.add("По формату признаков мошенничества нет") else r.hints.forEach { l.add("⚠ $it") }
                if (r.bank) l.add(PhoneCheck.BANK_TIP)
                l.add(PhoneCheck.NOTE); l.add("Владельца номера Джарвис не ищет.")
                out.add(Sec("Номер: ${r.intl}", "ок", l, lvl, r.signs.take(2).map { "номер ${r.intl}: $it" }, "phone", r.intl))
            }
            "mail" -> {
                val r = MailHdr.analyze(e.value)
                if (!r.ok) continue
                val real = r.flags.filter { !it.startsWith("Нет результатов") }
                val lvl = when { r.dmarc == "fail" -> 2; real.isNotEmpty() -> 1; else -> 0 }
                val j = MailHdr.json(r)
                val l = mutableListOf<String>()
                if (r.from.isNotEmpty()) l.add("От: ${r.from}")
                if (r.subject.isNotEmpty()) l.add("Тема: ${r.subject}")
                l.add("SPF: ${j.optString("spf")}, DKIM: ${j.optString("dkim")}, DMARC: ${j.optString("dmarc")}")
                if (r.originIp.isNotEmpty()) l.add("Первый внешний IP: ${r.originIp}")
                l.add("Пересылок: ${r.hops.size}" + (r.totalSec?.let { ", путь занял " + MailHdr.dur(it) } ?: ""))
                r.flags.forEach { l.add("⚠ $it") }
                l.add(MailHdr.PUBLIC_NOTE)
                out.add(Sec("Заголовки письма", "ок", l, lvl, real.take(2).map { "письмо: " + it.replaceFirstChar { c -> c.lowercase() } }, "mail", ""))
            }
            "dorks" -> {
                val d = FullRecon.target(e.value)?.host?.removePrefix("www.") ?: continue
                val ds = Dorks.build(d)
                out.add(Sec("Дорки: $d", "ок", listOf(Dorks.WARN, "Запросов по домену: ${ds.size}, открываются в браузере кнопкой «Подробнее».") + ds.take(5).map { it.q }, 0, emptyList(), "dork", d))
            }
        }
        return out
    }

    // ---------- network parts: the results of the 6.7 sources, judged by rules ----------

    private fun JSONObject.s(k: String): String = optString(k).takeIf { it.isNotBlank() && it != "null" } ?: ""
    private fun JSONArray?.n(): Int = this?.length() ?: 0

    /** Level and reasons from one target's 6.7 results. [today] is yyyy-mm-dd. */
    fun netJudge(label: String, rs: List<FullRecon.Res>, mxOnly: Boolean, today: String): Pair<Int, List<String>> {
        var lvl = 0; val why = ArrayList<String>()
        val by = rs.associateBy { it.id }
        by["rdap"]?.takeIf { it.status == "ок" || it.status == "частично" }?.data?.s("created")?.let { cr ->
            val days = runCatching { java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(cr.take(10)), java.time.LocalDate.parse(today)) }.getOrNull()
            if (days != null && days in 0..60) { lvl = maxOf(lvl, 1); why.add("домен $label зарегистрирован недавно ($cr)") }
        }
        by["shodan"]?.takeIf { it.status == "ок" }?.data?.optJSONArray("vulns")?.n()?.let { if (it > 0) { lvl = maxOf(lvl, 1); why.add("у $label известных уязвимостей: $it") } }
        if (mxOnly) by["dns"]?.takeIf { it.status == "ок" }?.data?.let { d ->
            val m = FullRecon.mail(listOfStr(d.optJSONArray("TXT")), listOfStr(d.optJSONArray("DMARC")), d.optJSONArray("MX").n() > 0)
            if (d.optJSONArray("MX").n() == 0) { lvl = maxOf(lvl, 1); why.add("у почтового домена $label нет MX: обычная почта так не работает") }
            else if (m.spf == null && m.dmarc == null) { lvl = maxOf(lvl, 1); why.add("у $label нет SPF и DMARC: адрес легко подделать") }
        }
        return lvl to why
    }

    private fun listOfStr(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }

    /** One section for one target's sources. */
    fun netSection(label: String, rs: List<FullRecon.Res>, mxOnly: Boolean, today: String, openP: String): Sec {
        val l = ArrayList<String>()
        for (r in rs) { l.add("▸ ${r.title} — ${r.status}"); FullRecon.lines(r).forEach { l.add("   $it") } }
        val (lvl, why) = netJudge(label, rs, mxOnly, today)
        val st = if (rs.any { it.status == "ок" || it.status == "частично" }) "ок" else "нет ответа"
        return Sec((if (mxOnly) "Почтовый домен: " else "Открытые источники: ") + label, st, l, lvl, why, openP, if (openP.isEmpty()) "" else label)
    }

    fun pendingSection(label: String, mxOnly: Boolean, why: String) =
        Sec((if (mxOnly) "Почтовый домен: " else "Открытые источники: ") + label, why,
            listOf(if (why == NET_OFF) "Нет сети: сетевая часть пропущена, офлайн-проверки выше выполнены." else "Скажите «да», чтобы проверить по открытым источникам."))

    // ---------- the verdict and the summary ----------

    fun verdictName(lvl: Int) = when (lvl) { 2 -> "опасно"; 1 -> "подозрительно"; else -> "безопасно" }

    fun reasons(secs: List<Sec>): List<String> =
        secs.flatMap { s -> s.reasons.map { s.level to it } }.sortedByDescending { it.first }.map { it.second }.distinct()

    fun level(secs: List<Sec>) = secs.maxOfOrNull { it.level } ?: 0

    /** 2–3 findings for the voice, built from the data. */
    fun speech(ents: List<Ent>, secs: List<Sec>, sir: Boolean = true): String {
        val lvl = level(secs); val why = reasons(secs)
        val skipped = secs.count { it.status == NET_OFF }
        val waiting = secs.count { it.status == NET_WAIT }
        val tail = (if (skipped > 0) " Сетевые проверки пропущены: нет сети." else "") + (if (waiting > 0) " Открытые источники ещё не проверены." else "") +
            " Подробности на экране" + (if (sir) ", сэр." else ".")
        val n = ents.size
        val what = "Разобрал объектов: $n."
        return if (lvl == 0) "Итог: безопасно, явных признаков угрозы нет, но это не гарантия. $what$tail"
        else "Итог: ${verdictName(lvl)}. " + why.take(2).joinToString("; ").replaceFirstChar { it.uppercase() } + ". $what$tail"
    }

    fun report(ents: List<Ent>, secs: List<Sec>, said: String, whenText: String): JSONObject {
        val all = ArrayList<Sec>()
        all.add(Sec("Что найдено", "ок", ents.map { e -> kindName(e.kind) + ": " + (if (e.kind == "headers") "${e.value.lines().size} строк" else e.value) +
            (if (e.from.isNotEmpty()) " (из ${e.from})" else "") + " → " + plan(e).joinToString(", ") { toolName(it) } }))
        all.addAll(secs)
        val a = JSONArray()
        for (s in all) {
            val o = JSONObject().put("title", s.title).put("status", s.status).put("lines", JSONArray(s.lines)).put("level", s.level)
            if (s.openP.isNotEmpty()) o.put("open", JSONObject().put("p", s.openP).put("v", s.openV))
            a.put(o)
        }
        val lvl = level(secs)
        val target = ents.firstOrNull { it.kind != "headers" }?.value ?: if (ents.any { it.kind == "headers" }) "письмо" else "текст"
        return JSONObject().put("kind", "all").put("title", "Единый разбор").put("target", target).put("when", whenText)
            .put("verdict", verdictName(lvl)).put("level", lvl).put("reasons", JSONArray(reasons(secs)))
            .put("summary", said)
            .put("ok", secs.count { it.status == "ок" }).put("total", secs.size).put("sections", a)
    }

    fun toolName(t: String) = when (t) { "link" -> "проверка ссылки"; "full" -> "полный разбор"; "dorks" -> "дорки"; "mx" -> "MX/SPF/DMARC"; "phone" -> "разбор номера"; "mail" -> "разбор заголовков"; else -> t }
}
