package com.jarvis.app

import com.google.i18n.phonenumbers.PhoneNumberToCarrierMapper
import com.google.i18n.phonenumbers.PhoneNumberToTimeZonesMapper
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Locale

/**
 * 6.8: three tools «чтобы помогать людям», all without the model (text comes from data by template):
 *  - PhoneCheck: what a number is (country, region by code, type, original carrier, time zone, format) and scam hints by rules.
 *    Never who owns it: no names, addresses, social networks, leaked bases.
 *  - Dorks: search queries for ONE site (every template has site:), opened in the user's browser, nothing parsed.
 *  - PhotoMeta: pure helpers for the photo card (removing metadata from a JPEG, the geolocation checklist).
 * Plain Kotlin + libphonenumber: JVM-tested.
 */
object OsintRules {
    private fun clean(raw: String): String {
        var s = raw.lowercase().replace('ё', 'е').trim()
        s = s.replace(Regex("^(?:(?:джарвис|jarvis|ну|слушай|эй)[,!.\\s]+)+"), "")
        s = s.replace(Regex("(?<![\\p{L}])плюс\\s*"), "+")
        return s.replace(Regex("\\s+"), " ").trim().trim(',', '!', '?', '.', ' ')
    }

    private val NUM = Regex("\\+?\\d(?:[\\d\\s()\\-]{0,22}\\d)?")
    fun number(s: String): String? = NUM.find(s)?.value?.trim()

    private val OWNER = Regex("владел|хозяин|хозяйк|на кого (?:зарегистр|оформлен)|кому принадлежит|пробе[йи]|пробить|чей (?:это )?(?:номер|телефон)|" +
            "чье (?:это )?(?:номер|телефон)|найди (?:человека|его|ее) по номеру|кто это по номеру|имя по номеру|фамили")
    private val PHONE_WORDS = Regex("номер|телефон|\\d{5,}")
    private val CODE = Regex("(?:чей|чье|какой|какая|что за|откуда) (?:это |этот )?(?:код|страна)|^код ")
    private val PHONE_CMD = Regex("^(?:проверь|разбери|проанализируй|разбор|анализ|глянь|посмотри)(?: этот| мне| пожалуйста)? (?:номер|телефон)|" +
            "^(?:что за|откуда|чей код у) (?:этот )?(?:номер|звонок|телефон)|^(?:откуда|кто) (?:мне )?звонит с номера")
    private val SCAM = Regex("мошенник|мошенни|развод|скам|scam|лохотрон|спам ли|это спам")
    private val DORK = Regex("^(?:(?:собери|сделай|покажи|дай|построй|составь|нужны)\\s+)?(?:дорк\\p{L}*|dork\\p{L}*|гугл[\\s-]?дорк\\p{L}*|поисковые запросы)" +
            "(?:\\s+(?:для|по|на))?(?:\\s+(?:моего|моему|мой|своего|своему|свой))?(?:\\s+(?:сайта|сайту|сайт|домена|домену|домен))?(?:\\s+(.+))?$")
    private val PHOTO_CLEAN = Regex("(?:убери|удали|сотри|очисти|вычисти|сними|почисти)\\s+(?:с фото\\s+|у фото\\s+|из фото\\s+)?(?:геометк\\p{L}*|геотег\\p{L}*|метаданн\\p{L}*|exif|экзиф|gps|джипиэс|координат\\p{L}*|местоположени\\p{L}*)")
    private val PHOTO = Regex("^(?:разбери|разбор|проверь|проанализируй|анализ|изучи|посмотри)\\s+(?:это\\s+|мое\\s+|мою\\s+)?(?:фото\\p{L}*|снимок|картинк\\p{L}*|изображени\\p{L}*)$|" +
            "^(?:exif|экзиф|метаданные фото|метаданные снимка)$|^(?:где|когда) (?:сделано|снято|сделан|снят) (?:это |этот )?(?:фото|снимок)$|^откуда (?:это )?фото$|^зацепки (?:на|по) фото$")

    /** A step for the three tools, or null when the phrase is not ours. */
    fun parse(raw: String): Step? {
        val s = clean(raw)
        if (s.isEmpty()) return null
        if (PHOTO_CLEAN.containsMatchIn(s) && ("фото" in s || "снимк" in s || "картинк" in s || "геометк" in s || "геотег" in s || "exif" in s || "экзиф" in s))
            return Step("osint", "photo|clean")
        if (PHOTO.matches(s)) return Step("osint", "photo|analyze")
        DORK.matchEntire(s)?.let { m ->
            val t = m.groupValues[1].trim().trim('«', '»', '"', ' ').replace(Regex("\\s+точка\\s+"), ".")
            return Step("osint", "dorks|" + if (t.isEmpty()) "" else (Dorks.target(t) ?: return Step("say", Dorks.ONLY_DOMAIN)))
        }
        val num = number(s)
        val bank = Regex("банк|полици|госуслуг|следовател|служба безопасности|фсб|мвд|сбер|тинькофф|т-банк|втб|альфа").containsMatchIn(s)
        // «кто владелец номера …», «пробей номер», «чей это номер»: a polite no, never a lookup
        if (OWNER.containsMatchIn(s) && PHONE_WORDS.containsMatchIn(s) && !CODE.containsMatchIn(s)) return Step("say", PhoneCheck.OWNER_NO)
        if (CODE.containsMatchIn(s) && num != null) return Step("osint", "phone|code|$num")
        if (SCAM.containsMatchIn(s) && !Regex("сайт|почт|письм|ссылк").containsMatchIn(s))
            return Step("osint", "phone|scam" + (if (bank) ",bank" else "") + "|" + (num ?: ""))
        if (PHONE_CMD.containsMatchIn(s)) {
            if (Regex("^набери|^позвони|^звони").containsMatchIn(s)) return null
            return Step("osint", "phone|" + (if (bank) "bank" else "") + "|" + (num ?: ""))
        }
        return null
    }
}

object PhoneCheck {
    const val OWNER_NO = "Владельца номера я не ищу, сэр: это чужие личные данные. Могу сказать страну, тип, исходного оператора и есть ли признаки мошенничества."
    const val ASK_NUMBER = "Какой номер проверить, сэр? Назовите его с кодом страны."
    const val NOTE = "Проверка по формату и плану нумерации, без баз: чистый результат ещё не значит, что звонящий честный."

    data class Res(
        val ok: Boolean, val input: String, val codeOnly: Boolean = false, val e164: String = "", val intl: String = "", val national: String = "",
        val regionCode: String = "", val country: String = "", val region: String = "", val type: String = "", val typeCode: String = "",
        val carrier: String = "", val timezones: List<String> = emptyList(), val valid: Boolean = false, val possible: Boolean = false,
        val hints: List<String> = emptyList(), val error: String = "", val signs: List<String> = emptyList(), val bank: Boolean = false
    )

    private val ru = Locale("ru")
    private fun countryName(rc: String) = if (rc.isEmpty() || rc == "ZZ" || rc == "001") "" else Locale("", rc).getDisplayCountry(ru)

    private fun countryByCode(cc: Int): String {
        val util = PhoneNumberUtil.getInstance()
        val regs = util.getRegionCodesForCountryCode(cc).filter { it != "ZZ" && it != "001" }
        return when {
            regs.isEmpty() -> ""
            cc == 7 -> "Россия или Казахстан"
            cc == 1 -> "США, Канада или страны Карибского бассейна"
            regs.size == 1 -> countryName(regs[0])
            else -> countryName(util.getRegionCodeForCountryCode(cc))
        }
    }

    /** Facts about the number and scam hints by rules. [bank]: they called «from a bank / the police / Госуслуги». Offline. */
    fun check(raw: String, bank: Boolean = false, codeAsk: Boolean = false): Res {
        val util = PhoneNumberUtil.getInstance()
        var s = raw.trim().replace(Regex("[^0-9+]"), "")
        if (s.startsWith("00")) s = "+" + s.drop(2)
        if (s.isEmpty() || s == "+") return Res(false, raw, error = "нет номера")
        val plus = s.startsWith("+")
        val digits = s.removePrefix("+")
        // «чей это код +44», «код 495»: the country or the area by its code
        if ((plus && digits.length <= 4) || (codeAsk && !plus && digits.length in 3..5)) {
            if (plus) {
                for (n in 1..minOf(3, digits.length)) {
                    val cc = digits.take(n).toInt()
                    val name = countryByCode(cc)
                    if (name.isNotEmpty()) {
                        var region = ""
                        if (digits.length > n) region = areaName(cc, digits.drop(n))
                        val main = util.getRegionCodeForCountryCode(cc).takeIf { it != "ZZ" } ?: ""
                        return Res(true, raw, codeOnly = true, e164 = "+$cc" + (if (region.isNotEmpty()) " " + digits.drop(n) else ""),
                            country = if (region.isNotEmpty()) countryName(main).ifEmpty { name } else name, region = region, regionCode = main)
                    }
                }
                return Res(false, raw, error = "такого кода страны нет")
            }
            val area = areaName(7, digits.removePrefix("8"))
            return if (area.isNotEmpty()) Res(true, raw, codeOnly = true, e164 = "+7 " + digits.removePrefix("8"), country = "Россия", region = area, regionCode = "RU")
            else Res(false, raw, error = "код не распознан")
        }
        if (!plus && s.length == 11 && (s.startsWith("8") || s.startsWith("7"))) s = "+7" + s.drop(1)
        if (Regex("^\\+8\\d{10}$").matches(s)) return Res(false, raw, error = PLUS8, hints = listOf(PLUS8), signs = listOf("формат +8 вместо +7"))
        val n: Phonenumber.PhoneNumber = try { util.parse(s, "RU") } catch (e: Exception) {
            return Res(false, raw, error = "не похоже на номер телефона")
        }
        val rc = util.getRegionCodeForNumber(n) ?: ""
        val t = util.getNumberType(n)
        val (type, code) = when (t) {
            PhoneNumberUtil.PhoneNumberType.MOBILE -> "мобильный" to "mobile"
            PhoneNumberUtil.PhoneNumberType.FIXED_LINE -> "стационарный" to "fixed"
            PhoneNumberUtil.PhoneNumberType.FIXED_LINE_OR_MOBILE -> "стационарный или мобильный" to "fixed_or_mobile"
            PhoneNumberUtil.PhoneNumberType.TOLL_FREE -> "бесплатный для звонящего" to "toll_free"
            PhoneNumberUtil.PhoneNumberType.PREMIUM_RATE -> "платный" to "premium"
            PhoneNumberUtil.PhoneNumberType.VOIP -> "IP-телефония" to "voip"
            PhoneNumberUtil.PhoneNumberType.SHARED_COST -> "с разделённой оплатой" to "shared"
            PhoneNumberUtil.PhoneNumberType.UAN -> "единый номер организации" to "uan"
            PhoneNumberUtil.PhoneNumberType.PERSONAL_NUMBER -> "персональный (переадресация)" to "personal"
            PhoneNumberUtil.PhoneNumberType.PAGER -> "пейджер" to "pager"
            else -> "неизвестный" to "unknown"
        }
        val valid = util.isValidNumber(n)
        val possible = util.isPossibleNumber(n)
        val region = runCatching { PhoneNumberOfflineGeocoder.getInstance().getDescriptionForNumber(n, ru) }.getOrDefault("")
        val carrier = runCatching { PhoneNumberToCarrierMapper.getInstance().getNameForNumber(n, ru) }.getOrDefault("")
        val tz = runCatching { PhoneNumberToTimeZonesMapper.getInstance().getTimeZonesForNumber(n).filter { it != "Etc/Unknown" } }.getOrDefault(emptyList())
            .let { if (it.size > 3) listOf("по номеру не определить: у страны несколько поясов") else it }
        val country = countryName(rc).ifEmpty { countryByCode(n.countryCode) }
        val r = Res(true, raw, false, util.format(n, PhoneNumberUtil.PhoneNumberFormat.E164),
            util.format(n, PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL), util.format(n, PhoneNumberUtil.PhoneNumberFormat.NATIONAL),
            rc, country, region.takeIf { it != country } ?: "", type, code, carrier, tz, valid, possible)
        val sg = signs(r, bank)
        return r.copy(hints = sg.map { it.second }, signs = sg.map { it.first }, bank = bank)
    }

    private fun areaName(cc: Int, rest: String): String {
        val util = PhoneNumberUtil.getInstance()
        val rc = util.getRegionCodeForCountryCode(cc)
        val len = (util.getExampleNumber(rc)?.let { util.getNationalSignificantNumber(it).length } ?: 10)
        if (rest.length >= len) return ""
        val n = Phonenumber.PhoneNumber().setCountryCode(cc).setNationalNumber((rest + "0".repeat(len - rest.length)).toLongOrNull() ?: return "")
        return runCatching { PhoneNumberOfflineGeocoder.getInstance().getDescriptionForNumber(n, ru) }.getOrDefault("")
            .takeIf { it != countryName(rc) } ?: ""
    }

    /** Scam hints: plain rules over the facts, nothing looked up. Each is (short sign for the voice, full text for the screen). */
    fun signs(r: Res, bank: Boolean): List<Pair<String, String>> {
        val h = mutableListOf<Pair<String, String>>()
        val foreign = r.regionCode.isNotEmpty() && r.regionCode != "RU"
        if (r.typeCode == "premium") h += "платный номер" to "Платный номер: звонок или ответ на него может стоить дорого. Не перезванивайте."
        if (r.typeCode == "shared" || r.typeCode == "uan" || r.typeCode == "personal") h += "номер с особой оплатой" to "Номер с особой оплатой или переадресацией: перезвон может быть платным."
        if (r.typeCode == "voip") h += "IP-телефония" to "IP-телефония: такой номер легко получить анонимно и подставить."
        if (!r.valid) h += "номер не по плану нумерации" to "Номер не соответствует плану нумерации своей страны: частый признак подменного номера."
        if (foreign && bank) h += "иностранный номер при звонке «из банка»" to "Иностранный номер при звонке «из банка», «полиции» или «Госуслуг»: российские организации так не звонят. Это почти наверняка мошенники."
        else if (foreign) h += "иностранный номер" to "Иностранный номер: не перезванивайте на незнакомый, звонок может быть платным."
        if (r.typeCode == "toll_free") h += "входящий с 8-800" to "8-800 обычно только принимает звонки; входящий «с 8-800» легко подделать. Перезвоните сами по номеру с сайта или карты."
        return h.distinctBy { it.first }
    }

    const val BANK_TIP = "Банк и полиция не просят коды из СМС и перевод «на безопасный счёт». Положите трубку и перезвоните сами по номеру на обороте карты."
    const val PLUS8 = "Формат «+8…» с 11 цифрами: так маскируют номер под российский, настоящие начинаются с +7. Похоже на подмену."

    fun json(r: Res): JSONObject = JSONObject().put("ok", r.ok).put("input", r.input).put("codeOnly", r.codeOnly).put("e164", r.e164)
        .put("international", r.intl).put("national", r.national).put("regionCode", r.regionCode).put("country", r.country)
        .put("region", r.region).put("type", r.type).put("typeCode", r.typeCode).put("carrier", r.carrier)
        .put("carrierNote", "оператор по исходному диапазону; номер мог быть перенесён к другому")
        .put("timezones", JSONArray(r.timezones)).put("valid", r.valid).put("possible", r.possible)
        .put("hints", JSONArray(r.hints)).put("signs", JSONArray(r.signs)).put("tip", if (r.bank) BANK_TIP else "").put("note", NOTE).put("error", r.error)
        .put("search", if (r.ok && !r.codeOnly) searchLinks(r.e164) else JSONObject())

    /** «Открыть в поиске отзывов»: a search query in the user's browser, nothing parsed. */
    fun searchLinks(e164: String): JSONObject {
        val q = URLEncoder.encode("$e164 отзывы мошенники", "UTF-8")
        return JSONObject().put("Google", "https://www.google.com/search?q=$q")
            .put("Яндекс", "https://yandex.ru/search/?text=$q").put("DuckDuckGo", "https://duckduckgo.com/?q=$q")
    }

    /** 2–3 facts for the voice; the screen has the rest. */
    fun speech(r: Res, scam: Boolean): String {
        if (!r.ok) return when { r.error == "нет номера" -> ASK_NUMBER; r.error == PLUS8 -> "$PLUS8 Не перезванивайте, сэр."; else -> "Это не похоже на номер телефона, сэр." }
        if (r.codeOnly) return "Код ${r.e164} — ${r.country}" + (if (r.region.isNotEmpty()) ", ${r.region}" else "") + ", сэр."
        val facts = listOf(r.country, r.region, r.type).filter { it.isNotEmpty() && it != "неизвестный" }.distinct().joinToString(", ")
        val verdict = when {
            r.signs.isEmpty() -> "По формату признаков мошенничества нет, но это не гарантия."
            r.signs.size == 1 -> "Признак мошенничества: ${r.signs[0]}."
            else -> "Признаки мошенничества: ${r.signs.take(3).joinToString(", ")}."
        }
        val tip = if (r.bank) " Не называйте коды и перезвоните сами по номеру на карте." else ""
        return (if (scam) "$verdict Номер: $facts." else "Номер ${r.intl}: $facts. $verdict") + tip
    }
}

object Dorks {
    const val WARN = "Используйте для своих сайтов или с разрешением владельца."
    const val ONLY_DOMAIN = "Дорки собираю только по домену сайта, сэр. По людям, телефонам и почтам не собираю."
    const val ASK = "Для какого сайта собрать дорки, сэр? Назовите домен."

    data class D(val group: String, val title: String, val q: String)

    private val T = listOf(
        D("Документы", "PDF", "site:{d} filetype:pdf"),
        D("Документы", "Word и OpenDocument", "site:{d} (filetype:doc OR filetype:docx OR filetype:odt OR filetype:rtf)"),
        D("Документы", "Таблицы", "site:{d} (filetype:xls OR filetype:xlsx OR filetype:csv OR filetype:ods)"),
        D("Документы", "Презентации", "site:{d} (filetype:ppt OR filetype:pptx)"),
        D("Документы", "С пометкой «для служебного пользования»", "site:{d} (\"для служебного пользования\" OR \"конфиденциально\" OR \"confidential\")"),
        D("Админки и логины", "Админка", "site:{d} (inurl:admin OR inurl:administrator)"),
        D("Админки и логины", "Страницы входа", "site:{d} (inurl:login OR inurl:signin OR inurl:auth OR intitle:\"вход\")"),
        D("Админки и логины", "WordPress", "site:{d} (inurl:wp-admin OR inurl:wp-login)"),
        D("Админки и логины", "Панели управления", "site:{d} (inurl:dashboard OR inurl:panel OR inurl:cpanel OR inurl:bitrix/admin)"),
        D("Админки и логины", "phpMyAdmin", "site:{d} (intitle:phpMyAdmin OR inurl:phpmyadmin)"),
        D("Открытые каталоги", "Листинги папок", "site:{d} intitle:\"index of\""),
        D("Открытые каталоги", "Parent directory", "site:{d} intitle:\"index of\" \"parent directory\""),
        D("Открытые каталоги", "Загрузки и бэкапы в листингах", "site:{d} intitle:\"index of\" (uploads OR backup OR files)"),
        D("Конфиги и бэкапы", "Файлы окружения и конфиги", "site:{d} (ext:env OR ext:ini OR ext:conf OR ext:cfg OR ext:config)"),
        D("Конфиги и бэкапы", "Дампы баз", "site:{d} (ext:sql OR ext:dump OR ext:db OR ext:sqlite)"),
        D("Конфиги и бэкапы", "Бэкапы и архивы", "site:{d} (ext:bak OR ext:old OR ext:backup OR ext:zip OR ext:tar OR ext:gz OR ext:rar)"),
        D("Конфиги и бэкапы", "Логи", "site:{d} (ext:log OR inurl:logs)"),
        D("Конфиги и бэкапы", "Папка .git", "site:{d} (inurl:\".git\" OR intitle:\"index of\" \".git\")"),
        D("Конфиги и бэкапы", "Настройки YAML/JSON/XML", "site:{d} (ext:yml OR ext:yaml OR ext:json OR ext:xml) inurl:config"),
        D("Конфиги и бэкапы", "phpinfo и ошибки", "site:{d} (intitle:phpinfo OR \"Fatal error\" OR \"Warning: mysql\")"),
        D("Поддомены", "Все поддомены, кроме www", "site:*.{d} -site:www.{d}"),
        D("Поддомены", "Поддомены второго уровня", "site:*.*.{d}"),
        D("Поддомены", "Тестовые и dev", "site:*.{d} (inurl:dev OR inurl:test OR inurl:stage OR inurl:staging OR inurl:beta)"),
    )
    val GROUPS = listOf("Документы", "Админки и логины", "Открытые каталоги", "Конфиги и бэкапы", "Поддомены")

    /** A domain from a phrase or field (also a URL): its host without www; null for a person, a phone, an email, an IP. */
    fun target(s0: String): String? {
        val s = s0.trim().trim('«', '»', '"', ' ', ',').replace(Regex("\\s+точка\\s+"), ".")
        val t = FullRecon.target(s) ?: return null
        if (t.kind == "ip") return null
        return t.host.removePrefix("www.")
    }

    fun build(domain: String): List<D> = T.map { it.copy(q = it.q.replace("{d}", domain)) }

    fun url(engine: String, q: String): String {
        val e = URLEncoder.encode(q, "UTF-8")
        return when (engine.lowercase()) {
            "yandex", "яндекс" -> "https://yandex.ru/search/?text=$e"
            "duckduckgo", "ddg" -> "https://duckduckgo.com/?q=$e"
            else -> "https://www.google.com/search?q=$e"
        }
    }

    fun json(domain: String): JSONObject {
        val all = build(domain)
        val groups = JSONArray()
        for (g in GROUPS) groups.put(JSONObject().put("name", g).put("items", JSONArray(all.filter { it.group == g }.map {
            JSONObject().put("title", it.title).put("q", it.q) })))
        return JSONObject().put("domain", domain).put("count", all.size).put("groups", groups).put("warn", WARN)
    }

    fun speech(domain: String, warnFirst: Boolean): String =
        (if (warnFirst) "$WARN " else "") + "Собрал ${T.size} ${word(T.size)} для $domain в пяти группах, сэр. Они на экране, откройте нужный."

    private fun word(n: Int): String { val a = n % 100; val b = n % 10
        return if (a in 11..14) "запросов" else if (b == 1) "запрос" else if (b in 2..4) "запроса" else "запросов" }
}

object PhotoMeta {
    const val FACE_NOTE = "Не используйте для поиска людей по лицу."
    const val PICK_SAY = "Выберите фото, сэр."
    val GEO_CHECKLIST = listOf(
        "Знаки и указатели: язык, шрифт, цвет фона, единицы (км или мили)",
        "Язык вывесок и рекламы, домены и телефоны на вывесках",
        "Сторона движения и где руль у машин",
        "Номера машин: форма, цвет, флаг или код страны",
        "Растительность, рельеф, почва, погода",
        "Розетки и вилки, если видны в помещении",
        "Архитектура: крыши, окна, заборы, столбы и провода",
        "Разметка дорог: цвет боковых и центральных линий",
        "Солнце и тени: сторона света и время дня",
    )

    /**
     * A JPEG without metadata: drops APP1 (EXIF with GPS, XMP), APP3–APP13, APP15 (IPTC, maker notes) and comments,
     * keeps the picture, APP0 (JFIF), the ICC colour profile and the Adobe marker. Null when it is not a well-formed JPEG.
     */
    fun stripJpeg(b: ByteArray): ByteArray? {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return null
        val out = ByteArrayOutputStream(b.size)
        out.write(0xFF); out.write(0xD8)
        var i = 2
        while (i + 1 < b.size) {
            if (b[i] != 0xFF.toByte()) return null
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xD9) { out.write(b, i, 2); return out.toByteArray() }
            if (m in 0xD0..0xD7 || m == 0x01) { out.write(b, i, 2); i += 2; continue }
            if (i + 3 >= b.size) return null
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > b.size) return null
            val keep = when (m) {
                in 0xE1..0xEF -> (m == 0xE2 && starts(b, i + 4, "ICC_PROFILE")) || (m == 0xEE && starts(b, i + 4, "Adobe"))
                0xFE -> false
                else -> true
            }
            if (keep) out.write(b, i, 2 + len)
            i += 2 + len
            if (m == 0xDA) { out.write(b, i, b.size - i); return out.toByteArray() }
        }
        return null
    }

    private fun starts(b: ByteArray, at: Int, s: String): Boolean {
        val x = s.toByteArray(Charsets.US_ASCII)
        if (at + x.size > b.size) return false
        for (k in x.indices) if (b[at + k] != x[k]) return false
        return true
    }

    /** True when the bytes still hold an EXIF or XMP block. */
    fun hasMeta(b: ByteArray): Boolean {
        val s = String(b, Charsets.ISO_8859_1)
        return "Exif\u0000\u0000" in s || "http://ns.adobe.com/xap/" in s
    }

    /** 2–3 facts for the voice, from what was read. */
    fun speech(w: Int, h: Int, date: String, camera: String, gps: Boolean): String {
        val p = mutableListOf<String>()
        if (date.isNotEmpty()) p += "снято $date"
        if (camera.isNotEmpty()) p += "камера $camera"
        p += if (gps) "есть геометка" else "геометки нет"
        val head = if (w > 0 && h > 0) "Фото $w на $h" else "Фото"
        return "$head: ${p.joinToString(", ")}. Подробности и поиск по картинке на экране, сэр."
    }

    /** «2024:03:12 18:05:11» -> «12.03.2024 18:05». */
    fun exifDate(s: String?): String {
        val m = Regex("^(\\d{4}):(\\d{2}):(\\d{2})[ T](\\d{2}):(\\d{2})").find(s?.trim() ?: return "") ?: return s?.trim().orEmpty()
        val (y, mo, d, hh, mm) = m.destructured
        if (y == "0000") return ""
        return "$d.$mo.$y $hh:$mm"
    }
}
