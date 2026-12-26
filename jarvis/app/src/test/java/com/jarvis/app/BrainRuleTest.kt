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

    @Test fun world_time() {
        val noon = java.time.Instant.parse("2026-12-23T12:00:00Z")
        assertEquals("В Токио сейчас 21:00.", brain.worldTime("который час в Токио", noon)?.replace(", уже завтра", "")?.replace(", ещё вчера", ""))
        assertTrue(brain.worldTime("сколько времени в Нью-Йорке", noon)!!.startsWith("В Нью-Йорке сейчас 07:00"))
        assertNull(brain.worldTime("который час в Урюпинске", noon)); assertNull(brain.worldTime("время", noon))
        assertTrue(r("который час в Лондоне")!!.startsWith("say В Лондоне сейчас"))
        assertTrue(r("скажи время в Париже")!!.startsWith("say В Париже сейчас"))
        eq("который час", "time")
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
        eq("запиши заметку купить хлеб", "note купить хлеб"); eq("запомни ключи в ящике", "mem_put ключи в ящике"); eq("прочитай заметки", "read_notes")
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

    @Test fun reminders() {
        eq("напомни через 10 минут выключить плиту", "remind in:600|выключить плиту")
        eq("напомни мне через час позвонить маме", "remind in:3600|позвонить маме")
        eq("напомни через пять минут проверить духовку", "remind in:300|проверить духовку")
        eq("напомни через полчаса что нужно выйти", "remind in:1800|нужно выйти")
        eq("напомни через 1 час 30 минут забрать посылку", "remind in:5400|забрать посылку")
        eq("напомни в 18:30 позвонить маме", "remind at:18:30|позвонить маме")
        eq("напомни в 7 вечера вынести мусор", "remind at:19:00|вынести мусор")
        eq("напомни завтра в 9 купить хлеб", "remind at+1:09:00|купить хлеб")
        eq("напомни завтра купить хлеб", "remind at+1:09:00|купить хлеб")
        eq("напомни выключить плиту через 10 минут", "remind in:600|выключить плиту")
        eq("напомни сходить в магазин через 2 часа", "remind in:7200|сходить в магазин")
        eq("Джарвис, напомни, пожалуйста, через 10 минут выключить плиту", "remind in:600|выключить плиту")
        eq("напомни через час проверить почту name@mail.ru", "remind in:3600|проверить почту name@mail.ru")   // 4.7: the text keeps the user's spelling
        assertTrue(r("напомни купить хлеб")!!.startsWith("ask напомни купить хлеб|Скажите, когда"))
        eq("покажи напоминания", "reminders list"); eq("мои напоминания", "reminders list"); eq("какие у меня напоминания", "reminders list")
        eq("отмени напоминания", "reminders cancel"); eq("удали все напоминания", "reminders cancel"); eq("отмени напоминание", "reminders cancel")
        assertEquals(listOf("напомни через 10 минут выключить плиту и позвонить маме"), brain.split("напомни через 10 минут выключить плиту и позвонить маме"))
        val c = java.util.Calendar.getInstance(); c.set(2026, 11, 22, 14, 0, 0); c.set(java.util.Calendar.MILLISECOND, 0)
        val now = c.timeInMillis
        assertEquals(now + 600_000, Brain.remindTime("in:600", now))
        assertEquals(now + (4 * 60 + 30) * 60_000L, Brain.remindTime("at:18:30", now))
        assertEquals(now + 22 * 3600_000L, Brain.remindTime("at:12:00", now))          // passed today -> tomorrow
        assertEquals(now + 19 * 3600_000L, Brain.remindTime("at+1:09:00", now))
        assertEquals("1 час 2 минуты 5 секунд", Brain.dur(3725)); assertEquals("1 минуту", Brain.dur(60, true)); assertEquals("0 секунд", Brain.dur(0))
    }

    @Test fun stopwatch_units_days() {
        eq("запусти секундомер", "stopwatch start"); eq("включи секундомер", "stopwatch start"); eq("засеки время", "stopwatch start")
        eq("стоп секундомер", "stopwatch stop"); eq("останови секундомер", "stopwatch stop"); eq("сколько прошло", "stopwatch elapsed")
        eq("сколько прошло времени", "stopwatch elapsed"); eq("секундомер", "stopwatch show"); eq("сбрось секундомер", "stopwatch reset")
        eq("переведи 10 км в мили", "say 10 километров — это 6,21 мили.")
        eq("сколько будет 5 миль в километрах", "say 5 миль — это 8,05 километра.")
        eq("сколько фунтов в 5 кг", "say 5 килограммов — это 11,02 фунта.")
        eq("переведи 2,5 кг в фунты", "say 2,5 килограмма — это 5,51 фунта.")
        eq("30 градусов цельсия в фаренгейты", "say 30 градусов Цельсия — это 86 градусов Фаренгейта.")
        eq("переведи минус 10 градусов цельсия в фаренгейты", "say -10 градусов Цельсия — это 14 градусов Фаренгейта.")
        eq("100 градусов по фаренгейту в цельсиях", "say 100 градусов Фаренгейта — это 37,78 градуса Цельсия.")
        eq("переведи 30 градусов в фаренгейты", "say 30 градусов Цельсия — это 86 градусов Фаренгейта.")
        eq("100 футов в метры", "say 100 футов — это 30,48 метра."); eq("сколько футов в 10 метрах", "say 10 метров — это 32,81 фута.")
        eq("3 литра в галлоны", "say 3 литра — это 0,79 галлона."); eq("сколько минут в 2 часах", "say 2 часа — это 120 минут.")
        eq("переведи 90 минут в часы", "say 90 минут — это 1,5 часа."); eq("скажи сколько будет 1 миля в метрах", "say 1 миля — это 1609,34 метра.")
        assertNull(brain.convert("сколько стоит 1 кг сахара")); assertNull(brain.convert("таймер на 5 минут"))
        eq("сколько дней до 31 декабря", "days_to 12-31"); eq("сколько дней до нового года", "days_to ny"); eq("сколько осталось до нового года", "days_to ny")
        eq("сколько дней осталось до 8 марта", "days_to 03-08"); eq("сколько дней до 31 февраля", "say Такой даты нет.")
        val d = java.time.LocalDate.of(2026, 12, 22)
        assertEquals("До 31 декабря осталось 9 дней.", Brain.daysSay(d, "12-31")); assertEquals("До Нового года осталось 10 дней.", Brain.daysSay(d, "ny"))
        assertEquals("До 23 декабря остался 1 день.", Brain.daysSay(d, "12-23")); assertEquals("22 декабря — это сегодня.", Brain.daysSay(d, "12-22"))
        assertEquals("До 21 декабря осталось 364 дня.", Brain.daysSay(d, "12-21"))
        // 3.8 rules stay as they were
        eq("таймер на 5 минут", "timer 5"); eq("будильник на 7 часов 15 минут", "alarm 07:15"); eq("сколько будет 20 процентов от 300", "say 60")
        eq("открой ютуб", "open_app ютуб"); assertTrue(r("запусти секундомер")?.startsWith("open_app") != true)
        assertEquals(listOf("сколько будет 2,5 умножить на 2"), brain.split("сколько будет 2,5 умножить на 2"))
        assertEquals(listOf("включи фонарик", "открой ютуб"), brain.split("включи фонарик, открой ютуб"))
    }

    @Test fun rel_date() {
        val d = java.time.LocalDate.of(2026, 12, 23)
        assertEquals("Завтра — четверг, 24 декабря.", brain.relDate("какой день недели завтра", d))
        assertEquals("Послезавтра — пятница, 25 декабря.", brain.relDate("какое число послезавтра", d))
        assertEquals("Вчера — вторник, 22 декабря.", brain.relDate("какой день был вчера", d))
        assertEquals("Через 10 дн. — суббота, 2 января.", brain.relDate("какое число будет через 10 дней", d))
        assertEquals("Через неделю — среда, 30 декабря.", brain.relDate("какой день недели через неделю", d))
        assertNull(brain.relDate("какой сегодня день", d)); assertNull(brain.relDate("таймер на 5 минут", d))
    }

    @Test fun cal_info() {
        val d = java.time.LocalDate.of(2026, 12, 23)
        assertEquals("Сейчас 2026 год.", brain.calInfo("какой сейчас год", d))
        assertEquals("Сейчас декабрь.", brain.calInfo("какой сегодня месяц", d))
        assertEquals("Нет, 2026 год не високосный.", brain.calInfo("високосный ли год", d))
        assertEquals("В этом месяце 31 день.", brain.calInfo("сколько дней в этом месяце", d))
        assertEquals("До выходных осталось 3 дня.", brain.calInfo("сколько дней до выходных", d))
        assertEquals("До конца года осталось 8 дней.", brain.calInfo("сколько дней до конца года", d))
        assertNull(brain.calInfo("какой день недели завтра", d)); assertNull(brain.calInfo("таймер на 5 минут", d))
    }

    @Test fun date_q() {
        val d = java.time.LocalDate.of(2026, 12, 23)
        assertEquals("31 декабря 2027 — пятница.", brain.dateQ("какой день недели 31 декабря 2027", d))
        assertEquals("1 января 2026 — четверг.", brain.dateQ("какой день будет 1 января", d))
        assertEquals("Такой даты нет.", brain.dateQ("какой день недели 31 июня", d))
        assertEquals("До пятницы осталось 2 дня.", brain.dateQ("сколько дней до пятницы", d))
        assertEquals("До среды осталось 7 дней.", brain.dateQ("сколько осталось до среды", d))
        assertNull(brain.dateQ("какой день недели завтра", d)); assertNull(brain.dateQ("до выходных", d))
    }

    @Test fun choose_pick() {
        val r = brain.choose("выбери между чаем и кофе")!!
        assertTrue(r == "Выбираю: чаем." || r == "Выбираю: кофе.")
        assertNotNull(brain.choose("что выбрать пиццу или суши или плов"))
        assertNull(brain.choose("выбери чай")); assertNull(brain.choose("таймер на 5 минут"))
        assertNotNull(brain.rule("выбери между красным и синим"))
    }

    @Test fun bill_calc() {
        assertEquals("НДС 20 процентов: 200, без налога 1000.", brain.bill("ндс с 1200"))
        assertEquals("НДС 200, итого 1200.", brain.bill("добавь ндс к 1000"))
        assertEquals("Чаевые 10 процентов: 250, итого 2750.", brain.bill("чаевые 10 процентов с 2500"))
        assertEquals("По 750 с человека.", brain.bill("раздели счёт 3000 на 4"))
        assertNull(brain.bill("таймер на 5 минут")); assertNotNull(brain.rule("ндс с 1200"))
    }

    @Test fun math_fn() {
        assertEquals("12", brain.mathFn("корень из 144"))
        assertEquals("144", brain.mathFn("сколько будет 12 в квадрате"))
        assertEquals("1024", brain.mathFn("2 в степени 10"))
        assertEquals("49", brain.mathFn("квадрат 7"))
        assertEquals("Из отрицательного числа корня нет.", brain.mathFn("корень из -4"))
        assertNull(brain.mathFn("таймер на 5 минут")); assertNotNull(brain.rule("корень из 144"))
    }

    @Test fun math_fn2() {
        assertEquals("120", brain.mathFn("факториал 5"))
        assertEquals("25 процентов", brain.mathFn("сколько процентов 50 от 200"))
        assertEquals("3,14", brain.mathFn("округли 3.14159 до 2 знаков"))
        assertEquals("6", brain.mathFn("нод 12 и 18"))
        assertNull(brain.mathFn("таймер на 5 минут"))
    }

    @Test fun math_fn3() {
        assertEquals("Да, 17 простое.", brain.mathFn("простое ли число 17"))
        assertEquals("Нет, 18 не простое.", brain.mathFn("18 простое число"))
        assertEquals("2", brain.mathFn("остаток от деления 17 на 5"))
        assertEquals("1010", brain.mathFn("10 в двоичную"))
        assertEquals("FF", brain.mathFn("255 в шестнадцатеричную"))
        assertEquals("3600", brain.mathFn("сколько секунд в часе"))
        assertEquals("1440", brain.mathFn("сколько минут в сутках"))
        assertNull(brain.mathFn("таймер на 5 минут"))
    }

    @Test fun math_fn4() {
        assertEquals("36", brain.mathFn("нок 12 и 18"))
        assertEquals("Осталось 1 ч 30 мин.", brain.untilClock("сколько до 18:30", java.time.LocalTime.of(17, 0)))
        assertEquals("Осталось 23 ч 59 мин.", brain.untilClock("сколько осталось до 17:00", java.time.LocalTime.of(17, 1)))
        assertNull(brain.untilClock("таймер на 5 минут"))
    }

    @Test fun math_fn5() {
        assertEquals("2400, экономия 600", brain.mathFn("скидка 20 процентов на 3000"))
        assertEquals("230", brain.mathFn("увеличь 200 на 15 процентов"))
        assertEquals("160", brain.mathFn("уменьши 200 на 20 процентов"))
        assertEquals("2 на 2 на 3 на 5", brain.mathFn("разложи 60 на множители"))
        assertEquals("17 простое.", brain.mathFn("разложи 17"))
        assertNull(brain.mathFn("таймер на 5 минут"))
    }

    @Test fun math_stats() {
        assertEquals("5", brain.mathFn("среднее 3 5 7"))
        assertEquals("6", brain.mathFn("сумма 1 2 3"))
        assertEquals("9", brain.mathFn("максимум из 3 9 2"))
        assertEquals("2", brain.mathFn("минимум 3 и 2"))
        assertNull(brain.mathFn("таймер на 5 минут"))
    }

    @Test fun math_trig() {
        assertEquals("0,5", brain.mathFn("синус 30"))
        assertEquals("0", brain.mathFn("косинус 90"))
        assertEquals("5", brain.mathFn("модуль 5"))
        assertEquals("2", brain.mathFn("логарифм 100"))
        assertEquals("5", brain.mathFn("медиана 9 1 5"))
        assertNull(brain.mathFn("таймер на 5 минут"))
    }

    @Test fun shop_list() {
        val sh = ShopList(null); brain.shop = sh
        assertEquals(Step("shop", "add|молоко;хлеб"), brain.rule("добавь молоко и хлеб в покупки"))
        assertEquals(Step("shop", "read"), brain.rule("что купить"))
        assertEquals(Step("shop", "clear"), brain.rule("очисти список покупок"))
        assertEquals(listOf("молоко", "хлеб"), sh.add(listOf("молоко", "хлеб")))
        assertTrue(sh.add(listOf("молока")).isEmpty())
        assertEquals("В списке покупок 2 позиции: молоко и хлеб.", sh.say())
        assertEquals(Step("shop", "del|молоко"), brain.rule("я купил молоко"))
        assertNull(brain.rule("я купил машину"))
        assertEquals(1, sh.remove(listOf("молоко")))
    }

    @Test fun fx_rates() {
        assertEquals(Step("fx", "1|USD|RUB"), brain.rule("сколько стоит доллар"))
        assertEquals(Step("fx", "100|EUR|RUB"), brain.rule("100 евро в рублях"))
        assertEquals(Step("fx", "1|EUR|RUB"), brain.rule("курс евро"))
        assertEquals(Step("fx", "5000|RUB|USD"), brain.rule("5000 рублей в долларах"))
        assertTrue(brain.rule("5 литров в галлоны")?.a != "fx")
        val rub = mapOf("USD" to 80.0, "EUR" to 90.0)
        assertEquals(9000.0, Currency.convert(100.0, "EUR", "RUB", rub)!!, 0.001)
        assertEquals("100 евро — это 9 000 рублей.", Currency.say(100.0, "EUR", "RUB", rub, ""))
        assertEquals("1 доллар — это 80 рублей.", Currency.say(1.0, "USD", "RUB", rub, ""))
    }

    @Test fun weather_voice() {
        assertEquals(Step("weather", "w|0|"), brain.rule("какая погода"))
        assertEquals(Step("weather", "w|0|москве"), brain.rule("погода в Москве"))
        assertEquals(Step("weather", "w|1|"), brain.rule("какая погода завтра"))
        assertEquals(Step("weather", "rain:дождь|1|"), brain.rule("будет ли дождь завтра"))
        assertEquals(Step("weather", "rain:дождь|0|"), brain.rule("нужен ли зонт"))
        assertEquals(Step("weather", "temp|0|"), brain.rule("сколько градусов на улице"))
        assertTrue(Weather.candidates("Казани").contains("Казань"))
        assertTrue(Weather.candidates("Москве").contains("Москва"))
        assertEquals("Завтра пасмурно, днём 1 градус, ночью минус 3 градуса, осадки до 40%.",
            Weather.say("w", 1, "", 0.0, 0.0, 3, 0.0, 1.0, -3.0, 3, 40, ""))
        assertTrue(Weather.say("rain:дождь", 1, "", 0.0, 0.0, 3, 0.0, 1.0, -3.0, 61, 80, "").startsWith("Да, завтра"))
    }

    @Test fun news_voice() {
        assertEquals(Step("news", "5"), brain.rule("новости"))
        assertEquals(Step("news", "3"), brain.rule("последние 3 новости"))
        assertEquals(Step("news", "5"), brain.rule("что нового в мире"))
        assertTrue(brain.rule("что нового в телеграме")?.a != "news")
        val xml = "<rss><channel><title>Лента</title><item><title><![CDATA[Первая &quot;важная&quot; новость дня]]></title></item><item><title>Вторая новость дня</title></item></channel></rss>"
        assertEquals(listOf("Первая \"важная\" новость дня", "Вторая новость дня"), News.titles(xml, 5))
        assertEquals("Главное, сэр. 1. Вторая новость дня.", News.say(listOf("Вторая новость дня")))
    }

    @Test fun translate_voice() {
        assertEquals(Step("translate", "en|где вокзал"), brain.rule("как по-английски где вокзал"))
        assertEquals(Step("translate", "de|спасибо"), brain.rule("переведи на немецкий спасибо"))
        assertEquals(Step("translate", "fr|привет"), brain.rule("как будет привет по-французски"))
        assertEquals(Step("translate", "ru|hello"), brain.rule("как по-русски hello"))
        assertEquals(Step("translate", "es|я люблю тебя"), brain.rule("переведи я люблю тебя на испанский"))
        assertTrue(brain.rule("как дела")?.a != "translate")
        assertEquals("ru", Translate.source("привет", "en")); assertEquals("en", Translate.source("hello", "ru"))
        assertEquals("По-английски: Hello.", Translate.say("en", "Hello"))
    }

    @Test fun since_calc() {
        val d = java.time.LocalDate.of(2026, 12, 23)
        assertEquals("Вам 36 лет.", brain.since("сколько мне лет, если я родился 5 мая 1990", d))
        assertEquals("Прошло 356 дней.", brain.since("сколько дней прошло с 1 января", d))
        assertEquals("Эта дата ещё не наступила.", brain.since("сколько дней прошло с 1 января 2030", d))
        assertNull(brain.since("таймер на 5 минут", d)); assertNotNull(brain.rule("сколько дней прошло с 1 января"))
    }

    // ---------- 4.7 ----------

    @Test fun reminder_text_and_time_anywhere() {
        eq("напомни завтра купить хлеб в 9", "remind at+1:09:00|купить хлеб")
        eq("напомни завтра купить хлеб в 9 утра", "remind at+1:09:00|купить хлеб")
        eq("напомни завтра в 10 купить хлеб", "remind at+1:10:00|купить хлеб")
        eq("напомни послезавтра позвонить в банк в 18:30", "remind at+2:18:30|позвонить в банк")
        eq("напомни завтра сходить в магазин", "remind at+1:09:00|сходить в магазин")
        eq("напомни позвонить Маше в 9 насчёт ужина", "remind at:09:00|позвонить Маше насчёт ужина")
        eq("напомни через 10 минут позвонить Саше", "remind in:600|позвонить Саше")
        eq("Напомни в 7 вечера забрать Диму из школы", "remind at:19:00|забрать Диму из школы")
        eq("напомни купить хлеб завтра в 9", "remind at+1:09:00|купить хлеб")
        assertTrue(r("напомни купить молоко в 2 магазинах")!!.startsWith("ask напомни купить молоко в 2 магазинах|Скажите, когда"))   // «в 2 магазинах» is not a time
        assertEquals("in:600|позвонить маме", brain.remindArg("напомни через 10 минут позвонить маме"))
    }

    @Test fun wake_word_echo() {
        assertEquals("включи фонарик", brain.clean("Джарвис, Джарвис включи фонарик"))
        assertEquals("время", brain.clean("окей jarvis время"))
        assertEquals("который час", brain.clean("ну джарвис, который час"))
        assertEquals("джарвисом меня зовут", brain.clean("джарвисом меня зовут"))
        assertEquals("", brain.clean("джарвис"))
        eq("Джарвис джарвис включи фонарик", "flashlight on")
    }

    @Test fun chat_memory_fits_ctx() {
        repeat(5) { brain.remember("вопрос $it " + "а".repeat(500), "ответ $it " + "б".repeat(600)) }
        assertEquals(3, brain.historySize())
        brain.chatBudget = 1800
        val p = brain.promptChat("последний вопрос")
        assertTrue(p.length <= 1800)
        assertTrue(p.contains("последний вопрос")); assertTrue(p.contains("ответ 4")); assertTrue(!p.contains("ответ 1"))
        brain.forget()
        assertTrue(brain.promptChat("привет").contains("Чем могу быть полезен"))   // the first-turn example is unchanged
        assertEquals("Привет. Да", brain.calmPart("Привет! **Да**"))
    }

    @Test fun sentence_stream() {
        val ss = SentenceStream(3)
        assertEquals(emptyList<String>(), ss.update("Добрый день"))
        assertEquals(listOf("Добрый день, сэр."), ss.update("Добрый день, сэр. Сег"))
        assertEquals(listOf("Сегодня 3.5 градуса."), ss.update("Добрый день, сэр. Сегодня 3.5 градуса. Ещё"))
        assertEquals("Ещё что-то", ss.finish("Добрый день, сэр. Сегодня 3.5 градуса. Ещё что-то"))
        assertTrue(ss.done)
        val two = SentenceStream(2)
        assertEquals(listOf("Раз.", "Два?"), two.update("Раз. Два? Три. "))
        assertTrue(two.done); assertNull(two.finish("Раз. Два? Три. Четыре"))
        assertEquals(4, LlamaBridge.utf8Whole("при".toByteArray(Charsets.UTF_8).copyOf(5)))   // a letter cut in half waits for its 2nd byte
        assertEquals(6, LlamaBridge.utf8Whole("при".toByteArray(Charsets.UTF_8)))
        assertEquals(2, LlamaBridge.utf8Whole("ok".toByteArray()))
    }

    @Test fun fuzzy_names() {
        assertEquals(3, Fuzzy.lev("kitten", "sitting"))
        val apps = listOf("Telegram", "YouTube", "WhatsApp", "Камера")
        Fuzzy.best("телеграмм", apps)!!.let { assertEquals("Telegram", it.first); assertTrue(it.second >= Fuzzy.SURE) }
        Fuzzy.best("ватсапп", apps)!!.let { assertEquals("WhatsApp", it.first); assertTrue(it.second < Fuzzy.SURE) }   // close: ask first
        assertNull(Fuzzy.best("калькулятор", apps))
        assertNull(Fuzzy.best("я", apps))
        assertEquals("Саша Петров", Fuzzy.best("саща", listOf("Саша Петров", "Мама"), 0.6)?.first)
    }

    @Test fun never_throws() {
        val junk = listOf("", " ", "?", "таймер на", "таймер на 99999999999 минут", "будильник на 99", "громкость 999999", "случайное число от 999999999 до 1",
            "сколько будет", "сколько будет * * *", "сколько будет 1/0", "скажи", "скажи скажи скажи время", "открой", "...", "джарвис",
            "звук на половину", "яркость", "напомни", "напомни через", "напомни в 99", "напомни через 99999 часов", "переведи", "переведи 1e999 км в мили",
            "сколько дней до 40 декабря", "до", "секундомер стоп стоп", "минус минус 5 км в мили", "проверь домен", "whois", "😀", "a".repeat(5000))
        for (s in junk) brain.rule(s)
        for (s in junk) brain.split(s)
        assertNotNull(Brain.HELP.firstOrNull())
    }
    // ---------- 4.9 ----------

    @Test fun ask_when_half_said() {
        eq("поставь таймер", "ask таймер на|На сколько поставить таймер?")
        eq("поставь будильник", "ask будильник на|На какое время поставить будильник?")
        eq("громкость", "ask громкость|Какую громкость поставить, от 0 до 100?")
        eq("позвони", "ask позвони|Кому позвонить?"); eq("открой", "ask открой|Что открыть?"); eq("маршрут", "ask маршрут до|Куда построить маршрут?")
        assertEquals("напомни|О чём и когда напомнить?", brain.rule("напомни")!!.v)
        // the answer completes the phrase
        assertEquals(Step("timer", "5"), brain.resolveAsk("таймер на", "на 5 минут"))
        assertEquals(Step("timer", "10"), brain.resolveAsk("таймер на", "десять минут"))
        assertEquals(Step("alarm", "07:00"), brain.resolveAsk("будильник на", "в 7 утра"))
        assertEquals(Step("volume", "40"), brain.resolveAsk("громкость", "40"))
        assertEquals(Step("dial", "маме"), brain.resolveAsk("позвони", "маме"))
        assertEquals(Step("open_app", "ютуб"), brain.resolveAsk("открой", "ютуб"))
        assertEquals(Step("route", "вокзала"), brain.resolveAsk("маршрут до", "до вокзала"))
        assertEquals(Step("remind", "in:600|купить хлеб"), brain.resolveAsk("напомни купить хлеб", "через 10 минут"))
        assertEquals(Step("remind", "at+1:09:00|купить хлеб"), brain.resolveAsk("напомни купить хлеб", "завтра в 9"))
        assertNull(brain.resolveAsk("таймер на", "")); assertNull(brain.resolveAsk("таймер на", "не знаю"))
        // the plain words still do what they did
        eq("таймер", "clock timers"); eq("будильник", "clock alarms"); eq("включи музыку", "media play")
    }

    @Test fun junk_answers_and_fallback() {
        assertEquals("", brain.sane("")); assertEquals("", brain.sane("{\"a\":\"say\"")); assertEquals("", brain.sane("...!!!"))
        assertEquals("", brain.sane("да да да да да да да да да")); assertEquals("", brain.sane("ааааааааа"))
        assertEquals("Сделал тише.", brain.sane("Сделал тише.")); assertEquals("Готово", brain.sane(" Готово "))
        assertTrue(brain.fallback("поставь что-то на таймер как-нибудь").contains("таймер на 5 минут"))
        assertTrue(brain.fallback("абракадабра").startsWith("Не понял"))
        // the model gave junk: no junk is said, and the plan is empty (Jarvis then says the fallback)
        val p = brain.think("сделай что-нибудь красивое с экраном") { _, _ -> "{\"steps\":[{\"a\":\"say\",\"v\":\"}}}}\"}],\"say\":\"ааааааааааа\"}" }
        assertTrue(p.steps.isEmpty()); assertEquals("", p.say)
    }

    @Test fun chains() {
        assertEquals(listOf("поставь таймер на 5 минут", "включи фонарик"), brain.split("поставь таймер на 5 минут и включи фонарик"))
        assertEquals(listOf("громкость 50", "следующий трек"), brain.split("громкость 50 и следующий трек"))
        assertEquals(listOf("открой ютуб", "сделай громче"), brain.split("открой ютуб потом сделай громче"))
        assertEquals(listOf("включи фонарик", "яркость 30"), brain.split("включи фонарик затем яркость 30"))
        assertEquals(listOf("сделай громче", "включи фонарик"), brain.split("сделай громче и потом включи фонарик"))
        // free text keeps its «и»
        assertEquals(listOf("запиши заметку купить хлеб и молоко"), brain.split("запиши заметку купить хлеб и молоко"))
        assertEquals(listOf("запомни что ключи и паспорт в ящике"), brain.split("запомни что ключи и паспорт в ящике"))
        assertEquals(listOf("напиши Маше в телеграм привет и как дела"), brain.split("напиши Маше в телеграм привет и как дела"))
        assertEquals(listOf("напомни купить хлеб и молоко"), brain.split("напомни купить хлеб и молоко"))
        // a hint-less tail stays with the model-bound part
        assertEquals(listOf("расскажи про кошек и собак"), brain.split("расскажи про кошек и собак"))
        val steps = brain.think("поставь таймер на 5 минут и включи фонарик") { _, _ -> error("no model") }.steps
        assertEquals(listOf(Step("timer", "5"), Step("flashlight", "on")), steps)
    }

    @Test fun messages() {
        eq("напиши Маше в телеграм привет как дела", "msg tg|Маше|привет как дела")
        eq("напиши в ватсап маме буду в 8", "msg wa|маме|буду в 8")
        eq("отправь сообщение Саше в WhatsApp: скоро буду", "msg wa|Саше|скоро буду")
        eq("смс папе перезвоню позже", "msg sms|папе|перезвоню позже")
        eq("напиши смс Диме привет", "msg sms|Диме|привет"); eq("отправь маме смс привет", "msg sms|маме|привет")
        eq("напиши Маше в телеграм", "ask напиши Маше в телеграм|Что написать?")
        eq("напиши в телеграм", "ask напиши в телеграм|Кому и что написать в Telegram?")
        eq("напиши", "ask напиши|Кому и где написать? Например: Маше в телеграм привет.")
        assertEquals(Step("msg", "tg|Маше|привет"), brain.resolveAsk("напиши Маше в телеграм", "привет"))
        assertNull(brain.msgStep("напиши стих про осень")); assertNull(brain.msgStep("напиши заметку"))
    }

    @Test fun music_and_maps() {
        eq("включи музыку Queen", "music Queen"); eq("поставь песню Кино группа крови", "music Кино группа крови")
        eq("включи Кино в спотифай", "music Кино|spotify"); eq("найди песню Believer на ютубе", "music Believer|youtube")
        eq("включи музыку", "media play"); assertTrue(r("включи музыку погромче")?.startsWith("music") != true)
        eq("маршрут до Красной площади", "route Красной площади"); eq("как доехать до вокзала", "route вокзала")
        eq("проложи маршрут в Шереметьево", "route Шереметьево"); eq("как добраться до улицы Ленина 5", "route улицы Ленина 5")
        eq("покажи на карте парк Горького", "map парк Горького")
        eq("открой ютуб", "open_app ютуб")
    }

    @Test fun phone_state() {
        eq("сколько памяти свободно", "phone storage"); eq("сколько свободного места", "phone storage"); eq("сколько места осталось на телефоне", "phone storage")
        eq("сколько оперативки занято", "phone ram"); eq("сколько оперативной памяти свободно", "phone ram")
        eq("какой у меня андроид", "phone android"); eq("какая версия android", "phone android"); eq("какой у меня Android", "phone android")
        eq("какой wifi подключён", "phone wifi"); eq("к какому вайфаю я подключен", "phone wifi"); eq("есть ли интернет", "phone wifi")
        eq("заряжается ли телефон", "phone charging"); eq("телефон заряжается", "phone charging")
        eq("скажи сколько памяти свободно", "phone storage")
        eq("сколько заряда", "battery"); eq("настройки wifi", "settings wifi"); eq("включи вайфай", "settings wifi")
    }

    @Test fun personal_memory() {
        val m = MemStore(File(dir, "memory.json")); brain.mem = m
        eq("запомни, что ключи в ящике", "mem_put ключи в ящике"); eq("Запомни что машина на 3 уровне", "mem_put машина на 3 уровне")
        eq("запомни команду кино", null)   // teaching a command is not a memory
        assertEquals("ключи в ящике", m.put("ключи в ящике", 1)); m.put("паспорт в синей папке", 2)
        eq("где ключи", "say Вы просили запомнить: ключи в ящике."); eq("где мои ключи?", "say Вы просили запомнить: ключи в ящике.")
        eq("куда я положил паспорт", "say Вы просили запомнить: паспорт в синей папке.")
        eq("напомни где паспорт", "say Вы просили запомнить: паспорт в синей папке.")
        eq("ты помнишь где ключи", "say Вы просили запомнить: ключи в ящике.")
        assertTrue(r("где мои очки")!!.startsWith("say Про очки вы мне ничего не говорили"))
        assertNull(r("где находится Эйфелева башня"))   // not about the user: the model or the web answers
        m.put("ключи на столе", 3); assertEquals(2, m.all().size)   // the same thing: replaced
        eq("где ключей", "say Вы просили запомнить: ключи на столе.")
        assertTrue(r("что ты помнишь")!!.startsWith("say Я помню: ключи на столе; паспорт в синей папке"))
        eq("забудь про ключи", "mem_forget ключи"); assertEquals(1, m.forget("ключи")); assertEquals(1, m.all().size)
        eq("забудь всё", "mem_forget все"); assertEquals(1, m.forget("все")); assertEquals(0, m.all().size)
        assertTrue(MemStore(File(dir, "memory.json")).all().isEmpty())
        m.put("код от домофона 1234", 4); assertEquals("код от домофона 1234", MemStore(File(dir, "memory.json")).find("какой код от домофона")?.text)
        brain.mem = null
    }

    @Test fun morning_and_night() {
        assertEquals("morning", brain.routine("доброе утро")); assertEquals("morning", brain.routine("Джарвис, доброе утро"))
        assertEquals("night", brain.routine("спокойной ночи")); assertEquals("night", brain.routine("я спать"))
        assertNull(brain.routine("режим сна")); assertNull(brain.routine("доброе утро всем в чате"))
        val boom: (String, String) -> String = { _, _ -> error("no model") }
        assertEquals(listOf(Step("routine", "morning")), brain.think("доброе утро", boom).steps)
        assertEquals(listOf(Step("routine", "night")), brain.think("спокойной ночи", boom).steps)
        assertEquals("режим сна", brain.think("режим сна", boom).matched)   // the command name still runs the command
        assertTrue(!brain.isChat("доброе утро"))
        brain.routines = false
        assertEquals("доброе утро", brain.think("доброе утро", boom).matched)
        brain.routines = true
        // a built-in the user changed is theirs: it runs as they made it
        val d2 = Files.createTempDirectory("jarvis2").toFile(); val st = CommandStore(File(d2, "commands.json"))
        st.put(UserCommand("доброе утро", listOf("доброе утро"), listOf(Step("say", "Подъём"))))
        assertEquals("доброе утро", Brain(st).think("доброе утро", boom).matched)
    }

    @Test fun history_keeps_last() {
        val h = History(File(dir, "history.json"), 3)
        listOf("раз", "два", "два", "три", "четыре").forEach { h.add(it) }
        assertEquals(listOf("два", "три", "четыре"), h.all())
        assertEquals(listOf("два", "три", "четыре"), History(File(dir, "history.json"), 3).all())
    }

    @Test fun never_throws_49() {
        val junk = listOf("напиши", "напиши в", "напиши в телеграм", "смс", "смс маме", "включи музыку ", "маршрут до", "как доехать до",
            "запомни", "запомни что", "забудь", "забудь про", "где", "где мои", "сколько памяти", "какой wifi", "доброе утро доброе утро")
        brain.mem = MemStore(File(dir, "m2.json"))
        for (s in junk) { brain.rule(s); brain.split(s); brain.resolveAsk("таймер на", s); brain.fallback(s) }
        brain.mem = null
    }

    // ---------- 5.3: phone butler ----------
    @Test fun notif_rules_53() {
        eq("прочитай уведомления", "read_notifs"); eq("что нового", "read_notifs"); eq("очисти уведомления", "clear_notifs")
        eq("что нового в телеграме", "read_notifs app=telegram"); eq("что в ватсапе", "read_notifs app=whatsapp")
        eq("уведомления из телеграма", "read_notifs app=telegram"); eq("что пришло в вк", "read_notifs app=vk")
        eq("что пишет Маша", "read_notifs who=маша"); eq("что написала мама", "read_notifs who=мама")
        eq("есть что от Пети", "read_notifs who=пети"); eq("что пишет Маша в телеграме", "read_notifs who=маша;app=telegram")
        eq("прочитай последние 5 уведомлений", "read_notifs n=5"); eq("прочитай все уведомления", "read_notifs n=10")
        assertNull(r("что пишет в новостях")?.takeIf { it.startsWith("read_notifs") })
        assertTrue(Brain.nameMatch("маше", "Маша")); assertTrue(Brain.nameMatch("пети", "Петя Иванов")); assertTrue(Brain.nameMatch("маша", "Masha K"))
        assertTrue(!Brain.nameMatch("маша", "Петя")); assertTrue(!Brain.nameMatch("", "Петя"))
        assertEquals("Telegram (3): Маша: привет, ты где; Петя: ок. WhatsApp: Мама: позвони.", Brain.notifSay(listOf(
            Triple("Telegram", "Маша", "привет"), Triple("Telegram", "Маша", "ты где"), Triple("Telegram", "Петя", "ок"), Triple("WhatsApp", "Мама", "позвони"))))
        assertEquals("telegram", Brain.appAlias("телеграме")); assertEquals("whatsapp", Brain.appAlias("вотсапе")); assertEquals("messages", Brain.appAlias("смс"))
    }

    @Test fun reply_rules_53() {
        eq("ответь ей ок", "reply last|ок"); eq("ответь ему: буду через 5 минут", "reply last|буду через 5 минут")
        eq("ответь Маше буду позже", "reply |Маше буду позже"); eq("ответь что я занят", "reply |я занят")
        eq("ответь ей", "ask ответь ей|Что ответить?"); eq("ответь", "ask ответь|Что ответить?")
        assertNull(r("ответь на вопрос как дела")?.takeIf { it.startsWith("reply") }); assertNull(r("ответь мне честно")?.takeIf { it.startsWith("reply") })
        assertEquals(Step("reply", "last|да, буду"), brain.resolveAsk("ответь ей", "да, буду"))
        assertEquals(listOf("ответь ей: да, буду и возьму торт"), brain.split("ответь ей: да, буду и возьму торт"))
        val boom: (String, String) -> String = { _, _ -> error("no model") }
        assertEquals(listOf(Step("reply", "last|да, буду и возьму торт")), brain.think("ответь ей: да, буду и возьму торт", boom).steps)
    }

    @Test fun calendar_rules_53() {
        eq("что у меня сегодня", "cal 0"); eq("что у меня завтра", "cal 1"); eq("какие планы на завтра", "cal 1"); eq("какие у меня встречи", "cal 0")
        eq("что в календаре на послезавтра", "cal 2"); eq("расписание на сегодня", "cal 0"); eq("мои планы на завтра", "cal 1")
        eq("добавь встречу завтра в 15 с Петей", "cal_add at+1:15:00|Встреча с Петей")
        eq("добавь встречу с Петей завтра в 15", "cal_add at+1:15:00|Встреча с Петей")
        eq("запланируй ужин с мамой в 19", "cal_add at:19:00|Ужин с мамой")
        eq("добавь в календарь стоматолог послезавтра в 10 утра", "cal_add at+2:10:00|Стоматолог")
        eq("добавь встречу", "ask добавь встречу|Когда и с кем? Например: завтра в 15 с Петей.")
        eq("добавь встречу с Петей", "ask добавь встречу с Петей|На когда? Например: завтра в 15.")
        assertEquals(Step("cal_add", "at+1:15:00|Встреча с Петей"), brain.resolveAsk("добавь встречу с Петей", "завтра в 15"))
        assertTrue(r("добавь ндс к 1000")!!.startsWith("say НДС")); eq("запиши заметку купить хлеб", "note купить хлеб")
    }

    @Test fun alarms_53() {
        eq("разбуди меня через 8 часов", "alarm in:28800"); eq("будильник через 30 минут", "alarm in:1800"); eq("поставь будильник через полтора часа", "alarm in:5400")
        eq("какие будильники", "alarm_q"); eq("на сколько стоит будильник", "alarm_q"); eq("во сколько будильник", "alarm_q"); eq("какой будильник стоит", "alarm_q")
        eq("отмени будильник", "alarm_off next"); eq("выключи будильник", "alarm_off next"); eq("отмени все будильники", "alarm_off all")
        eq("будильник на 7:30", "alarm 07:30"); eq("покажи будильники", "clock alarms"); eq("будильник", "clock alarms")
    }

    @Test fun calls_53() {
        eq("кто звонил", "calls list"); eq("кто мне звонил", "calls list"); eq("пропущенные", "calls list"); eq("последние звонки", "calls list")
        eq("перезвони", "calls redial"); eq("перезвони последнему", "calls redial"); eq("перезвони ему", "calls redial"); eq("набери последний номер", "calls redial")
        eq("перезвони маме", "dial маме"); eq("позвони маме по громкой", "dial маме|speaker"); eq("позвони Саше на громкой связи", "dial Саше|speaker")
        eq("позвони маме", "dial маме"); eq("позвони", "ask позвони|Кому позвонить?")
    }

    @Test fun settings_53() {
        eq("режим полета", "settings airplane"); eq("включи режим полёта", "settings airplane"); eq("авиарежим", "settings airplane")
        eq("включи темную тему", "settings dark"); eq("тёмная тема", "settings dark"); eq("режим экономии", "settings saver")
        eq("включи режим экономии батареи", "settings saver"); eq("энергосбережение", "settings saver")
        eq("выключи автоповорот", "rotate off"); eq("включи автоповорот", "rotate on"); eq("автоповорот", "rotate toggle"); eq("включи поворот экрана", "rotate on")
        eq("мобильный интернет", "settings internet"); eq("включи nfc", "settings nfc"); eq("включи блютуз", "settings bluetooth"); eq("включи вайфай", "settings wifi")
        eq("быстрые настройки", "screen quick"); eq("раздели экран", "screen split"); eq("заблокируй экран", "screen lock"); eq("сделай скриншот", "screen screenshot")
        eq("назад", "screen back"); eq("домой", "screen home"); eq("недавние", "screen recents")
    }

    @Test fun convert_53() {
        eq("сколько дюймов в 30 см", "say 30 сантиметров — это 11,81 дюйма.")
        eq("20 градусов по фаренгейту", "say 20 градусов Фаренгейта — это -6,67 градуса Цельсия.")
        eq("100 км/ч в м/с", "say 100 километров в час — это 27,78 метра в секунду.")
        eq("переведи 100 километров в час в мили в час", "say 100 километров в час — это 62,14 мили в час.")
        eq("2 гектара в сотки", "say 2 гектара — это 200 соток.")
        eq("50 квадратных метров в квадратные футы", "say 50 квадратных метров — это 538,2 квадратных фута.")
        eq("сколько мегабайт в гигабайте", "say 1 гигабайт — это 1024 мегабайта.")
        eq("сколько метров в километре", "say 1 километр — это 1000 метров.")
        eq("переведи 2,5 гб в мб", "say 2,5 гигабайта — это 2560 мегабайт.")
        eq("10 узлов в км/ч", "say 10 узлов — это 18,52 километра в час.")
        eq("30 градусов цельсия в фаренгейты", "say 30 градусов Цельсия — это 86 градусов Фаренгейта.")
        eq("100 градусов по фаренгейту в цельсиях", "say 100 градусов Фаренгейта — это 37,78 градуса Цельсия.")
        eq("переведи 10 км в мили", "say 10 километров — это 6,21 мили.")
        assertNull(brain.convert("100 км в кг"))
    }

    @Test fun stopwatch_clip_53() {
        eq("круг", "stopwatch lap"); eq("отметь круг", "stopwatch lap"); eq("запусти секундомер", "stopwatch start")
        eq("скопируй привет, буду в 8", "clip_set привет, буду в 8"); eq("продиктуй и скопируй Купить хлеб и молоко", "clip_set Купить хлеб и молоко")
        eq("скопируй в буфер обмена name@mail.ru", "clip_set name@mail.ru"); assertNull(r("скопируй это")?.takeIf { it.startsWith("clip_set") })
        eq("прочитай буфер обмена", "clip read"); eq("что в буфере", "clip read"); eq("посчитай слова в буфере", "clip words"); eq("сколько символов в буфере", "clip words")
        assertEquals(listOf("скопируй привет, буду в 8 и возьму торт"), brain.split("скопируй привет, буду в 8 и возьму торт"))
        assertEquals("3 слова, 18 символов, без пробелов 16.", Brain.textStats("Привет, как-то так"))
        assertEquals("1 слово, 3 символа, без пробелов 3.", Brain.textStats("Да!"))
        assertEquals(listOf("таймер на 5 минут", "включи фонарик"), brain.split("таймер на 5 минут и включи фонарик"))
    }

    @Test fun trace_ring_53() {
        val f = File(dir, "trace.txt"); Trace.load(f); Trace.clear()
        for (i in 1..250) Trace.add("heard", "фраза $i")
        assertEquals(200, Trace.lines().size); assertTrue(Trace.lines().last().endsWith("heard фраза 250")); assertTrue(Trace.lines().first().endsWith("фраза 51"))
        Trace.flush(); Trace.clear(); assertEquals(0, Trace.lines().size)
        Trace.load(f); assertEquals(200, Trace.lines().size)
        Trace.add("x", "a\nb".repeat(400)); assertTrue(Trace.lines().last().length < 330)
    }

    @Test fun plan_src_53() {
        val boom: (String, String) -> String = { _, _ -> error("no model") }
        assertEquals(listOf("rule:timer", "rule:flashlight"), brain.think("таймер на 5 минут и включи фонарик", boom).src)
        assertEquals(listOf("model:open_app"), brain.think("покажи мне что-нибудь интересное", { _, _ -> """{"steps":[{"a":"open_app","v":"YouTube"}],"say":""}""" }).src)
    }

    @Test fun never_throws_53() {
        val junk = listOf("ответь", "ответь ей ", "что пишет", "что пишет в", "что нового в", "добавь встречу завтра", "добавь в календарь",
            "запланируй", "разбуди меня через", "разбуди меня через сто лет", "перезвони", "позвони по громкой", "скопируй", "скопируй ",
            "круг круг", "сколько в", "сколько мегабайт в", "км ч", "100 км ч в", "автоповорот вкл выкл", "что у меня", "прочитай 99 уведомлений")
        for (s in junk) { brain.rule(s); brain.split(s); brain.resolveAsk("ответь ей", s); brain.convert(s) }
    }

    @Test fun find_phone() {
        assertEquals(Step("findphone", "on"), brain.rule("где ты"))
        assertEquals(Step("findphone", "on"), brain.rule("найди телефон"))
        assertTrue(brain.rule("где мои ключи")?.a != "findphone")
        assertTrue(FindPhone.isOff("нашёл")); assertTrue(!FindPhone.isOff("привет"))
    }

    @Test fun sos_voice() {
        assertEquals(Step("sos", "on"), brain.rule("сос"))
        assertEquals(Step("sos", "on"), brain.rule("мигай фонариком"))
        assertEquals(Step("sos", "dial:112"), brain.rule("экстренный вызов"))
        assertEquals(Step("sos", "dial:103"), brain.rule("вызови скорую"))
        assertEquals(Step("sos", "dial:102"), brain.rule("вызови полицию"))
        assertEquals("dial:101", Sos.parse("вызови пожарных"))
        assertNull(Sos.parse("позвони маме"))
        assertTrue(brain.rule("включи фонарик")?.a == "flashlight")
        assertEquals(true to 1, Sos.PATTERN.first()); assertEquals(false to 4, Sos.PATTERN.last())
    }

    @Test fun note_dictation() {
        assertEquals(Step("ask", "запиши заметку|Диктуйте, сэр, я слушаю."), brain.rule("запиши заметку"))
        assertEquals("ask", brain.rule("продиктую заметку")?.a)
        assertEquals("ask", brain.rule("диктофон")?.a)
        assertEquals(Step("note", "купить хлеб"), brain.rule("запиши заметку купить хлеб"))
        assertEquals(Step("note", "позвонить врачу завтра"), brain.resolveAsk("запиши заметку", "позвонить врачу завтра"))
    }

    // ---------- 6.7: Recon, full run ----------

    @Test fun recon_full_cmds() {
        assertEquals(Step("recon_full", "ask:example.com"), brain.rule("Джарвис, полный разбор example.com"))
        assertEquals(Step("recon_full", "ask:example.com"), brain.rule("проверь сайт example.com"))
        assertEquals(Step("recon_full", "ask:example.com"), brain.rule("полный разбор example точка com"))
        assertEquals(Step("recon_full", "ask:example.com"), brain.rule("сделай полный разбор домена www.example.com"))
        assertEquals(Step("recon_full", "ask:8.8.8.8"), brain.rule("разбор айпи 8.8.8.8"))
        assertEquals(Step("recon_full", "ask:https://example.com/login"), brain.rule("полный разбор https://example.com/login"))
        assertEquals(Step("recon_me", ""), brain.rule("проверь меня"))
        assertEquals(Step("recon_me", ""), brain.rule("Джарвис, проверь меня"))
        // people and other's data are not a target
        assertEquals(Step("say", FullRecon.NOT_INFRA), brain.rule("полный разбор vasya@mail.ru"))
        assertEquals(Step("say", FullRecon.NOT_INFRA), brain.rule("полный разбор Иван Петров"))
        assertEquals(Step("say", FullRecon.NOT_INFRA), brain.rule("разбор айпи 999.1.1.1"))
        assertEquals(Step("say", FullRecon.ME_ONLY), brain.rule("проверь меня vasya@mail.ru"))
        assertNull(FullRecon.parse("разбор полетов"))
        // the old Recon stays as it was
        assertEquals(Step("recon", "whois example.com"), brain.rule("whois example.com"))
        assertEquals(Step("recon", "subdomains example.com"), brain.rule("поддомены example.com"))
        val t = FullRecon.target("https://Sub.Example.co.uk/a?b=1")!!
        assertEquals("url", t.kind); assertEquals("sub.example.co.uk", t.host); assertEquals("example.co.uk", t.apex)
        assertEquals("ip", FullRecon.target("1.2.3.4")!!.kind)
        assertNull(FullRecon.target("+79991234567")); assertNull(FullRecon.target("name@mail.ru"))
    }

    @Test fun recon_me_refuses_without_own_data() {
        assertNotNull(FullRecon.meRefusal("", ""))
        assertTrue(FullRecon.meRefusal("", "")!!.contains("Настройках"))
        assertNotNull(FullRecon.meRefusal("не почта", ""))
        assertNotNull(FullRecon.meRefusal("", "ник с пробелом"))
        assertNull(FullRecon.meRefusal("me@example.com", ""))
        assertNull(FullRecon.meRefusal("", "my_nick"))
        assertEquals(19, FullRecon.SITES.size)
        val gh = FullRecon.SITES.first { it.name == "GitHub" }
        assertEquals("есть", FullRecon.siteVerdict(gh, 200, "<html>")); assertEquals("нет", FullRecon.siteVerdict(gh, 404, ""))
        assertEquals("неясно", FullRecon.siteVerdict(gh, 429, ""))
        val tg = FullRecon.SITES.first { it.name == "Telegram" }
        assertEquals("нет", FullRecon.siteVerdict(tg, 200, "<title>Telegram Messenger</title>"))
        val hn = FullRecon.SITES.first { it.name == "Hacker News" }
        assertEquals("нет", FullRecon.siteVerdict(hn, 200, "null")); assertEquals("есть", FullRecon.siteVerdict(hn, 200, "{\"id\":\"pg\"}"))
    }

    @Test fun recon_spf_dmarc() {
        val ok = FullRecon.mail(listOf("v=spf1 include:_spf.google.com -all", "google-site-verification=x"), listOf("v=DMARC1; p=reject; rua=mailto:d@example.com"), true)
        assertEquals("-all", ok.spfAll); assertEquals("reject", ok.policy); assertTrue(ok.issues.isEmpty())
        val weak = FullRecon.mail(listOf("v=spf1 a mx ?all"), listOf("v=DMARC1; p=none"), true)
        assertTrue("SPF нейтральный (?all), не защищает" in weak.issues); assertTrue("DMARC только наблюдает (p=none)" in weak.issues)
        val none = FullRecon.mail(listOf("hello"), emptyList(), true)
        assertTrue("нет SPF" in none.issues); assertTrue("нет DMARC" in none.issues)
        val two = FullRecon.mail(listOf("v=spf1 +all", "v=spf1 -all"), listOf("v=DMARC1; p=quarantine; pct=50"), true)
        assertTrue("несколько SPF-записей (ошибка)" in two.issues); assertTrue("SPF разрешает всем (+all)" in two.issues)
        assertTrue("DMARC на 50% писем" in two.notes)
        assertEquals("v=spf1 include:a.com ~all", FullRecon.unquote("\"v=spf1 include:a.com\" \" ~all\""))
        val (facts, issues) = FullRecon.headerFacts(mapOf("server" to "nginx", "x-powered-by" to "PHP/8.1", "strict-transport-security" to "max-age=1"), true)
        assertTrue("сервер: nginx" in facts); assertTrue("нет CSP" in issues); assertTrue("нет X-Frame-Options" in issues); assertTrue("нет HSTS" !in issues)
    }

    @Test fun recon_crt_dedup() {
        val json = "[{\"common_name\":\"example.com\",\"name_value\":\"example.com\\nwww.example.com\"}," +
            "{\"common_name\":\"*.example.com\",\"name_value\":\"*.example.com\\nAPI.example.com\"}," +
            "{\"common_name\":\"www.example.com\",\"name_value\":\"www.example.com\\nmail.other.org\"}]"
        val (names, total) = FullRecon.crtNames(json, "example.com")
        assertEquals(listOf("api.example.com", "example.com", "www.example.com"), names); assertEquals(3, total)
        val big = "[" + (1..80).joinToString(",") { "{\"name_value\":\"h$it.example.com\"}" } + "]"
        val (n2, t2) = FullRecon.crtNames(big, "example.com")
        assertEquals(50, n2.size); assertEquals(80, t2)
        assertEquals(emptyList<String>() to 0, FullRecon.crtNames("not json", "example.com"))
    }

    @Test fun drive_mode() {
        assertEquals(Step("drive", "on"), brain.rule("я за рулём"))
        assertEquals(Step("drive", "on"), brain.rule("включи режим за рулём"))
        assertEquals(Step("drive", "on"), brain.rule("Джарвис, я еду"))
        assertEquals(Step("drive", "off"), brain.rule("выключи режим за рулём"))
        assertEquals(Step("drive", "off"), brain.rule("я приехал"))
        assertNull(Drive.parse("где мои ключи")); assertNull(Drive.parse("позвони маме"))
        assertTrue(Drive.hint(true).contains("ответь")); assertEquals("", Drive.hint(false))
    }

    @Test fun window_choice() {
        assertEquals("window", WindowChoice.pick(true, true, false, false))
        assertEquals("lock", WindowChoice.pick(true, true, false, true))
        assertEquals("app", WindowChoice.pick(true, true, true, false))     // the app is on screen
        assertEquals("app", WindowChoice.pick(true, false, false, false))   // no permission: the old behaviour
        assertEquals("app", WindowChoice.pick(false, true, false, false))   // switch off
        assertTrue(WindowChoice.compact(true)); assertTrue(!WindowChoice.compact(false))
    }

    @Test fun gesture_cmds() {
        eq("жесты", "gestures on"); eq("включи жесты", "gestures on"); eq("Джарвис, жесты", "gestures on"); eq("управление жестами", "gestures on")
        eq("выключи жесты", "gestures off"); eq("отключи жесты", "gestures off"); eq("выключи управление жестами", "gestures off")
        assertEquals("on", GestureRules.cmd("джарвис жесты")); assertNull(GestureRules.cmd("какие жесты бывают"))
        assertTrue(r("выключи свет")?.startsWith("gestures") != true); eq("пауза", "media pause")
    }

    @Test fun gesture_map() {
        val idle = GestureRules.State()
        assertEquals("pause", GestureRules.map("Open_Palm", idle))
        assertEquals("shut", GestureRules.map("Open_Palm", idle.copy(speaking = true)))
        assertNull(GestureRules.map("Thumb_Up", idle))                                                   // no question: nothing
        assertEquals("yes", GestureRules.map("Thumb_Up", idle.copy(waitYes = true, yesSafe = true)))
        assertEquals("yes_voice", GestureRules.map("Thumb_Up", idle.copy(waitYes = true, yesSafe = false))) // sending/deleting: voice only
        assertEquals("no", GestureRules.map("Thumb_Down", idle.copy(waitYes = true)))
        assertEquals("no", GestureRules.map("Thumb_Down", idle.copy(asking = true)))
        assertNull(GestureRules.map("Thumb_Down", idle))
        assertEquals("stop", GestureRules.map("Closed_Fist", idle.copy(busy = true)))
        assertEquals("find_off", GestureRules.map("Closed_Fist", idle.copy(finding = true, busy = true)))
        assertNull(GestureRules.map("Closed_Fist", idle))
        assertEquals("next", GestureRules.map("Pointing_Up", idle))
        assertNull(GestureRules.map("Victory", idle)); assertNull(GestureRules.map("None", idle))
        assertTrue(GestureRules.yesSafe("open_app")); assertTrue(GestureRules.yesSafe("save_command"))
        for (a in listOf("msg_send", "reply_send", "shop", "alarm_off_do", "dial", null)) assertTrue("$a", !GestureRules.yesSafe(a))
    }

    @Test fun gesture_debounce() {
        val d = GestureRules.Debounce()
        assertNull(d.feed("Open_Palm", 0)); assertNull(d.feed("Open_Palm", 250))
        assertEquals("Open_Palm", d.feed("Open_Palm", 500))                     // held ~0.5 s
        assertNull(d.feed("Open_Palm", 750)); assertNull(d.feed("Open_Palm", 3000))   // holding longer does not repeat
        assertNull(d.feed("None", 3100)); assertNull(d.feed("None", 3500))      // hand dropped
        assertNull(d.feed("Open_Palm", 3600)); assertEquals("Open_Palm", d.feed("Open_Palm", 4100))
        val f = GestureRules.Debounce()
        assertNull(f.feed("Thumb_Up", 0)); assertNull(f.feed("None", 125)); assertNull(f.feed("Thumb_Up", 250))   // one missed frame
        assertEquals("Thumb_Up", f.feed("Thumb_Up", 500))
        val g = GestureRules.Debounce()
        assertNull(g.feed("Closed_Fist", 0)); assertNull(g.feed("Pointing_Up", 300)); assertNull(g.feed("Pointing_Up", 600))  // flicker: not yet
        assertEquals("Pointing_Up", g.feed("Pointing_Up", 800))
        assertTrue(GestureRules.idle(0, 120_000)); assertTrue(!GestureRules.idle(0, 119_000))
    }

    // ---------- 6.8: «Номер», «Дорки», «Фото» ----------

    @Test fun osint_cmds() {
        eq("проверь номер +7 912 345-67-89", "osint phone||+7 912 345-67-89")
        eq("Джарвис, проверь телефон 8 800 555 35 35", "osint phone||8 800 555 35 35")
        eq("чей это код +44", "osint phone|code|+44"); eq("Джарвис, чей это код плюс 44", "osint phone|code|+44"); eq("чей это код 495", "osint phone|code|495")
        eq("это мошенники?", "osint phone|scam|"); eq("это мошенники 89161234567", "osint phone|scam|89161234567")
        eq("звонят из банка с +371 20000000 это мошенники", "osint phone|scam,bank|+371 20000000")
        eq("дорки для example.com", "osint dorks|example.com"); eq("собери дорки по сайту www.example.com", "osint dorks|example.com"); eq("дорки", "osint dorks|")
        eq("Джарвис, разбери фото", "osint photo|analyze"); eq("убери геометку с фото", "osint photo|clean"); eq("очисти метаданные фото", "osint photo|clean")
        // not ours: the old commands stay
        eq("набери номер 112", "dial 112"); eq("позвони маме", "dial маме"); eq("кто звонил", "calls list")
        assertEquals(Step("recon_me", ""), brain.rule("проверь меня")); assertNull(OsintRules.parse("разбор полетов"))
    }

    @Test fun osint_owner_refused() {
        for (q in listOf("кто владелец номера +7 912 345-67-89", "пробей номер 89123456789", "чей это номер +79123456789", "на кого зарегистрирован номер 89161234567"))
            assertEquals(q, Step("say", PhoneCheck.OWNER_NO), brain.rule(q))
        assertTrue(PhoneCheck.OWNER_NO.startsWith("Владельца номера я не ищу"))
        // dorks only for a site, never for people, phones or emails
        assertEquals(Step("say", Dorks.ONLY_DOMAIN), brain.rule("дорки для Иван Петров"))
        assertEquals(Step("say", Dorks.ONLY_DOMAIN), brain.rule("дорки по номеру +79161234567"))
        assertEquals(Step("say", Dorks.ONLY_DOMAIN), brain.rule("дорки для vasya@mail.ru"))
    }

    @Test fun osint_phone_parse() {
        val ru = PhoneCheck.check("+7 912 345-67-89")
        assertEquals("RU", ru.regionCode); assertEquals("mobile", ru.typeCode); assertTrue(ru.valid); assertTrue(ru.signs.isEmpty())
        assertEquals("RU", PhoneCheck.check("89123456789").regionCode)
        val gb = PhoneCheck.check("+44 20 7946 0958")
        assertEquals("GB", gb.regionCode); assertEquals("fixed", gb.typeCode); assertTrue(gb.signs.contains("иностранный номер"))
        assertTrue(PhoneCheck.speech(gb, false).startsWith("Номер +44 20 7946 0958"))
        val us = PhoneCheck.check("+1 650 253 0000")
        assertEquals("US", us.regionCode); assertTrue(us.valid)
        val code = PhoneCheck.check("+44", codeAsk = true)
        assertTrue(code.codeOnly); assertEquals("GB", code.regionCode); assertTrue(PhoneCheck.speech(code, false).startsWith("Код +44"))
        assertTrue(PhoneCheck.check("+7").country.contains("Россия"))
        val u = com.google.i18n.phonenumbers.PhoneNumberUtil.getInstance()
        val ex = u.getExampleNumberForType("RU", com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberType.PREMIUM_RATE)
        val prem = PhoneCheck.check("+${ex.countryCode}${ex.nationalNumber}")
        assertEquals("premium", prem.typeCode); assertTrue(prem.signs.contains("платный номер"))
        assertTrue(PhoneCheck.check("+371 20000000", bank = true).signs.any { it.contains("из банка") })
        assertTrue(PhoneCheck.check("8 800 555 35 35").signs.isNotEmpty())
        assertTrue(PhoneCheck.check("+89161234567").signs.isNotEmpty())
        assertTrue(!PhoneCheck.check("привет").ok); assertEquals(PhoneCheck.ASK_NUMBER, PhoneCheck.speech(PhoneCheck.check(""), false))
        // the search buttons only search for reviews, nothing about the owner
        val links = PhoneCheck.searchLinks("+79123456789")
        assertTrue(links.getString("Google").contains("%D0%BE%D1%82%D0%B7%D1%8B%D0%B2%D1%8B"))
    }

    @Test fun osint_dorks() {
        val d = Dorks.build("example.com")
        assertTrue(d.size in 15..25)
        assertTrue(d.all { "site:" in it.q && "example.com" in it.q && "{d}" !in it.q })
        assertEquals(Dorks.GROUPS.toSet(), d.map { it.group }.toSet())
        assertTrue(d.none { "@" in it.q || "intext:\"+7" in it.q })
        assertEquals("example.com", Dorks.target("https://www.example.com/page")); assertNull(Dorks.target("8.8.8.8")); assertNull(Dorks.target("Иван Петров"))
        assertTrue(Dorks.url("yandex", d[0].q).startsWith("https://yandex.ru/search/?text=site%3Aexample.com"))
        assertTrue(Dorks.speech("example.com", true).startsWith(Dorks.WARN)); assertTrue(!Dorks.speech("example.com", false).contains(Dorks.WARN))
    }

    @Test fun osint_photo_strip() {
        fun seg(m: Int, payload: ByteArray): ByteArray { val n = payload.size + 2; return byteArrayOf(0xFF.toByte(), m.toByte(), (n shr 8).toByte(), n.toByte()) + payload }
        val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + seg(0xE0, "JFIF\u0000123456789".toByteArray()) +
            seg(0xE1, "Exif\u0000\u0000GPS55.75,37.61".toByteArray()) + seg(0xFE, "hello".toByteArray()) +
            seg(0xE2, "ICC_PROFILE\u0000xy".toByteArray()) + seg(0xDB, byteArrayOf(1, 2)) + seg(0xDA, byteArrayOf(0)) +
            byteArrayOf(0x11, 0x22, 0x33, 0xFF.toByte(), 0, 0x44, 0xFF.toByte(), 0xD9.toByte())
        assertTrue(PhotoMeta.hasMeta(jpg))
        val out = PhotoMeta.stripJpeg(jpg)!!
        val s = String(out, Charsets.ISO_8859_1)
        assertTrue(!PhotoMeta.hasMeta(out)); assertTrue("GPS" !in s); assertTrue("hello" !in s)
        assertTrue("JFIF" in s); assertTrue("ICC_PROFILE" in s); assertTrue(s.endsWith("\u0011\u0022\u0033\u00FF\u0000\u0044\u00FF\u00D9"))
        assertNull(PhotoMeta.stripJpeg("not a jpeg".toByteArray()))
        assertEquals("12.03.2024 18:05", PhotoMeta.exifDate("2024:03:12 18:05:11")); assertEquals("", PhotoMeta.exifDate("0000:00:00 00:00:00"))
        assertTrue(PhotoMeta.speech(4000, 3000, "", "", true).contains("есть геометка"))
        assertTrue(PhotoMeta.GEO_CHECKLIST.size >= 6)
    }

    @Test fun mail_headers() {
        val h = "Received: from mail.evil.ru (mail.evil.ru [203.0.113.7])\n\tby mx.google.com with ESMTPS; Fri, 25 Dec 2026 10:00:00 +0000\n" +
            "Received: from localhost (10.0.0.5) by mail.evil.ru; Fri, 25 Dec 2026 08:00:00 +0000\n" +
            "Authentication-Results: mx.google.com; spf=fail smtp.mailfrom=evil.ru; dkim=none; dmarc=fail header.from=bank.com\n" +
            "Return-Path: <x@evil.ru>\nFrom: Bank <support@bank.com>\nReply-To: <help@other.net>\nSubject: Срочно\n\nbody"
        assertTrue(MailHdr.looksLikeHeaders(h)); assertTrue(!MailHdr.looksLikeHeaders("привет, как дела"))
        val r = MailHdr.analyze(h)
        assertTrue(r.ok); assertEquals("fail", r.spf); assertEquals("fail", r.dmarc); assertEquals("203.0.113.7", r.originIp)
        assertEquals(2, r.hops.size); assertEquals(7200L, r.hops[1].delaySec)
        assertTrue(r.flags.size >= 4); assertTrue(MailHdr.isPrivate("192.168.1.1") && !MailHdr.isPrivate("8.8.8.8"))
        assertTrue(MailHdr.speech(r).contains("Внимание"))
        assertEquals("osint", MailHdr.parse("Джарвис, разбери заголовки письма")?.a); assertEquals("osint", MailHdr.parse("это фишинг")?.a)
        assertNull(MailHdr.parse("открой почту")); assertEquals(MailHdr.NEED, MailHdr.speech(MailHdr.analyze("hello")))
    }

    @Test fun link_check() {
        val bad = LinkCheck.analyze("http://sberbank-login.xyz/verify")
        assertTrue(bad.ok); assertEquals("danger", LinkCheck.verdict(bad)); assertEquals("sberbank-login.xyz", bad.host)
        assertEquals("danger", LinkCheck.verdict(LinkCheck.analyze("https://192.168.4.4/login")))
        assertEquals("danger", LinkCheck.verdict(LinkCheck.analyze("https://google.com@evil.net/x")))
        assertEquals("ok", LinkCheck.verdict(LinkCheck.analyze("https://www.sberbank.ru/ru/person")))
        assertTrue(LinkCheck.analyze("https://bit.ly/3abc").flags.any { it.contains("Сокращённая") })
        assertTrue(!LinkCheck.analyze("привет, как дела").ok)
        assertEquals("osint", LinkCheck.parse("Джарвис, проверь ссылку")?.a); assertEquals("link|", LinkCheck.parse("безопасна ли эта ссылка")?.v)
        assertEquals("link|https://a.ru/x", LinkCheck.parse("проверь ссылку https://a.ru/x")?.v)
        assertNull(LinkCheck.parse("открой ссылку")); assertEquals(LinkCheck.NEED, LinkCheck.speech(LinkCheck.analyze("")))
    }

    @Test fun my_net() {
        assertEquals("me", MyNet.parse("какой у меня айпи")); assertEquals("me", MyNet.parse("работает ли впн?")); assertEquals("me", MyNet.parse("что видно обо мне в сети"))
        assertNull(MyNet.parse("разбор айпи 8.8.8.8")); eq("какой у меня айпи", "mynet me")
        val j = org.json.JSONObject("{\"status\":\"success\",\"query\":\"1.2.3.4\",\"city\":\"Казань\",\"country\":\"Россия\",\"isp\":\"Z\",\"proxy\":true}")
        assertTrue(MyNet.speech(j)!!.contains("1.2.3.4") && MyNet.speech(j)!!.contains("VPN"))
        assertNull(MyNet.speech(org.json.JSONObject("{\"status\":\"fail\"}")))
    }

    @Test fun subs_voice() {
        assertEquals("example.com", Subs.parse("найди поддомены example.com")); assertEquals("a.ru", Subs.parse("поддомены сайта a.ru")); assertNull(Subs.parse("поддомены"))
        eq("поддомены example.com", "subs example.com")
        val j = "[{\"name_value\":\"mail.a.ru\\nwww.a.ru\",\"common_name\":\"a.ru\"}]"
        val n = FullRecon.crtNames(j, "a.ru")
        assertTrue(Subs.speech("a.ru", n.first, n.second).contains("mail, www"))
        assertTrue(Subs.speech("a.ru", emptyList(), 0).contains("не нашлось"))
    }

    @Test fun archive_voice() {
        assertEquals("example.com", Archive.parse("есть ли архив сайта example.com")); assertEquals("example.com", Archive.parse("как выглядел сайт example.com раньше"))
        assertEquals("a.ru", Archive.parse("старая версия сайта a.ru")); assertNull(Archive.parse("открой архив")); eq("архив сайта example.com", "archive example.com")
        val j = org.json.JSONObject("{\"archived_snapshots\":{\"closest\":{\"available\":true,\"timestamp\":\"20200305101010\",\"url\":\"http://web.archive.org/web/2020/http://a.ru/\"}}}")
        val r = Archive.result("a.ru", j); assertTrue(r.first.contains("5 марта 2020") && r.second!!.startsWith("https://"))
        assertEquals(Archive.NONE, Archive.result("a.ru", org.json.JSONObject("{\"archived_snapshots\":{}}")).first)
    }

    @Test fun all_check_detect() {
        assertEquals("domain", AllCheck.detect("example.com"))
        assertEquals("ip", AllCheck.detect("8.8.8.8"))
        assertEquals("url", AllCheck.detect("https://sberbank-login.xyz/verify?id=1"))
        assertEquals("phone", AllCheck.detect("+7 912 345-67-89"))
        assertEquals("email", AllCheck.detect("support@bank.com"))
        val h = "Received: from mail.evil.ru (mail.evil.ru [203.0.113.7])\n\tby mx.google.com with ESMTPS; Fri, 25 Dec 2026 10:00:00 +0000\n" +
            "Authentication-Results: mx.google.com; spf=fail smtp.mailfrom=evil.ru; dkim=none; dmarc=fail header.from=bank.com\n" +
            "Return-Path: <x@evil.ru>\nFrom: Bank <support@bank.com>\nSubject: Срочно\n\nПерейдите https://bank-secure.top/login"
        assertEquals("headers", AllCheck.detect(h))
        val he = AllCheck.extract(h)
        assertEquals("headers", he[0].kind)
        assertTrue(he.any { it.kind == "maildomain" && it.value == "bank.com" }); assertTrue(he.any { it.kind == "maildomain" && it.value == "evil.ru" })
        assertTrue(he.any { it.kind == "ip" && it.value == "203.0.113.7" }); assertTrue(he.any { it.kind == "url" && it.value == "https://bank-secure.top/login" })
        assertEquals("mixed", AllCheck.detect("Ваша карта заблокирована, звоните +7 912 345-67-89 или зайдите на sberbank-help.top"))
        assertEquals("none", AllCheck.detect("привет, как дела? встречаемся в 10.30, файл отчет.pdf, версия 7.2"))
        assertEquals("none", AllCheck.detect("   "))
        assertEquals("osint all|", r("Джарвис, разбери это")); assertEquals("osint all|", r("разбери всё")); assertEquals("osint all|", r("разобрать всё"))
        eq("разбери фото", "osint photo|analyze"); eq("проверь ссылку", "osint link|")
    }

    @Test fun all_check_extract() {
        val t = "Мама, это я, новый номер +7 912 345-67-89, переведи на https://bit.ly/3abc, почта ivan.petrov@mail-help.ru, сайт example.org, сервер 93.184.216.34 и 192.168.1.1"
        val e = AllCheck.extract(t)
        assertEquals(listOf("phone", "url", "maildomain", "domain", "ip"), e.map { it.kind })
        assertEquals("mail-help.ru", e[2].value)
        assertTrue(e.none { "ivan" in it.value })  // only the domain of an email, never the person
        assertTrue(e.none { it.value == "192.168.1.1" })
        // a URL and the same bare domain are one site; at most 10
        assertEquals(1, AllCheck.extract("https://example.com/a и example.com").size)
        val many = (1..15).joinToString(" ") { "site$it.com" }
        assertEquals(10, AllCheck.extract(many).size)
        // tools per kind
        assertEquals(listOf("link", "full", "dorks"), AllCheck.plan(e[1])); assertEquals(listOf("full", "dorks"), AllCheck.plan(e[3]))
        assertEquals(listOf("full"), AllCheck.plan(e[4])); assertEquals(listOf("mx"), AllCheck.plan(e[2]))
        // offline parts work without the network
        val secs = e.flatMap { AllCheck.offline(it, false) }
        assertTrue(secs.any { it.title.startsWith("Ссылка") && it.level >= 1 }); assertTrue(secs.any { it.title.startsWith("Дорки: example.org") })
        val off = secs + AllCheck.pendingSection("example.org", false, AllCheck.NET_OFF)
        val said = AllCheck.speech(e, off)
        assertTrue(said.startsWith("Итог: подозрительно") || said.startsWith("Итог: опасно")); assertTrue(said.contains("нет сети"))
        val rep = AllCheck.report(e, off, said, "сегодня")
        assertEquals("all", rep.optString("kind")); assertTrue(rep.optJSONArray("sections")!!.length() == off.size + 1)
        assertTrue(FullRecon.markdown(rep).contains("Итог"))
        // dangerous link → «опасно»
        val d = AllCheck.extract("http://sberbank-login.xyz/verify")
        assertTrue(AllCheck.speech(d, d.flatMap { AllCheck.offline(it, false) }).startsWith("Итог: опасно"))
        // a clean-looking number alone → «безопасно»
        val p = AllCheck.extract("+7 912 345-67-89")
        assertTrue(AllCheck.speech(p, p.flatMap { AllCheck.offline(it, false) }).startsWith("Итог: безопасно"))
        // network judge: a fresh domain is suspicious
        val rs = listOf(FullRecon.Res("rdap", "RDAP", "ок", org.json.JSONObject().put("created", "2026-12-20")))
        assertEquals(1, AllCheck.netJudge("x.top", rs, false, "2026-12-26").first)
        assertEquals(0, AllCheck.netJudge("x.top", listOf(FullRecon.Res("rdap", "RDAP", "ок", org.json.JSONObject().put("created", "2010-01-01"))), false, "2026-12-26").first)
    }

    @Test fun all_check_phone_no_owner() {
        val e = AllCheck.extract("звонили из банка с +371 20000000, кто владелец?")
        val ph = e.single { it.kind == "phone" }
        assertEquals(listOf("phone"), AllCheck.plan(ph))
        for (k in listOf("url", "domain", "ip", "maildomain", "phone", "headers"))
            assertTrue(AllCheck.plan(AllCheck.Ent(k, "x")).none { it in setOf("owner", "breach", "nick", "people", "me") })
        val secs = AllCheck.offline(ph, AllCheck.bankContext("звонили из банка"))
        assertEquals(1, secs.size); assertEquals(2, secs[0].level)
        assertTrue(secs[0].lines.contains("Владельца номера Джарвис не ищет."))
        assertTrue(secs[0].lines.none { Regex("(?i)фио|имя владельца|зарегистрирован на").containsMatchIn(it) })
        assertTrue(AllCheck.needsNet(ph).not())
    }
}
