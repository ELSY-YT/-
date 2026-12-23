package com.jarvis.app

/**
 * Cuts a streamed model answer into sentences, so speech starts after the first sentence instead of the whole answer.
 * Feed it the whole text so far; it returns only the sentences finished since the last call. Plain Kotlin: tested on the JVM.
 */
class SentenceStream(private val maxSentences: Int = 3) {
    private var pos = 0
    var count = 0; private set
    val done: Boolean get() = count >= maxSentences

    fun update(full: String): List<String> {
        val out = ArrayList<String>()
        var i = pos
        while (i < full.length && !done) {
            val c = full[i]
            // a sentence ends at . ? ! … followed by a space or a new line ("3.5", "т.е." without a space never cut)
            if (c == '\n' || ((c == '.' || c == '?' || c == '!' || c == '…') && i + 1 < full.length && full[i + 1].isWhitespace())) {
                var e = i + 1
                while (e < full.length && full[e] in ".?!…") e++
                val s = full.substring(pos, e).trim()
                if (s.length >= 2 && s.any { it.isLetterOrDigit() }) { out.add(s); count++ }
                pos = e
                i = e
                continue
            }
            i++
        }
        return out
    }

    /** The unfinished tail when the model stops, or null when it was already said or the limit is reached. */
    fun finish(full: String): String? {
        if (done || pos >= full.length) return null
        val s = full.substring(pos).trim()
        pos = full.length
        if (s.isEmpty() || !s.any { it.isLetterOrDigit() }) return null
        count++
        return s
    }
}

/** Fuzzy names for «открой X» / «позвони X»: Levenshtein over Russian and Latin spellings («телеграмм» ≈ Telegram). */
object Fuzzy {
    private val TR = mapOf('а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh",
        'з' to "z", 'и' to "i", 'й' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
        'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya")

    /** "Телеграм" -> "telegram", "YouTube" -> "youtube": one Latin spelling to compare both alphabets. */
    fun latin(s: String) = s.lowercase().map { TR[it] ?: it.toString() }.joinToString("").replace(Regex("[^a-z0-9]"), "")

    fun lev(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun ratio(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return 0.0
        return 1.0 - lev(a, b).toDouble() / maxOf(a.length, b.length)
    }

    /** 0..1: how close a spoken name is to a label, by the whole label and by each of its words. */
    fun sim(q: String, label: String): Double {
        val qa = q.lowercase().replace('ё', 'е').trim(); val la = label.lowercase().replace('ё', 'е').trim()
        val ql = latin(qa); val ll = latin(la)
        var best = maxOf(ratio(qa, la), ratio(ql, ll))
        // "сбер" vs "СберБанк Онлайн", "саше" vs "Саша Петров": the closest word, a little less sure than the whole name
        if (' ' in la) for (w in la.split(' ').filter { it.length >= 3 }) best = maxOf(best, 0.95 * maxOf(ratio(qa, w), ratio(ql, latin(w))))
        return best
    }

    /** The closest label and how close it is, or null when nothing is near enough to even ask about. */
    fun best(q: String, labels: List<String>, min: Double = 0.55): Pair<String, Double>? {
        if (latin(q).length < 3 && q.trim().length < 3) return null
        return labels.distinct().map { it to sim(q, it) }.filter { it.second >= min }.maxByOrNull { it.second }
    }

    /** Sure enough to act without asking. */
    const val SURE = 0.8
}
