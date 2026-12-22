package com.jarvis.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Instant commands (Brain.rule) must stay instant, unambiguous and never throw. Runs on the JVM in CI, no phone needed. */
class BrainRuleTest {
    private val dir: File = Files.createTempDirectory("jarvis").toFile()
    private val brain = Brain(CommandStore(File(dir, "commands.json")))

    private fun r(s: String): String? = brain.rule(s)?.let { "${it.a} ${it.v}".trim() }
    private fun eq(phrase: String, want: String?) = assertEquals("«$phrase»", want, r(phrase))

    @Test fun time_and_date() {
        eq("время", "time"); eq("который час", "time"); eq("сколько времени", "time"); eq("сколько время", "time")
        eq("скажи который час", "time"); eq("скажи время", "time"); eq("Который час, пожалуйста?", "time"); eq("ну слушай, который час", "time")
        eq("какое сегодня число", "time date"); eq("какой сегодня день", "time date"); eq("дата", "time date"); eq("какое число", "time date")
    }

    @Test fun timers() {
        eq("таймер на 5 минут", "timer 5"); eq("поставь таймер на 10 мин", "timer 10"); eq("таймер 3", "timer 3")
        eq("таймер на пять минут", "timer 5"); eq("таймер на двадцать пять минут", "timer 25"); eq("таймер на минуту", "timer 1")
        eq("таймер на 30 секунд", "timer 30s"); eq("таймер на 90 секунд", "timer 90s"); eq("таймер на 120 секунд", "timer 2")
        eq("таймер на час", "timer 60"); eq("таймер на 2 часа", "timer 120"); eq("таймер на полчаса", "timer 30")
        eq("таймер на 1 час 30 минут", "timer 90"); eq("таймер на полтора часа", "timer 90"); eq("таймер на 2 минуты 30 секунд", "timer 150s")
        eq("засеки 5 минут", "timer 5"); eq("включи таймер на 3 минуты", "timer 3")
        // "время" must not steal a timer, and a timer phrase without a length must not become a timer
        assertNull(r("таймер на время")); eq("отмени таймер", "clock cancel_timer"); eq("покажи таймеры", "clock timers"); eq("таймер", "clock timers")
    }

    @Test fun alarms() {
        eq("будильник на 7:30", "alarm 07:30"); eq("поставь будильник на 7 30", "alarm 07:30"); eq("разбуди меня в 6:05", "alarm 06:05")
        eq("будильник на 7", "alarm 07:00"); eq("будильник на 7 часов", "alarm 07:00"); eq("разбуди меня в 7 утра", "alarm 07:00")
        eq("будильник на 9 вечера", "alarm 21:00"); eq("будильник на семь тридцать", "alarm 07:30"); eq("разбуди меня завтра в 8", "alarm 08:00")
        eq("будильник на 7 часов 15 минут", "alarm 07:15"); assertNull(r("будильник на 25:00"))
        eq("покажи будильники", "clock alarms"); eq("будильник", "clock alarms")
    }

    @Test fun volume_brightness() {
        eq("громкость 50", "volume 50"); eq("громкость на 40 процентов", "volume 40"); eq("громкость 22 процента", "volume 22")
        eq("громкость пятьдесят", "volume 50"); eq("звук на 150", "volume 100")
        eq("громче", "volume up"); eq("сделай погромче", "volume up"); eq("еще громче", "volume up"); eq("увеличь громкость", "volume up")
        eq("тише", "volume down"); eq("сделай потише", "volume down"); eq("уменьши звук", "volume down")
        eq("максимальная громкость", "volume 100"); eq("громкость на максимум", "volume 100"); eq("сделай звук на полную", "volume 100")
        eq("минимальная громкость", "volume 5"); eq("выключи звук", "volume mute"); eq("беззвучный режим", "volume mute")
        eq("яркость 70", "brightness 70"); eq("яркость на максимум", "brightness 100"); eq("сделай яркость максимальной", "brightness 100")
        eq("минимальная яркость", "brightness 5"); eq("сделай экран поярче", "brightness up"); eq("темнее", "brightness down")
    }

    @Test fun flashlight_media_dnd() {
        eq("фонарик", "flashlight on"); eq("включи фонарик", "flashlight on"); eq("выключи свет", "flashlight off"); eq("погаси фонарик", "flashlight off")
        eq("пауза", "media pause"); eq("стоп", "media pause"); eq("играй", "media play"); eq("следующий трек", "media next"); eq("предыдущая песня", "media prev")
        eq("включи музыку", "media play")
        eq("включи не беспокоить", "dnd on"); eq("не беспокоить", "dnd on"); eq("выключи режим не беспокоить", "dnd off")
    }

    @Test fun apps_settings_links() {
        eq("открой ютуб", "open_app ютуб"); eq("запусти телеграм", "open_app телеграм"); eq("открой камеру", "open_app камеру")
        eq("открой настройки", "settings all"); eq("настройки wifi", "settings wifi"); eq("открой настройки батареи", "settings battery")
        eq("включи вайфай", "settings wifi"); eq("настройки дисплея", "settings display")
        eq("открой сайт example.com", "open_url example.com"); eq("открой youtube.com", "open_url youtube.com")
        eq("открой сайт example точка com", "open_url example.com"); eq("открой сайт госуслуги.рф", "open_url госуслуги.рф")
        eq("загугли рецепт блинов", "browser_search рецепт блинов"); eq("позвони маме", "dial маме"); eq("набери номер 112", "dial 112")
        // these words are not app names
        assertTrue(r("включи таймер")?.startsWith("open_app") != true); assertTrue(r("открой будильник")?.startsWith("open_app") != true)
        eq("сколько заряда", "battery"); eq("какой заряд батареи", "battery"); assertTrue(r("включи режим экономии батареи") != "battery")
    }

    @Test fun calculator_and_chance() {
        eq("сколько будет 12 умножить на 3", "say 36"); eq("посчитай 5 плюс 7 минус 2", "say 10"); eq("сколько будет 2+2", "say 4")
        eq("сколько будет пять плюс семь", "say 12"); eq("сколько будет 2,5 умножить на 2", "say 5"); eq("сколько будет 10 разделить на 4", "say 2,5")
        eq("сколько будет 20 процентов от 300", "say 60"); eq("сколько будет 7 разделить на 0", "say Делить на ноль нельзя.")
        eq("скажи сколько будет 2 плюс 2", "say 4"); eq("сколько будет минус 5 плюс 3", "say -2")
        assertNull(brain.calc("сколько времени")); assertNull(brain.calc("сколько стоит биткоин"))
        val n = r("случайное число от 1 до 10")!!.removePrefix("say ").toInt(); assertTrue(n in 1..10)
        val m = r("случайное число от 10 до 1")!!.removePrefix("say ").toInt(); assertTrue(m in 1..10)
        assertTrue(r("подбрось монетку")!!.startsWith("say ")); assertTrue(r("брось кубик")!!.startsWith("say Выпало"))
    }

    @Test fun help_notes_screen() {
        eq("что ты умеешь", "help"); eq("помощь", "help"); eq("Джарвис, что ты умеешь?", "help")
        eq("какие есть команды", "help")
        eq("запиши заметку купить хлеб", "note купить хлеб"); eq("запомни ключи в ящике", "note ключи в ящике"); eq("прочитай заметки", "read_notes")
        eq("прочитай уведомления", "read_notifs"); eq("назад", "screen back"); eq("домой", "screen home"); eq("сделай скриншот", "screen screenshot")
        eq("скажи привет", "say привет"); eq("нажми на кнопку отправить", "tap отправить")
    }

    @Test fun split_keeps_free_text_and_instant_parts() {
        assertEquals(listOf("открой ютуб", "сделай громче"), brain.split("открой ютуб и сделай громче"))
        assertEquals(listOf("скажи время", "включи фонарик"), brain.split("скажи время и включи фонарик"))
        assertEquals(listOf("напиши Саше привет и как дела"), brain.split("напиши Саше привет и как дела"))
    }

    @Test fun chat_and_own_commands_still_route() {
        assertTrue(brain.isChat("привет")); assertTrue(brain.isChat("как дела"))
        assertTrue(!brain.isChat("включи фонарик")); assertTrue(!brain.isChat("что ты умеешь"))
        assertEquals("игровой режим", brain.match("включи игровой режим")?.name); assertEquals("режим сна", brain.match("режим сна")?.name)
        assertNull(r("включи игровой режим"))   // the user's command wins, rules leave it alone
    }

    @Test fun numbers_in_words() {
        assertEquals("5 минут", Brain.numify("пять минут")); assertEquals("25", Brain.numify("двадцать пять"))
        assertEquals("7 30", Brain.numify("семь тридцать")); assertEquals("120", Brain.numify("сто двадцать"))
        assertEquals("2026", Brain.numify("две тысячи двадцать шесть")); assertEquals("камера", Brain.deacc("камеру"))
    }

    @Test fun never_throws() {
        val junk = listOf("", " ", "?", "таймер на", "таймер на 99999999999 минут", "будильник на 99", "громкость 999999", "случайное число от 999999999 до 1",
            "сколько будет", "сколько будет * * *", "сколько будет 1/0", "скажи", "скажи скажи скажи время", "открой", "...", "джарвис",
            "звук на половину", "яркость", "проверь домен", "whois", "😀", "a".repeat(5000))
        for (s in junk) brain.rule(s)
        for (s in junk) brain.split(s)
        assertNotNull(Brain.HELP.firstOrNull())
    }
}
