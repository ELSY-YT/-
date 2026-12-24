package com.jarvis.app

import java.util.Locale

/** 5.9: «какая погода», «будет ли дождь завтра», «погода в Казани». Plain Kotlin (tested on the JVM); data from open-meteo.com, no key. */
object Weather {
    private val CITY = "(?: в (?:городе )?([а-яa-z][а-яa-z -]{1,30}?))?"
    private val DAY = "(?: (сегодня|завтра|послезавтра))?"
    private val R_W = Regex("^(?:какая |какой |скажи |расскажи про |узнай )?(?:сейчас |сегодня |завтра )?(?:погода|прогноз погоды)$CITY$DAY(?: сейчас| на улице)?$")
    private val R_W2 = Regex("^(?:какая |скажи |расскажи про )?(?:погода|прогноз)(?: на)? (сегодня|завтра|послезавтра)$CITY$")
    private val R_RAIN = Regex("^(?:а )?(?:будет ли|будут ли|ожидается ли) (дождь|снег|осадки|гроза)$DAY$CITY$|^(?:а )?(?:будет|ожидается) (дождь|снег|осадки)$DAY$CITY$")
    private val R_UMB = Regex("^(?:нужен ли|брать ли|надо ли брать) (?:мне )?(зонт|зонтик)$DAY$CITY$")
    private val R_TEMP = Regex("^(?:сколько градусов|какая температура|какая сейчас температура|сколько сейчас градусов)(?: сейчас)?(?: на улице| за окном| на дворе)?$CITY$")
    private val R_COLD = Regex("^(?:холодно|тепло|жарко) ли (?:сейчас )?(?:на улице|за окном)$CITY$")

    private fun day(w: String): Int = when (w) { "завтра" -> 1; "послезавтра" -> 2; else -> 0 }

    /** v = "kind|day|city"; kind: w (forecast), rain, umb, temp. */
    fun parse(t: String): String? {
        R_W2.find(t)?.let { m -> return "w|" + day(m.groupValues[1]) + "|" + city(m.groupValues[2]) }
        R_W.find(t)?.let { m ->
            val d = if (m.groupValues[2].isNotEmpty()) day(m.groupValues[2]) else if (t.contains("завтра")) 1 else 0
            return "w|$d|" + city(m.groupValues[1]) }
        R_RAIN.find(t)?.let { m ->
            val g = m.groupValues
            val (what, d, c) = if (g[1].isNotEmpty()) Triple(g[1], g[2], g[3]) else Triple(g[4], g[5], g[6])
            return "rain:" + what + "|" + day(d) + "|" + city(c) }
        R_UMB.find(t)?.let { m -> return "rain:дождь|" + day(m.groupValues[2]) + "|" + city(m.groupValues[3]) }
        R_TEMP.find(t)?.let { m -> return "temp|0|" + city(m.groupValues[1]) }
        R_COLD.find(t)?.let { m -> return "temp|0|" + city(m.groupValues[1]) }
        return null
    }

    private fun city(c: String) = c.trim().replace(Regex("\\s+(сегодня|завтра|послезавтра|сейчас)$"), "")

    /** Candidate nominative spellings for a city said in a case form («в Казани» → Казань, Казан). */
    fun candidates(c: String): List<String> {
        val s = c.trim()
        val out = LinkedHashSet<String>()
        out.add(s)
        val l = s.lowercase()
        if (l.length > 3) {
            val stem = s.dropLast(1)
            when {
                l.endsWith("е") -> { out.add(stem + "а"); out.add(stem + "ь"); out.add(stem) }
                l.endsWith("и") -> { out.add(stem + "ь"); out.add(stem + "а"); out.add(stem + "я"); out.add(stem) }
                l.endsWith("у") -> { out.add(stem + "а"); out.add(stem); out.add(stem + "ь") }
                l.endsWith("ы") -> { out.add(stem + "а"); out.add(stem) }
                l.endsWith("ой") || l.endsWith("ом") -> { out.add(s.dropLast(2) + "а"); out.add(s.dropLast(2)) }
            }
        }
        return out.toList()
    }

    fun desc(code: Int): String = when (code) {
        0 -> "ясно"; 1 -> "малооблачно"; 2 -> "переменная облачность"; 3 -> "пасмурно"
        45, 48 -> "туман"
        51, 53, 55, 56, 57 -> "морось"
        61, 63, 80, 81 -> "дождь"; 65, 82 -> "сильный дождь"; 66, 67 -> "ледяной дождь"
        71, 73, 77, 85 -> "снег"; 75, 86 -> "сильный снег"
        95, 96, 99 -> "гроза"
        else -> "облачно"
    }

    fun isRain(code: Int) = code in 51..67 || code in 80..82 || code >= 95
    fun isSnow(code: Int) = code in 71..77 || code in 85..86

    private fun deg(x: Double): String {
        val r = Math.round(x).toInt()
        val n = Math.abs(r); val m10 = n % 10; val m100 = n % 100
        val w = if (m10 == 1 && m100 != 11) "градус" else if (m10 in 2..4 && m100 !in 12..14) "градуса" else "градусов"
        return (if (r < 0) "минус $n" else if (r == 0) "0" else "$r") + " " + w
    }

    private fun place(city: String) = if (city.isEmpty()) "" else " ($city)"
    private fun dayWord(d: Int) = when (d) { 1 -> "завтра"; 2 -> "послезавтра"; else -> "сегодня" }

    /** All numbers are plain doubles so the JVM test needs no JSON. */
    fun say(kind: String, d: Int, city: String, nowT: Double, feels: Double, nowCode: Int, wind: Double,
            tMax: Double, tMin: Double, code: Int, pop: Int, note: String): String {
        val p = place(city)
        return when {
            kind == "temp" -> "Сейчас ${deg(nowT)}$p, ощущается как ${deg(feels)}, ${desc(nowCode)}$note."
            kind.startsWith("rain") -> {
                val what = kind.substringAfter(':')
                val wet = if (what == "снег") isSnow(code) else isRain(code) || isSnow(code)
                val head = if (wet) "Да, ${dayWord(d)}$p ожидается ${desc(code)}" else "Нет, ${dayWord(d)}$p без осадков по прогнозу"
                "$head, вероятность осадков до $pop%$note."
            }
            d == 0 -> "Сейчас${p} ${deg(nowT)}, ощущается как ${deg(feels)}, ${desc(nowCode)}, ветер ${Math.round(wind)} м/с. Днём до ${deg(tMax)}, ночью ${deg(tMin)}, осадки до $pop%$note."
            else -> "${dayWord(d).replaceFirstChar { it.uppercase() }}$p ${desc(code)}, днём ${deg(tMax)}, ночью ${deg(tMin)}, осадки до $pop%$note."
        }
    }
}
