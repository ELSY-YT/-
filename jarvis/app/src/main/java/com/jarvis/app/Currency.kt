package com.jarvis.app

import java.util.Locale

/** 5.8: «сколько стоит доллар», «100 евро в рублях». Plain Kotlin (tested on the JVM); rates come from cbr-xml-daily.ru. */
object Currency {
    /** [one, two-four, five+] forms. */
    private val NAMES = mapOf(
        "RUB" to listOf("рубль", "рубля", "рублей"), "USD" to listOf("доллар", "доллара", "долларов"),
        "EUR" to listOf("евро", "евро", "евро"), "CNY" to listOf("юань", "юаня", "юаней"),
        "GBP" to listOf("фунт стерлингов", "фунта стерлингов", "фунтов стерлингов"), "JPY" to listOf("иена", "иены", "иен"),
        "KZT" to listOf("тенге", "тенге", "тенге"), "UAH" to listOf("гривна", "гривны", "гривен"),
        "TRY" to listOf("лира", "лиры", "лир"), "CHF" to listOf("франк", "франка", "франков"),
        "BYN" to listOf("белорусский рубль", "белорусских рубля", "белорусских рублей"))

    fun code(w: String): String? = when {
        w.startsWith("рубл") || w.startsWith("руб") && w.length <= 5 -> "RUB"
        w.startsWith("доллар") || w.startsWith("бакс") -> "USD"
        w.startsWith("евро") -> "EUR"
        w.startsWith("юан") -> "CNY"
        w.startsWith("фунт") -> "GBP"
        w.startsWith("иен") || w.startsWith("йен") -> "JPY"
        w.startsWith("тенге") -> "KZT"
        w.startsWith("гривн") -> "UAH"
        w.startsWith("лир") -> "TRY"
        w.startsWith("франк") -> "CHF"
        else -> null
    }

    private const val W = "([а-я]+(?: стерлингов)?)"
    private val NUM = "(\\d+(?: \\d{3})*(?: \\d+)?)"
    private val R_CONV = Regex("^(?:сколько (?:будет|это|получится) |переведи |посчитай )?(\\d+(?:[.,]\\d+)?) $W (?:в|на|это сколько в) $W$")
    private val R_HOWMUCH = Regex("^(?:сколько (?:стоит|сейчас стоит|нынче стоит) |какой (?:сейчас )?курс |курс |почем )(?:один |1 )?$W(?: сейчас| сегодня)?(?: к рублю| в рублях)?$")
    private val R_RUBLES = Regex("^сколько (?:рублей|руб) (?:в|будет в) (\\d+(?:[.,]\\d+)?) $W$")

    /** v = "amount|FROM|TO" or null. */
    fun parse(t: String): String? {
        R_CONV.find(t)?.let { m ->
            val a = code(m.groupValues[2]) ?: return null; val b = code(m.groupValues[3]) ?: return null
            if (a == b) return null
            return m.groupValues[1].replace(',', '.') + "|" + a + "|" + b
        }
        R_RUBLES.find(t)?.let { m -> val a = code(m.groupValues[2]) ?: return null
            if (a == "RUB") return null
            return m.groupValues[1].replace(',', '.') + "|" + a + "|RUB" }
        R_HOWMUCH.find(t)?.let { m -> val a = code(m.groupValues[1]) ?: return null
            if (a == "RUB") return null
            return "1|$a|RUB" }
        return null
    }

    /** rub: units of RUB per one unit of the currency. */
    fun convert(amount: Double, from: String, to: String, rub: Map<String, Double>): Double? {
        val f = if (from == "RUB") 1.0 else rub[from] ?: return null
        val g = if (to == "RUB") 1.0 else rub[to] ?: return null
        return amount * f / g
    }

    private fun plural(code: String, x: Double): String {
        val n = NAMES[code] ?: return code
        if (x != Math.floor(x)) return n[1]
        val i = x.toLong(); val m10 = i % 10; val m100 = i % 100
        return if (m10 == 1L && m100 != 11L) n[0] else if (m10 in 2..4 && m100 !in 12..14) n[1] else n[2]
    }

    fun fmt(x: Double): String {
        val s = if (x >= 100) String.format(Locale.US, "%.0f", x) else String.format(Locale.US, "%.2f", x)
        val r = if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
        val (ip, fp) = if (r.contains('.')) r.substringBefore('.') to r.substringAfter('.') else r to ""
        val g = ip.reversed().chunked(3).joinToString(" ").reversed()
        return if (fp.isEmpty()) g else "$g,$fp"
    }

    fun say(amount: Double, from: String, to: String, rub: Map<String, Double>, note: String): String {
        val r = convert(amount, from, to, rub) ?: return "Курса для этой валюты у меня нет."
        val a = if (amount == Math.floor(amount)) fmt(amount) else fmt(amount)
        return "$a ${plural(from, amount)} — это ${fmt(r)} ${plural(to, Math.round(r * 100) / 100.0)}$note."
    }
}
