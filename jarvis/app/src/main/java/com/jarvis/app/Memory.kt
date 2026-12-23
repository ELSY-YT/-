package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * «Запомни, что ключи в ящике» / «где ключи?» / «забудь про ключи»: a small local list of facts, no model.
 * Lookup is fuzzy over word starts (Russian endings change: «ключи» ≈ «ключей», «паспорт» ≈ «паспорта»). Plain Kotlin: tested on the JVM.
 */
class MemStore(private val file: File) {
    class Fact(val t: Long, val text: String)

    private val list = mutableListOf<Fact>()
    init { load() }

    companion object {
        const val MAX = 100
        private val STOP = setOf("где", "куда", "что", "чего", "о", "об", "про", "мои", "мой", "моя", "мое", "мне", "меня", "я", "ты", "вы",
            "это", "этот", "эта", "эти", "теперь", "сейчас", "лежат", "лежит", "находятся", "находится", "положил", "положила", "поставил",
            "поставила", "оставил", "оставила", "дел", "дела", "спрятал", "спрятала", "припарковал", "припарковала", "помнишь", "говорил",
            "говорила", "в", "во", "на", "под", "за", "у", "и", "а", "ли", "же", "там", "тут", "есть", "был", "была", "были", "то", "так",
            "ну", "уже", "всегда", "лежали", "стоит", "стоят", "свои", "свой", "свою", "моих", "моего", "мою")

        /** Content words of a phrase, lowercase, «ё» -> «е». */
        fun words(s: String): List<String> = Brain.norm(s).split(' ').filter { it.isNotEmpty() && it !in STOP }

        /** Same word in another case: a shared start of all but the last letter or two («ключи»/«ключей», «ящик»/«ящике»). */
        fun same(a: String, b: String): Boolean {
            if (a == b) return true
            val mn = minOf(a.length, b.length)
            if (mn < 3) return false
            val n = minOf(maxOf(3, mn - 1), 5)
            if (a.take(n) == b.take(n)) return true
            // a recognizer slip in a long word: «паспорт» / «паспарт»
            return mn >= 6 && Fuzzy.lev(a.take(6), b.take(6)) <= 1
        }

        private val ALL = setOf("все", "всё", "все что запомнил", "все что помнишь", "всю память", "память", "*")
    }

    @Synchronized fun all(): List<Fact> = list.toList()

    private fun score(q: List<String>, f: Fact): Int { val fw = words(f.text); return q.count { w -> fw.any { same(w, it) } } }

    /** The fact that best answers «где ключи», or null. Newer facts win a tie. */
    @Synchronized fun find(q: String): Fact? {
        val qs = words(q).distinct()
        if (qs.isEmpty()) return null
        var best: Fact? = null; var bs = 0
        for (f in list.asReversed()) { val s = score(qs, f); if (s > bs) { best = f; bs = s } }
        return if (bs >= maxOf(1, (qs.size + 1) / 2)) best else null
    }

    /** Saves a fact; a fact about the same thing replaces the old one («ключи на столе» after «ключи в ящике»). */
    @Synchronized fun put(text0: String, now: Long = System.currentTimeMillis()): String {
        val text = text0.trim().trim(',', '.', '!', '?', ':', ';', ' ').take(300)
        val subj = words(text).firstOrNull() ?: return ""
        list.removeAll { f -> words(f.text).firstOrNull()?.let { same(it, subj) } == true }
        list.add(Fact(now, text))
        while (list.size > MAX) list.removeAt(0)
        save()
        return text
    }

    /** «забудь про ключи» removes the matching facts, «забудь всё» clears. Returns how many were removed. */
    @Synchronized fun forget(q: String): Int {
        val n = Brain.norm(q)
        if (n in ALL || n.startsWith("все ") || n.startsWith("всё ")) { val k = list.size; list.clear(); save(); return k }
        val qs = words(q).distinct()
        if (qs.isEmpty()) return 0
        val need = maxOf(1, (qs.size + 1) / 2)
        val before = list.size
        list.removeAll { score(qs, it) >= need }
        if (list.size != before) save()
        return before - list.size
    }

    /** The ✕ next to a fact on the Commands screen: exactly that fact. */
    @Synchronized fun removeExact(text: String) { if (list.removeAll { it.text == text }) save() }

    /** «что ты помнишь» as one spoken line. */
    @Synchronized fun say(): String {
        if (list.isEmpty()) return "Пока я ничего не запоминал. Скажите, например: запомни, что ключи в ящике."
        val l = list.takeLast(8).reversed()
        return "Я помню: " + l.joinToString("; ") { it.text } + (if (list.size > 8) ". И ещё ${list.size - 8}." else ".")
    }

    @Synchronized fun toJson(): JSONArray = JSONArray(list.map { JSONObject().put("t", it.t).put("text", it.text) })

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); list.add(Fact(o.optLong("t"), o.optString("text"))) }
        }
    }

    private fun save() { runCatching { file.parentFile?.mkdirs(); file.writeText(toJson().toString()) } }
}

/** The last phrases the user said, newest last, kept in a small file for the «История» list. */
class History(private val file: File, private val max: Int = 30) {
    private val list = ArrayDeque<Pair<Long, String>>()
    init {
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); list.addLast(o.optLong("t") to o.optString("text")) }
        }
    }

    @Synchronized fun add(text: String, now: Long = System.currentTimeMillis()) {
        val t = text.trim().take(200)
        if (t.isEmpty()) return
        if (list.lastOrNull()?.second == t) list.removeLast()
        list.addLast(now to t)
        while (list.size > max) list.removeFirst()
        runCatching { file.parentFile?.mkdirs(); file.writeText(toJson().toString()) }
    }

    @Synchronized fun all(): List<String> = list.map { it.second }

    @Synchronized fun toJson(): JSONArray = JSONArray(list.map { JSONObject().put("t", it.first).put("text", it.second) })
}
