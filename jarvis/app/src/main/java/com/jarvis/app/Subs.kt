package com.jarvis.app

/** 7.5: «найди поддомены example.com». One passive request to crt.sh (certificate transparency), no key, no scanning. */
object Subs {
    private val HOST = "((?:[a-z0-9](?:[a-z0-9\\-]*[a-z0-9])?\\.)+[a-z]{2,24})(?:/\\S*)?"
    private val R = Regex("^(?:найди |покажи |дай |проверь )?(?:все )?поддомены(?: сайта| домена| у| для)?\\s+(?:https?://)?(?:www\\.)?$HOST$")

    fun parse(t: String): String? {
        val s = t.trim().trim('?', '!', '.', ' ').lowercase().replace('ё', 'е')
        return R.matchEntire(s)?.groupValues?.get(1)
    }

    const val OFFLINE = "Для поиска поддоменов нужен интернет, сэр."
    const val FAIL = "Источник сертификатов не ответил, сэр."

    fun speech(host: String, names: List<String>, total: Int): String {
        val subs = names.filter { it != host }
        if (total == 0 || subs.isEmpty()) return "Поддоменов $host в сертификатах не нашлось, сэр."
        val first = subs.take(5).joinToString(", ") { it.removeSuffix(".$host") }
        return "У $host в сертификатах поддоменов: ${subs.size}. Например: $first, сэр."
    }
}
