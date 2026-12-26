package com.jarvis.app

import org.json.JSONObject

/** 7.2: «какой у меня айпи», «что видно обо мне в сети», «работает ли впн». Only the user's own connection, one passive request (ip-api.com, no key). */
object MyNet {
    private val R = Regex("^(?:(?:скажи|покажи|узнай|подскажи)(?: мне)? )?(?:(?:какой|каков) (?:у меня |мой )?(?:внешний |публичный )?(?:айпи|ip|ай пи|ип)(?: адрес)?|(?:мой|покажи мой) (?:внешний |публичный )?(?:айпи|ip|ай пи)(?: адрес)?|что (?:видно|видят|известно|знают) (?:обо мне|про меня) (?:в сети|в интернете|сайты)|(?:работает|включен|включён|виден) ли (?:у меня )?(?:впн|vpn)|я (?:сейчас )?(?:под|через) (?:впн|vpn)\\??|(?:проверь|проверка) (?:мой )?(?:впн|vpn|мой айпи|мой ip))$")

    fun parse(t: String): String? = if (R.matches(t.trim().trim('?', '!', '.', ' ').lowercase().replace('ё', 'е'))) "me" else null

    const val OFFLINE = "Для этого нужен интернет, сэр."
    const val FAIL = "Не получилось узнать внешний адрес, сэр."

    /** ip-api JSON -> spoken answer; null when the service did not give a usable reply. */
    fun speech(j: JSONObject): String? {
        if (j.optString("status") != "success") return null
        val ip = j.optString("query"); if (ip.isBlank()) return null
        val where = listOf(j.optString("city"), j.optString("country")).filter { it.isNotBlank() }.joinToString(", ")
        val isp = j.optString("isp")
        val vpn = j.optBoolean("proxy") || j.optBoolean("hosting")
        val mob = j.optBoolean("mobile")
        val head = "Ваш внешний адрес $ip" + (if (where.isNotEmpty()) ", сайты видят вас в месте: $where" else "") + (if (isp.isNotBlank()) ", провайдер $isp" else "") + "."
        val tail = when { vpn -> " Похоже на VPN или прокси." ; mob -> " Это мобильная сеть." ; else -> " Признаков VPN нет." }
        return head + tail
    }
}
