package com.jarvis.app

/** 6.6: режим «за рулём»: новые сообщения читаются вслух, ответ только голосом и после «да». Выключается голосом, прежние настройки возвращаются. */
object Drive {
    private val ON = Regex("^(?:джарвис )?(?:включи |запусти |давай )?(?:режим )?(?:я )?(?:за рулем|еду за рулём|в дороге)$|^(?:включи |запусти )режим (?:за рулем|в машине|вождения)$|^я (?:еду|поехал|за рулем)$")
    private val OFF = Regex("^(?:джарвис )?(?:(?:выключи|отключи|останови|закончи) режим (?:за рулем|в машине|вождения)|я приехал|приехали|я вышел из машины|(?:выключи|отключи) за рулём)$")

    /** "on" | "off" | null */
    fun parse(t: String): String? {
        val s = t.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
        return when { OFF.matches(s) -> "off"; ON.matches(s) -> "on"; else -> null }
    }

    /** What a read-aloud message gets after it: the way to answer without touching the phone. */
    fun hint(canReply: Boolean) = if (canReply) " Ответить? Скажите: «Джарвис, ответь» и текст." else ""

    fun onSay(readWasOn: Boolean, access: Boolean): String =
        "Режим за рулём включён, сэр. Новые сообщения буду читать вслух, отвечать — только после вашего «да»." +
            (if (access) "" else " Нужен доступ к уведомлениям: открою настройку.") + (if (readWasOn) "" else "")

    fun offSay() = "Режим за рулём выключен, сэр. Рад, что вы добрались."
}
