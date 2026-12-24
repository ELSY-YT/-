package com.jarvis.app

import org.json.JSONArray
import java.io.File

/** «Добавь молоко в покупки» / «что купить»: a small local shopping list, no model. Plain Kotlin: tested on the JVM. */
class ShopList(private val file: File?) {
    private val items = mutableListOf<String>()
    init { load() }

    companion object { const val MAX = 100 }

    @Synchronized fun all(): List<String> = items.toList()

    private fun same(a: String, b: String): Boolean {
        val x = MemStore.words(a); val y = MemStore.words(b)
        if (x.isEmpty() || y.isEmpty()) return Brain.norm(a) == Brain.norm(b)
        return x.all { w -> y.any { MemStore.same(w, it) } } || y.all { w -> x.any { MemStore.same(w, it) } }
    }

    /** True when some item matches the phrase («молоко» ≈ «молока»). */
    @Synchronized fun has(q: String): Boolean = items.any { same(q, it) }

    /** Adds the items, skipping ones already there. Returns the ones really added. */
    @Synchronized fun add(list: List<String>): List<String> {
        val added = mutableListOf<String>()
        for (raw in list) {
            val t = raw.trim().trim(',', '.', '!', '?', ';', ' ').take(80)
            if (t.isEmpty() || items.any { same(it, t) }) continue
            items.add(t); added.add(t)
        }
        while (items.size > MAX) items.removeAt(0)
        if (added.isNotEmpty()) save()
        return added
    }

    /** Removes the matching items; returns how many went. */
    @Synchronized fun remove(list: List<String>): Int {
        val before = items.size
        for (q in list) items.removeAll { same(q, it) }
        if (items.size != before) save()
        return before - items.size
    }

    @Synchronized fun clear(): Int { val n = items.size; items.clear(); save(); return n }

    private fun count(n: Int): String {
        val m = n % 100; val l = n % 10
        return "$n " + if (m in 11..14) "позиций" else when (l) { 1 -> "позиция"; 2, 3, 4 -> "позиции"; else -> "позиций" }
    }

    @Synchronized fun say(): String {
        if (items.isEmpty()) return "Список покупок пуст."
        val l = items.toList()
        val body = if (l.size == 1) l[0] else l.dropLast(1).joinToString(", ") + " и " + l.last()
        return "В списке покупок ${count(l.size)}: $body."
    }

    @Synchronized fun total(): Int = items.size
    fun countWord(n: Int) = count(n)

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        runCatching { val a = JSONArray(f.readText()); for (i in 0 until a.length()) items.add(a.getString(i)) }
    }

    private fun save() { val f = file ?: return; runCatching { f.parentFile?.mkdirs(); f.writeText(JSONArray(items).toString()) } }
}
