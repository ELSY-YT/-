package com.jarvis.app

/** 6.0: «как по-английски привет», «переведи на немецкий где вокзал». Plain Kotlin (JVM-tested); online part is MyMemory, no key. */
object Translate {
    /** name stems (after «по », «на ») -> ISO code */
    private val LANGS = listOf(
        "английск" to "en", "немецк" to "de", "французск" to "fr", "испанск" to "es", "итальянск" to "it",
        "турецк" to "tr", "китайск" to "zh", "японск" to "ja", "польск" to "pl", "португальск" to "pt",
        "украинск" to "uk", "русск" to "ru", "корейск" to "ko", "арабск" to "ar")
    val NAMES = mapOf("en" to "английски", "de" to "немецки", "fr" to "французски", "es" to "испански", "it" to "итальянски",
        "tr" to "турецки", "zh" to "китайски", "ja" to "японски", "pl" to "польски", "pt" to "португальски", "uk" to "украински",
        "ru" to "русски", "ko" to "корейски", "ar" to "арабски")
    private const val LG = "([а-я]+)"
    private val R1 = Regex("^(?:как будет |как сказать |как правильно сказать |как)\\s*(?:по |на )$LG(?: языке)?[ ,:]+(.{2,120})$")
    private val R2 = Regex("^(?:как будет |как сказать |как правильно сказать |как )(.{2,120}?) (?:по |на )$LG(?: языке)?$")
    private val R3 = Regex("^(?:переведи|перевести|переведите|переводи)(?: мне)?(?: на| по) $LG(?: язык)?[ ,:]+(.{2,120})$")
    private val R4 = Regex("^(?:переведи|переведите)(?: мне)? (.{2,120}?) (?:на|по) $LG(?: язык)?$")

    private fun code(w: String): String? = LANGS.firstOrNull { w.startsWith(it.first) }?.second

    /** v = "target|text" or null. A lone «как по-русски» word like «как на улице» is not matched: the language word must be known. */
    fun parse(t: String): String? {
        R1.find(t)?.let { m -> code(m.groupValues[1])?.let { return it + "|" + m.groupValues[2].trim() } }
        R3.find(t)?.let { m -> code(m.groupValues[1])?.let { return it + "|" + m.groupValues[2].trim() } }
        R4.find(t)?.let { m -> code(m.groupValues[2])?.let { return it + "|" + m.groupValues[1].trim() } }
        R2.find(t)?.let { m -> code(m.groupValues[2])?.let { return it + "|" + m.groupValues[1].trim() } }
        return null
    }

    /** Source language: Cyrillic text -> ru, otherwise en (so «как по-русски hello» works). */
    fun source(text: String, target: String): String {
        val cyr = text.any { it in 'а'..'я' || it in 'А'..'Я' }
        return if (cyr) "ru" else if (target == "ru") "en" else "ru"
    }

    fun say(target: String, result: String) = "По-" + (NAMES[target] ?: target) + ": " + result + "."
}
