package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.IDN
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 6.7: «полный разбор»: a domain, an IP or a site address through public passive sources, one after another
 * (4 at a time, 8 s each), and «проверь меня» on the user's OWN email and nick saved in Settings.
 * Infrastructure only: no people, no leaked databases, no scanning. Plain Kotlin + org.json: the pure parts are JVM-tested.
 */
object FullRecon {
    const val ASK = "Проверяю только открытые источники. Продолжить?"
    const val NOT_INFRA = "Полный разбор делаю только по домену, IP или адресу сайта, сэр. Людей не ищу."
    const val ME_ONLY = "Проверяю только почту и ник, которые вы сохранили в Настройках как свои, сэр. Чужие не проверяю."
    const val PARALLEL = 4
    const val TIMEOUT_MS = 8_000L

    // ---------- commands ----------

    private val FULL = Regex("^(?:(?:сделай|проведи|запусти|дай|покажи)\\s+)?(полн(?:ый|ая|ую|ое)\\s+(?:разбор|прогон|проверк[ау]|разведк[ау]|анализ|отч[её]т)|проверь\\s+сайт|разбор|разбери)" +
            "(?:\\s+(?:по|для))?(\\s+(?:домена|домен|сайта|сайт|айпи|ай\\s+пи|ip|адреса|адрес|url|урл|хоста|хост))?\\s+(.+)$")
    private val ME = Regex("^(?:проверь|проверка|просканируй)\\s+(?:меня|себя)$|^самопроверка$|^проверь\\s+мои\\s+данные$")
    private val ME_ARG = Regex("^(?:проверь|проверка)\\s+(?:меня|себя)\\s+\\S+")
    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val HOST = Regex("^(?:[\\p{L}0-9](?:[\\p{L}0-9-]{0,61}[\\p{L}0-9])?\\.)+[\\p{L}]{2,63}$")

    /** "me" | "meonly" | "notinfra" | a target (domain, IP or URL) | null when the phrase is not ours. */
    fun parse(raw: String): String? {
        var s = raw.lowercase().replace('ё', 'е').trim().trim(',', '!', '?', ' ')
        s = s.replace(Regex("^(?:(?:джарвис|jarvis|ну|слушай|эй)[,\\s]+)+"), "")
        s = s.replace(Regex("\\s+точка\\s+"), ".").replace(Regex("\\s+собака\\s+"), "@").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        if (ME.matches(s)) return "me"
        if (ME_ARG.containsMatchIn(s)) return "meonly"
        val m = FULL.find(s) ?: return null
        val t = m.groupValues[3].trim().trim(',', ';', '«', '»', '"', ' ').trimEnd('.')
        target(t)?.let { return it.raw }
        // «разбор полётов» is not ours; «полный разбор Иван Петров» is, and gets a polite no
        val bare = m.groupValues[1].startsWith("разб") && m.groupValues[2].isBlank()
        return if (bare) null else "notinfra"
    }

    data class Target(val kind: String, val raw: String, val host: String, val apex: String, val url: String)

    /** Domain, IP or URL; an email, a phone or a name is not a target. */
    fun target(s0: String): Target? {
        val s = s0.trim()
        if (s.isEmpty() || '@' in s || ' ' in s) return null
        IPV4.matchEntire(s)?.let { m ->
            if (m.groupValues.drop(1).all { (it.toIntOrNull() ?: 999) <= 255 }) return Target("ip", s, s, s, "")
            return null
        }
        val isUrl = s.startsWith("http://") || s.startsWith("https://") || '/' in s
        val host0 = s.removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':').trimEnd('.')
        if (!HOST.matches(host0)) return null
        val host = runCatching { IDN.toASCII(host0) }.getOrNull()?.lowercase()?.let { if (isUrl) it else it.removePrefix("www.") } ?: return null
        val url = if (isUrl) (if (s.startsWith("http")) s else "https://$s") else "https://$host/"
        return Target(if (isUrl) "url" else "domain", if (isUrl) s else host, host, apex(host), url)
    }

    private val SLD2 = setOf("co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp", "com.br", "com.cn",
        "com.tr", "co.in", "co.za", "com.ua", "in.ua", "kiev.ua", "com.ru", "net.ru", "org.ru", "msk.ru", "spb.ru", "pp.ru", "com.kz", "co.il",
        "co.nz", "com.mx", "com.ar", "com.pl", "com.by", "co.kr", "com.sg", "com.hk", "com.tw")

    /** The registrable domain: sub.example.co.uk -> example.co.uk. */
    fun apex(host: String): String {
        val l = host.trimEnd('.').removePrefix("www.").split('.')
        if (l.size <= 2) return l.joinToString(".")
        val last2 = l.takeLast(2).joinToString(".")
        return if (last2 in SLD2) l.takeLast(3).joinToString(".") else last2
    }

    /** Null when the self-check may run, else what to say. Only the user's own data saved in Settings counts. */
    fun meRefusal(email: String, nick: String): String? {
        val e = email.trim(); val n = nick.trim()
        if (e.isEmpty() && n.isEmpty()) return "Сначала сохраните свою почту и ник в Настройках: «Моя почта» и «Мой ник», сэр. Проверяю только свои данные."
        if (e.isNotEmpty() && !validEmail(e)) return "Почта в Настройках записана с ошибкой, сэр. Поправьте «Моя почта»."
        if (n.isNotEmpty() && !validNick(n)) return "Ник в Настройках записан с ошибкой, сэр: только латиница, цифры, точка, дефис и подчёркивание."
        return null
    }

    fun validEmail(e: String) = Regex("^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$").matches(e.trim())
    fun validNick(n: String) = Regex("^[A-Za-z0-9_.-]{2,39}$").matches(n.trim())

    // ---------- pure parsers (tested) ----------

    data class Mail(val spf: String?, val spfAll: String?, val dmarc: String?, val policy: String?, val issues: List<String>, val notes: List<String>)

    /** SPF and DMARC from TXT records of the domain and of _dmarc.domain. */
    fun mail(txt: List<String>, dmarcTxt: List<String>, hasMx: Boolean): Mail {
        val issues = mutableListOf<String>(); val notes = mutableListOf<String>()
        val spfs = txt.map { it.trim() }.filter { it.lowercase().startsWith("v=spf1") }
        val spf = spfs.firstOrNull()
        var all: String? = null
        if (spf == null) issues.add("нет SPF")
        else {
            if (spfs.size > 1) issues.add("несколько SPF-записей (ошибка)")
            val terms = spf.split(Regex("\\s+")).drop(1)
            all = terms.firstOrNull { it.lowercase().trimStart('+', '-', '~', '?') == "all" }?.lowercase()
            when (all) {
                "-all" -> notes.add("SPF строгий (-all)")
                "~all" -> notes.add("SPF мягкий (~all)")
                "?all" -> issues.add("SPF нейтральный (?all), не защищает")
                "+all", "all" -> issues.add("SPF разрешает всем (+all)")
                null -> if (terms.none { it.lowercase().startsWith("redirect=") }) issues.add("в SPF нет all")
            }
            val lookups = terms.count { t -> val x = t.lowercase().trimStart('+', '-', '~', '?'); x.startsWith("include:") || x == "a" || x.startsWith("a:") || x.startsWith("a/") || x == "mx" || x.startsWith("mx:") || x.startsWith("mx/") || x.startsWith("ptr") || x.startsWith("exists:") || x.startsWith("redirect=") }
            if (lookups > 10) issues.add("в SPF больше 10 DNS-поисков ($lookups)")
        }
        val dm = dmarcTxt.map { it.trim() }.firstOrNull { it.uppercase().startsWith("V=DMARC1") }
        var policy: String? = null
        if (dm == null) issues.add("нет DMARC")
        else {
            val tags = dm.split(';').map { it.trim() }.filter { '=' in it }.associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }
            policy = tags["p"]?.lowercase()
            when (policy) {
                "reject" -> notes.add("DMARC отклоняет подделки (p=reject)")
                "quarantine" -> notes.add("DMARC в карантин (p=quarantine)")
                "none" -> issues.add("DMARC только наблюдает (p=none)")
                else -> issues.add("в DMARC нет политики p")
            }
            tags["pct"]?.toIntOrNull()?.let { if (it < 100) notes.add("DMARC на $it% писем") }
            if (tags.containsKey("rua")) notes.add("отчёты DMARC включены")
        }
        if (!hasMx && spf != null && all == "-all") notes.add("почту не принимает, отправку запрещает")
        return Mail(spf, all, dm, policy, issues, notes)
    }

    /** crt.sh JSON -> distinct names under the domain (wildcards folded), sorted, at most [limit]; second = how many in total. */
    fun crtNames(json: String, apex: String, limit: Int = 50): Pair<List<String>, Int> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList<String>() to 0
        val a = apex.lowercase().trimEnd('.')
        val set = sortedSetOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            for (field in listOf("name_value", "common_name")) {
                o.optString(field).split('\n').forEach { n0 ->
                    val n = n0.trim().lowercase().removePrefix("*.").trimEnd('.')
                    if (n.isNotEmpty() && ' ' !in n && '@' !in n && (n == a || n.endsWith(".$a"))) set.add(n)
                }
            }
        }
        return set.take(limit) to set.size
    }

    /** Security headers and the technology a server tells about itself. headers: lowercased names. */
    fun headerFacts(h: Map<String, String>, https: Boolean): Pair<List<String>, List<String>> {
        val facts = mutableListOf<String>(); val issues = mutableListOf<String>()
        h["server"]?.takeIf { it.isNotBlank() }?.let { facts.add("сервер: $it") }
        val tech = linkedSetOf<String>()
        h["x-powered-by"]?.takeIf { it.isNotBlank() }?.let { tech.add(it) }
        h["x-generator"]?.takeIf { it.isNotBlank() }?.let { tech.add(it) }
        h["x-aspnet-version"]?.let { tech.add("ASP.NET $it") }
        val cookie = h["set-cookie"].orEmpty().lowercase()
        if ("phpsessid" in cookie) tech.add("PHP"); if ("jsessionid" in cookie) tech.add("Java")
        if ("laravel_session" in cookie) tech.add("Laravel"); if ("wordpress" in cookie || "wp-" in cookie) tech.add("WordPress")
        if ("asp.net_sessionid" in cookie) tech.add("ASP.NET"); if ("bitrix" in cookie) tech.add("1С-Битрикс")
        if (h.containsKey("cf-ray")) tech.add("Cloudflare"); if (h.containsKey("x-vercel-id")) tech.add("Vercel")
        if (h.containsKey("x-amz-cf-id")) tech.add("Amazon CloudFront"); if (h.containsKey("x-served-by") && "cache" in h["x-served-by"].orEmpty()) tech.add("Fastly")
        h["generator"]?.let { tech.add(it) }
        if (tech.isNotEmpty()) facts.add("технологии: " + tech.joinToString(", "))
        val csp = h["content-security-policy"]
        if (https) { if (h["strict-transport-security"].isNullOrBlank()) issues.add("нет HSTS") else facts.add("HSTS есть") }
        if (csp.isNullOrBlank()) issues.add("нет CSP") else facts.add("CSP есть")
        if (h["x-frame-options"].isNullOrBlank() && (csp == null || "frame-ancestors" !in csp.lowercase())) issues.add("нет X-Frame-Options")
        else facts.add("защита от встраивания есть")
        return facts to issues
    }

    /** RDAP domain JSON -> registrar, dates, status, name servers. */
    fun rdap(j: JSONObject): JSONObject {
        val out = JSONObject()
        j.optJSONArray("events")?.let { ev ->
            for (i in 0 until ev.length()) {
                val e = ev.optJSONObject(i) ?: continue
                val d = e.optString("eventDate").take(10)
                when (e.optString("eventAction")) {
                    "registration" -> out.put("created", d); "expiration" -> out.put("expires", d); "last changed" -> out.put("changed", d)
                }
            }
        }
        j.optJSONArray("entities")?.let { en ->
            for (i in 0 until en.length()) {
                val e = en.optJSONObject(i) ?: continue
                val roles = e.optJSONArray("roles")?.toString().orEmpty()
                if ("registrar" !in roles) continue
                out.put("registrar", vcardName(e) ?: e.optString("handle"))
            }
        }
        j.optJSONArray("status")?.let { s -> out.put("status", (0 until s.length()).joinToString(", ") { s.optString(it) }) }
        j.optJSONArray("nameservers")?.let { ns -> out.put("ns", JSONArray((0 until ns.length()).mapNotNull { ns.optJSONObject(it)?.optString("ldhName")?.lowercase() })) }
        j.optJSONObject("secureDNS")?.let { out.put("dnssec", it.optBoolean("delegationSigned")) }
        // IP networks
        if (j.has("startAddress")) {
            out.put("net", j.optString("name")).put("range", j.optString("startAddress") + " – " + j.optString("endAddress")).put("country", j.optString("country"))
        }
        return out
    }

    private fun vcardName(e: JSONObject): String? {
        val v = e.optJSONArray("vcardArray")?.optJSONArray(1) ?: return null
        for (i in 0 until v.length()) {
            val f = v.optJSONArray(i) ?: continue
            if (f.optString(0) == "fn") return f.optString(3).takeIf { it.isNotBlank() }
        }
        return null
    }

    /** TXT data as Cloudflare DoH gives it: "\"part1\" \"part2\"" -> part1part2. */
    fun unquote(s: String): String {
        val parts = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(s).map { it.groupValues[1].replace("\\\"", "\"") }.toList()
        return if (parts.isEmpty()) s else parts.joinToString("")
    }

    // ---------- network ----------

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36 Jarvis-Android"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** One source's work: its connections are closed when its 8 seconds run out, so the slot frees at once. */
    class Ctx {
        val out = JSONObject()
        @Volatile var aborted = false
        private val conns = mutableListOf<HttpURLConnection>()
        @Synchronized fun track(c: HttpURLConnection) { if (aborted) throw java.io.InterruptedIOException("время вышло"); conns.add(c) }
        @Synchronized fun abort() { aborted = true; conns.forEach { runCatching { it.disconnect() } } }
        fun put(k: String, v: Any?) { synchronized(out) { if (!aborted) out.put(k, v) } }
        fun snapshot(): JSONObject = synchronized(out) { JSONObject(out.toString()) }

        /** GET: status, body (at most [max] bytes) and lowercased headers. No redirects to http from https. */
        fun get(url: String, accept: String? = null, max: Int = 400_000, follow: Boolean = true): Triple<Int, String, Map<String, String>> {
            val c = URL(url).openConnection() as HttpURLConnection
            track(c)
            c.connectTimeout = 5000; c.readTimeout = 7500; c.instanceFollowRedirects = follow
            c.setRequestProperty("User-Agent", UA)
            if (accept != null) c.setRequestProperty("Accept", accept)
            try {
                val code = c.responseCode
                val hs = mutableMapOf<String, String>()
                c.headerFields.forEach { (k, v) -> if (k != null) hs[k.lowercase()] = v.joinToString(", ") }
                val st = if (code >= 400) c.errorStream else c.inputStream
                val body = st?.use { s ->
                    val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
                    while (buf.size() < max) { val n = s.read(b); if (n < 0) break; buf.write(b, 0, n) }
                    buf.toString("UTF-8")
                } ?: ""
                return Triple(code, body, hs)
            } finally { c.disconnect() }
        }

        fun doh(name: String, type: String): List<String> {
            val num = mapOf("A" to 1, "NS" to 2, "CNAME" to 5, "PTR" to 12, "MX" to 15, "TXT" to 16, "AAAA" to 28, "CAA" to 257)[type] ?: 0
            val j = JSONObject(get("https://cloudflare-dns.com/dns-query?name=${enc(name)}&type=$type", "application/dns-json").second)
            val a = j.optJSONArray("Answer") ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optInt("type") == num }
                .map { val d = it.optString("data"); if (type == "TXT") unquote(d) else d.trimEnd('.') }.distinct()
        }
    }

    class Src(val id: String, val title: String, val fn: (Ctx) -> Unit)

    /** Sources for the target. ips = A records found before the run (for a domain). */
    fun sources(t: Target, ips: List<String>): List<Src> {
        val ip = if (t.kind == "ip") t.host else ips.firstOrNull()
        val l = mutableListOf<Src>()
        if (t.kind == "ip") {
            l.add(Src("rdap", "RDAP: владелец сети") { c -> rdapIp(c, t.host) })
            l.add(Src("ptr", "Обратный DNS") { c -> c.put("ptr", JSONArray(c.doh(t.host.split('.').reversed().joinToString(".") + ".in-addr.arpa", "PTR"))) })
        } else {
            l.add(Src("rdap", "RDAP/WHOIS: регистрация") { c -> rdapDomain(c, t.apex) })
            l.add(Src("dns", "DNS и почтовая защита") { c -> dns(c, t) })
            l.add(Src("crt", "Поддомены из сертификатов (crt.sh)") { c -> crt(c, t.apex) })
            l.add(Src("headers", "HTTP-заголовки главной") { c -> headers(c, t.url) })
            l.add(Src("wayback", "Архив (Wayback Machine)") { c -> wayback(c, t.host) })
            l.add(Src("urlscan", "Публичные сканы (urlscan.io)") { c -> urlscan(c, t.host) })
        }
        l.add(Src("ipapi", "IP: страна и провайдер (ip-api)") { c -> if (ip == null) c.put("skip", "у домена нет IPv4-адреса") else ipApi(c, ip) })
        l.add(Src("bgp", "BGP/ASN (RIPEstat)") { c -> if (ip == null) c.put("skip", "нет IP") else bgp(c, ip) })
        l.add(Src("shodan", "Shodan InternetDB") { c -> if (ip == null) c.put("skip", "нет IP") else shodan(c, ip) })
        return l
    }

    private fun rdapDomain(c: Ctx, apex: String) {
        val (code, body, _) = c.get("https://rdap.org/domain/${enc(apex)}", "application/rdap+json")
        if (code == 200) { val r = rdap(JSONObject(body)); r.keys().forEach { k -> c.put(k, r.get(k)) }; c.put("via", "RDAP"); return }
        // no RDAP for the zone (.ru, .su, .рф…): the registry's WHOIS, the same query ReconAI already makes
        val w = Recon.whoisLookup(apex) as? JSONObject ?: return
        if (w.has("error")) { c.put("error", w.optString("error")); return }
        c.put("via", "WHOIS"); c.put("registrar", w.optString("registrar").takeIf { it != "null" })
        c.put("created", w.optString("creation_date").takeIf { it != "null" }?.take(10)); c.put("expires", w.optString("expiration_date").takeIf { it != "null" }?.take(10))
        c.put("ns", w.optJSONArray("name_servers"))
    }

    private fun rdapIp(c: Ctx, ip: String) {
        val (code, body, _) = c.get("https://rdap.org/ip/$ip", "application/rdap+json")
        if (code != 200) { c.put("error", "RDAP ответил $code"); return }
        val j = JSONObject(body)
        c.put("net", j.optString("name")); c.put("range", j.optString("startAddress") + " – " + j.optString("endAddress"))
        c.put("country", j.optString("country")); c.put("handle", j.optString("handle"))
        rdap(j).optString("registrar").takeIf { it.isNotBlank() }?.let { c.put("registrar", it) }
    }

    private fun dns(c: Ctx, t: Target) {
        for (ty in listOf("A", "AAAA", "MX", "NS", "TXT", "CAA")) {
            val name = if (ty == "MX" || ty == "NS" || ty == "TXT" || ty == "CAA") t.apex else t.host
            c.put(ty, JSONArray(c.doh(name, ty)))
        }
        val dm = c.doh("_dmarc." + t.apex, "TXT")
        c.put("DMARC", JSONArray(dm))
    }

    private fun crt(c: Ctx, apex: String) {
        val (code, body, _) = c.get("https://crt.sh/?q=%25.${enc(apex)}&output=json&exclude=expired&deduplicate=Y", "application/json", max = 6_000_000)
        if (code != 200) { c.put("error", "crt.sh ответил $code"); return }
        val (names, total) = crtNames(body, apex)
        c.put("names", JSONArray(names)); c.put("total", total)
    }

    private fun headers(c: Ctx, url: String) {
        val (code, body, hs) = c.get(url, "text/html", max = 65_536)
        val h = hs.toMutableMap()
        Regex("<meta[^>]+name=[\"']generator[\"'][^>]+content=[\"']([^\"']{1,60})", RegexOption.IGNORE_CASE).find(body)?.let { h["generator"] = it.groupValues[1] }
        val (facts, issues) = headerFacts(h, url.startsWith("https"))
        c.put("status", code); c.put("facts", JSONArray(facts)); c.put("issues", JSONArray(issues))
    }

    private fun wayback(c: Ctx, host: String) {
        val base = "https://web.archive.org/cdx/search/cdx?url=${enc(host)}&output=json&fl=timestamp"
        fun ts(u: String): List<String> {
            val b = c.get(u, "application/json").second.trim()
            if (b.isEmpty()) return emptyList()
            val a = JSONArray(b)
            return (1 until a.length()).mapNotNull { a.optJSONArray(it)?.optString(0) }
        }
        val first = ts("$base&limit=1").firstOrNull()
        if (first == null) { c.put("count", 0); return }
        c.put("first", first)
        ts("$base&limit=-1&fastLatest=true").lastOrNull()?.let { c.put("last", it) }
        c.put("months", ts("$base&collapse=timestamp:6&limit=1000").size)
    }

    private fun urlscan(c: Ctx, host: String) {
        val (code, body, _) = c.get("https://urlscan.io/api/v1/search/?q=domain:${enc(host)}&size=5", "application/json")
        if (code != 200) { c.put("error", "urlscan ответил $code"); return }
        val j = JSONObject(body); c.put("total", j.optInt("total"))
        j.optJSONArray("results")?.optJSONObject(0)?.let { r -> c.put("last", r.optJSONObject("task")?.optString("time")?.take(10)); c.put("report", "https://urlscan.io/result/" + r.optString("_id") + "/") }
    }

    private fun ipApi(c: Ctx, ip: String) {
        // the free ip-api.com works over plain http only
        val j = JSONObject(c.get("http://ip-api.com/json/$ip?fields=status,message,country,regionName,city,isp,org,as,query&lang=ru").second)
        if (j.optString("status") != "success") { c.put("error", j.optString("message", "нет данных")); return }
        for (k in listOf("query", "country", "regionName", "city", "isp", "org", "as")) c.put(k, j.optString(k))
    }

    private fun bgp(c: Ctx, ip: String) {
        val d = JSONObject(c.get("https://stat.ripe.net/data/prefix-overview/data.json?resource=$ip").second).optJSONObject("data") ?: return
        c.put("prefix", d.optString("resource")); c.put("announced", d.optBoolean("announced"))
        d.optJSONArray("asns")?.optJSONObject(0)?.let { c.put("asn", "AS" + it.optString("asn")); c.put("holder", it.optString("holder")) }
    }

    private fun shodan(c: Ctx, ip: String) {
        val (code, body, _) = c.get("https://internetdb.shodan.io/$ip", "application/json")
        if (code == 404) { c.put("known", false); return }
        val j = JSONObject(body)
        c.put("known", true); c.put("ports", j.optJSONArray("ports") ?: JSONArray()); c.put("vulns", j.optJSONArray("vulns") ?: JSONArray())
        c.put("cpes", j.optJSONArray("cpes") ?: JSONArray()); c.put("hostnames", j.optJSONArray("hostnames") ?: JSONArray())
    }

    // ---------- self-check: the user's own nick ----------

    /** A public profile page. no = text that means «there is no such user» on a 200 page; yes = text that must be there. */
    class Site(val name: String, val url: String, val no: List<String> = emptyList(), val yes: String? = null)

    val SITES = listOf(
        Site("GitHub", "https://github.com/%s"),
        Site("GitLab", "https://gitlab.com/api/v4/users?username=%s", yes = "\"username\""),
        Site("Reddit", "https://www.reddit.com/user/%s/about.json"),
        Site("Steam", "https://steamcommunity.com/id/%s", no = listOf("The specified profile could not be found", "error_ctn")),
        Site("Telegram", "https://t.me/%s", no = listOf("<title>Telegram Messenger</title>", "you can contact <a class=\"tgme_username_link\"")),
        Site("YouTube", "https://www.youtube.com/@%s"),
        Site("Habr", "https://habr.com/ru/users/%s/"),
        Site("VK", "https://vk.com/%s"),
        Site("Codeforces", "https://codeforces.com/api/user.info?handles=%s", yes = "\"status\":\"OK\""),
        Site("Docker Hub", "https://hub.docker.com/v2/users/%s/"),
        Site("Keybase", "https://keybase.io/_/api/1.0/user/lookup.json?usernames=%s", yes = "\"basics\""),
        Site("npm", "https://www.npmjs.com/~%s"),
        Site("Lichess", "https://lichess.org/api/user/%s"),
        Site("Chess.com", "https://api.chess.com/pub/player/%s"),
        Site("Hacker News", "https://hacker-news.firebaseio.com/v0/user/%s.json", no = listOf("null")),
        Site("Dev.to", "https://dev.to/%s"),
        Site("Codewars", "https://www.codewars.com/api/v1/users/%s"),
        Site("Pikabu", "https://pikabu.ru/@%s"),
        Site("Bitbucket", "https://bitbucket.org/%s/"),
    )

    /** "есть" | "нет" | "неясно" from the status and the page. */
    fun siteVerdict(s: Site, code: Int, body: String): String = when {
        code == 404 || code == 410 -> "нет"
        code in 400..499 && s.yes != null -> "нет"
        code != 200 -> "неясно"
        s.yes != null -> if (s.yes in body) "есть" else "нет"
        s.no.any { if (it == "null") body.trim() == "null" else it in body } -> "нет"
        else -> "есть"
    }

    fun meSources(email: String, nick: String): List<Src> {
        val l = mutableListOf<Src>()
        if (email.isNotBlank()) l.add(Src("breach", "Утечки моей почты (XposedOrNot)") { c ->
            val r = Recon.breachCheck(email) as? JSONObject ?: JSONObject()
            r.keys().forEach { k -> if (k != "email") c.put(k, r.get(k)) }
        })
        if (nick.isNotBlank()) for (s in SITES) l.add(Src("nick:" + s.name, s.name) { c ->
            val u = s.url.format(enc(nick.trim()))
            val (code, body, _) = c.get(u, null, max = 300_000)
            c.put("v", siteVerdict(s, code, body)); c.put("url", when { s.name == "Reddit" -> "https://www.reddit.com/user/${nick.trim()}"; s.name == "Keybase" -> "https://keybase.io/${nick.trim()}"; "/api" in u || u.endsWith(".json") || "/v2/" in u -> ""; else -> u })
        })
        return l
    }

    // ---------- the run ----------

    class Res(val id: String, val title: String, val status: String, val data: JSONObject)

    /** Runs every source, [PARALLEL] at a time, each for at most [TIMEOUT_MS]; a failed source is «нет ответа», the run goes on. */
    fun runAll(srcs: List<Src>, stopped: () -> Boolean, progress: (Int, Int, Res) -> Unit): List<Res> {
        val pool = Executors.newFixedThreadPool(PARALLEL)
        val ctxs = srcs.map { Ctx() }
        val started = LongArray(srcs.size)
        val futs: List<Future<*>> = srcs.mapIndexed { i, s ->
            pool.submit(Callable {
                started[i] = System.currentTimeMillis()
                s.fn(ctxs[i]); true
            })
        }
        val res = arrayOfNulls<Res>(srcs.size)
        var done = 0
        val hardEnd = System.currentTimeMillis() + 90_000
        try {
            while (done < srcs.size) {
                for (i in srcs.indices) {
                    if (res[i] != null) continue
                    val f = futs[i]; val now = System.currentTimeMillis()
                    val r: Res? = when {
                        f.isDone -> {
                            val err = runCatching { f.get() }.exceptionOrNull()
                            val d = ctxs[i].snapshot()
                            when {
                                err != null -> Res(srcs[i].id, srcs[i].title, if (d.length() > 0) "частично" else "нет ответа",
                                    d.put("why", (err.cause ?: err).let { e -> e.javaClass.simpleName + (e.message?.let { m -> ": " + m.take(80) } ?: "") }))
                                d.has("skip") -> Res(srcs[i].id, srcs[i].title, "пропущен", d)
                                d.has("error") -> Res(srcs[i].id, srcs[i].title, "нет ответа", d)
                                else -> Res(srcs[i].id, srcs[i].title, "ок", d)
                            }
                        }
                        stopped() || now > hardEnd || (started[i] > 0 && now - started[i] > TIMEOUT_MS) -> {
                            val d = ctxs[i].snapshot(); ctxs[i].abort(); f.cancel(true)
                            Res(srcs[i].id, srcs[i].title, if (d.length() > 0) "частично" else "нет ответа", d.put("why", if (stopped()) "остановлено" else "не ответил за 8 с"))
                        }
                        else -> null
                    }
                    if (r != null) { res[i] = r; done++; progress(done, srcs.size, r) }
                }
                if (done < srcs.size) Thread.sleep(150)
            }
        } finally { pool.shutdownNow() }
        return res.map { it!! }
    }

    // ---------- the report: built from the data only, never by the model ----------

    private fun JSONObject.s(k: String): String = optString(k).takeIf { it.isNotBlank() && it != "null" } ?: ""
    private fun JSONArray?.list(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
    private fun day(ts: String) = if (ts.length >= 8) ts.substring(0, 4) + "-" + ts.substring(4, 6) + "-" + ts.substring(6, 8) else ts

    /** Lines of one section. */
    fun lines(r: Res): List<String> {
        val d = r.data
        if (r.status == "нет ответа") return listOf("нет ответа" + (d.s("why").ifEmpty { d.s("error") }.let { if (it.isEmpty()) "" else " ($it)" }))
        if (r.status == "пропущен") return listOf("пропущен: " + d.s("skip"))
        val l = mutableListOf<String>()
        when (r.id) {
            "rdap" -> {
                d.s("registrar").let { if (it.isNotEmpty()) l.add("Регистратор: $it") }
                d.s("created").let { if (it.isNotEmpty()) l.add("Создан: $it") }
                d.s("expires").let { if (it.isNotEmpty()) l.add("Оплачен до: $it") }
                d.s("changed").let { if (it.isNotEmpty()) l.add("Изменён: $it") }
                d.s("status").let { if (it.isNotEmpty()) l.add("Статус: $it") }
                d.optJSONArray("ns").list().let { if (it.isNotEmpty()) l.add("NS: " + it.joinToString(", ")) }
                if (d.has("dnssec")) l.add("DNSSEC: " + if (d.optBoolean("dnssec")) "включён" else "нет")
                d.s("net").let { if (it.isNotEmpty()) l.add("Сеть: $it" + d.s("handle").let { h -> if (h.isEmpty()) "" else " ($h)" }) }
                d.s("range").let { if (it.isNotEmpty() && it != " – ") l.add("Диапазон: $it") }
                d.s("country").let { if (it.isNotEmpty()) l.add("Страна: $it") }
                d.s("via").let { if (it.isNotEmpty()) l.add("Источник: $it") }
            }
            "dns" -> {
                for (ty in listOf("A", "AAAA", "MX", "NS", "CAA")) d.optJSONArray(ty).list().let { if (it.isNotEmpty()) l.add("$ty: " + it.take(8).joinToString(", ")) }
                if (d.optJSONArray("CAA").list().isEmpty() && d.has("CAA")) l.add("CAA: нет (любой центр может выпустить сертификат)")
                val m = mail(d.optJSONArray("TXT").list(), d.optJSONArray("DMARC").list(), d.optJSONArray("MX").list().isNotEmpty())
                l.add("SPF: " + (m.spf ?: "нет")); l.add("DMARC: " + (m.dmarc ?: "нет"))
                m.notes.forEach { l.add("✓ $it") }; m.issues.forEach { l.add("⚠ $it") }
                d.optJSONArray("TXT").list().filterNot { it.lowercase().startsWith("v=spf1") }.take(6).forEach { l.add("TXT: " + it.take(120)) }
            }
            "crt" -> {
                val n = d.optJSONArray("names").list(); val total = d.optInt("total")
                l.add("Найдено имён: $total" + if (total > n.size) " (показаны первые ${n.size})" else "")
                n.forEach { l.add(it) }
            }
            "headers" -> {
                l.add("Ответ: " + d.optInt("status"))
                d.optJSONArray("facts").list().forEach { l.add(it) }
                d.optJSONArray("issues").list().forEach { l.add("⚠ $it") }
            }
            "wayback" -> {
                if (!d.has("first")) l.add("Снимков нет")
                else {
                    l.add("Первый снимок: " + day(d.s("first")))
                    d.s("last").let { if (it.isNotEmpty()) l.add("Последний снимок: " + day(it)) }
                    if (d.has("months")) l.add("Месяцев со снимками: " + d.optInt("months"))
                }
            }
            "urlscan" -> { l.add("Публичных сканов: " + d.optInt("total")); d.s("last").let { if (it.isNotEmpty()) l.add("Последний: $it") }; d.s("report").let { if (it.isNotEmpty()) l.add(it) } }
            "ipapi" -> { l.add("IP: " + d.s("query")); listOf("country" to "Страна", "regionName" to "Регион", "city" to "Город", "isp" to "Провайдер", "org" to "Организация", "as" to "AS").forEach { (k, n) -> d.s(k).let { if (it.isNotEmpty()) l.add("$n: $it") } } }
            "bgp" -> { d.s("asn").let { if (it.isNotEmpty()) l.add("ASN: $it " + d.s("holder")) }; d.s("prefix").let { if (it.isNotEmpty()) l.add("Префикс: $it" + if (d.optBoolean("announced")) " (анонсируется)" else "") } }
            "shodan" -> {
                if (!d.optBoolean("known")) l.add("Shodan об этом IP ничего не знает")
                else {
                    d.optJSONArray("ports").list().let { l.add("Порты (по данным Shodan): " + it.ifEmpty { listOf("нет") }.joinToString(", ")) }
                    d.optJSONArray("vulns").list().let { if (it.isNotEmpty()) l.add("⚠ Известные уязвимости: ${it.size} (" + it.take(5).joinToString(", ") + ")") }
                    d.optJSONArray("cpes").list().let { if (it.isNotEmpty()) l.add("ПО: " + it.take(5).joinToString(", ")) }
                    d.optJSONArray("hostnames").list().let { if (it.isNotEmpty()) l.add("Имена: " + it.take(5).joinToString(", ")) }
                }
            }
            "ptr" -> d.optJSONArray("ptr").list().let { l.add("PTR: " + it.ifEmpty { listOf("нет") }.joinToString(", ")) }
            "breach" -> when {
                d.has("error") -> l.add("нет ответа: " + d.s("error"))
                d.optBoolean("found") -> { l.add("⚠ Почта встречается в известных утечках: ${d.optInt("count")}"); d.optJSONArray("breaches").list().take(20).forEach { l.add(it) }; l.add("Совет: смените пароли на этих сервисах и включите 2FA") }
                else -> l.add("В известных утечках не найдена")
            }
            else -> if (r.id.startsWith("nick:")) l.add(d.s("v") + d.s("url").let { if (it.isEmpty() || d.s("v") != "есть") "" else " — $it" })
        }
        if (r.status == "частично") l.add("(ответ неполный: " + d.s("why") + ")")
        return l
    }

    /** 2–3 facts for the voice: registrar and date, subdomains, clear problems of headers and mail protection. */
    fun speech(target: String, rs: List<Res>, sir: Boolean = true): String {
        val by = rs.associateBy { it.id }
        val f = mutableListOf<String>()
        by["rdap"]?.takeIf { it.status == "ок" || it.status == "частично" }?.data?.let { d ->
            val reg = d.s("registrar"); val cr = d.s("created")
            when {
                reg.isNotEmpty() && cr.isNotEmpty() -> f.add("регистратор $reg, домен создан $cr")
                reg.isNotEmpty() -> f.add("регистратор $reg")
                d.s("net").isNotEmpty() -> f.add("сеть ${d.s("net")}" + d.s("country").let { if (it.isEmpty()) "" else ", $it" })
            }
        }
        by["crt"]?.takeIf { it.status == "ок" }?.let { f.add("в сертификатах поддоменов: ${it.data.optInt("total")}") }
        if (by.containsKey("ipapi") && !by.containsKey("crt")) by["ipapi"]?.takeIf { it.status == "ок" }?.data?.let { d -> f.add(listOf(d.s("isp"), d.s("country")).filter { it.isNotEmpty() }.joinToString(", ")) }
        val issues = mutableListOf<String>()
        by["headers"]?.takeIf { it.status == "ок" }?.data?.optJSONArray("issues").list().filter { it == "нет HSTS" || it == "нет CSP" }.let { issues.addAll(it) }
        by["dns"]?.takeIf { it.status == "ок" }?.data?.let { d ->
            val m = mail(d.optJSONArray("TXT").list(), d.optJSONArray("DMARC").list(), d.optJSONArray("MX").list().isNotEmpty())
            issues.addAll(m.issues.filter { it == "нет SPF" || it == "нет DMARC" || it.startsWith("SPF разрешает") || it.startsWith("DMARC только") })
        }
        by["shodan"]?.takeIf { it.status == "ок" }?.data?.optJSONArray("vulns").list().let { if (it.isNotEmpty()) issues.add("известных уязвимостей ${it.size}") }
        if (issues.isNotEmpty()) f.add("заметил: " + issues.take(3).joinToString(", "))
        else if (by["headers"]?.status == "ок" && by["dns"]?.status == "ок") f.add("явных проблем заголовков и почтовой защиты не видно")
        val silent = rs.count { it.status == "нет ответа" }
        val tail = (if (silent > 0) " Не ответили источников: $silent." else "") + " Подробности на экране" + (if (sir) ", сэр." else ".")
        return if (f.isEmpty()) "$target: данных мало.$tail" else "$target: " + f.take(3).joinToString("; ") + "." + tail
    }

    fun meSpeech(rs: List<Res>, sir: Boolean = true): String {
        val f = mutableListOf<String>()
        rs.firstOrNull { it.id == "breach" }?.let { r ->
            f.add(when { r.status != "ок" -> "утечки проверить не удалось"; r.data.optBoolean("found") -> "ваша почта есть в известных утечках: ${r.data.optInt("count")}, советую сменить пароли"; else -> "в известных утечках почты нет" })
        }
        val nick = rs.filter { it.id.startsWith("nick:") }
        if (nick.isNotEmpty()) f.add("ник найден на ${nick.count { it.data.s("v") == "есть" }} из ${nick.size} сайтов")
        return f.joinToString("; ").replaceFirstChar { it.uppercase() } + ". Подробности на экране" + (if (sir) ", сэр." else ".")
    }

    /** The report for the screen and the cache: sections with lines. */
    fun report(title: String, target: String, rs: List<Res>, said: String, whenText: String): JSONObject {
        val secs = JSONArray()
        val nick = rs.filter { it.id.startsWith("nick:") }
        for (r in rs) {
            if (r.id.startsWith("nick:")) continue
            secs.put(JSONObject().put("title", r.title).put("status", r.status).put("lines", JSONArray(lines(r))))
        }
        if (nick.isNotEmpty()) {
            val l = mutableListOf<String>()
            for (v in listOf("есть", "нет", "неясно")) {
                val g = nick.filter { (if (it.status == "ок") it.data.s("v") else "неясно") == v }
                if (g.isNotEmpty()) l.add(mapOf("есть" to "Найден", "нет" to "Не найден", "неясно" to "Неясно / нет ответа")[v] + " (${g.size}): " + g.joinToString(", ") { it.title })
            }
            nick.filter { it.data.s("v") == "есть" && it.data.s("url").isNotEmpty() }.forEach { l.add(it.data.s("url")) }
            secs.put(JSONObject().put("title", "Мой ник на сайтах").put("status", "ок").put("lines", JSONArray(l)))
        }
        return JSONObject().put("title", title).put("target", target).put("when", whenText).put("summary", said)
            .put("ok", rs.count { it.status == "ок" || it.status == "частично" || it.status == "пропущен" }).put("total", rs.size).put("sections", secs)
    }

    fun markdown(rep: JSONObject): String {
        val sb = StringBuilder()
        sb.append("# ").append(rep.optString("title")).append("\n\n")
        sb.append("_").append(rep.optString("when")).append(". Только открытые источники, пассивные запросы._\n\n")
        sb.append("## Итог\n\n").append(rep.optString("summary")).append("\n\n")
        val secs = rep.optJSONArray("sections") ?: JSONArray()
        for (i in 0 until secs.length()) {
            val s = secs.optJSONObject(i) ?: continue
            sb.append("## ").append(s.optString("title")).append(" — ").append(s.optString("status")).append("\n\n")
            s.optJSONArray("lines").list().forEach { sb.append("- ").append(it).append('\n') }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun fileName(target: String): String = target.lowercase().replace(Regex("^https?://"), "").replace(Regex("[^a-z0-9._-]+"), "_").trim('_').take(60).ifEmpty { "target" }
}
