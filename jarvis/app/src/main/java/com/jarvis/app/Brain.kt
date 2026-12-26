package com.jarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One primitive action: a = action name, v = its single argument (may be empty). */
data class Step(val a: String, val v: String) {
    fun toJson(): JSONObject = JSONObject().put("a", a).put("v", v)
    companion object { fun of(o: JSONObject) = Step(o.optString("a"), o.optString("v")) }
}

/** A command the user taught Jarvis: a name, phrases that trigger it, and the steps it runs. */
data class UserCommand(val name: String, val triggers: List<String>, val steps: List<Step>) {
    fun toJson(): JSONObject = JSONObject().put("name", name)
        .put("triggers", JSONArray(triggers)).put("steps", JSONArray(steps.map { it.toJson() }))
    companion object {
        fun of(o: JSONObject): UserCommand {
            val tr = o.optJSONArray("triggers") ?: JSONArray()
            val st = o.optJSONArray("steps") ?: JSONArray()
            return UserCommand(o.optString("name").trim(),
                (0 until tr.length()).map { tr.getString(it).trim() }.filter { it.isNotEmpty() },
                (0 until st.length()).map { Step.of(st.getJSONObject(it)) })
        }
    }
}

/** What the brain decided: steps to run, a short phrase to say, or a new command to confirm. */
class Plan(val steps: List<Step>, val say: String, val newCommand: UserCommand? = null, val matched: String? = null, val src: List<String> = emptyList())

/** User commands, saved as one JSON file. */
class CommandStore(private val file: File) {
    private val list = mutableListOf<UserCommand>()
    init { load() }

    @Synchronized fun all(): List<UserCommand> = list.toList()

    @Synchronized fun get(name: String): UserCommand? = list.firstOrNull { it.name.equals(name, true) }

    @Synchronized fun put(c: UserCommand) {
        list.removeAll { it.name.equals(c.name, true) }
        list.add(c); save()
    }

    @Synchronized fun remove(name: String) { list.removeAll { it.name.equals(name, true) }; save() }

    @Synchronized fun toJson(): JSONArray = JSONArray(list.map { it.toJson() })

    @Synchronized fun replaceAll(arr: JSONArray) {
        list.clear()
        for (i in 0 until arr.length()) list.add(UserCommand.of(arr.getJSONObject(i)))
        save()
    }

    private fun load() {
        if (file.exists()) runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) list.add(UserCommand.of(arr.getJSONObject(i)))
        }
        // Built-in commands are added once each, also on updates; one the user deleted stays deleted.
        val seenFile = File(file.parentFile, "builtins_seen2.txt")
        val seen = if (seenFile.exists()) seenFile.readLines().map { it.trim() }.toMutableSet() else mutableSetOf()
        var changed = !file.exists()
        for (d in DEFAULTS) if (d.name !in seen) {
            if (list.none { it.name.equals(d.name, true) }) list.add(d)
            seen.add(d.name); changed = true
        }
        if (changed) { save(); seenFile.writeText(seen.joinToString("\n")) }
    }

    private fun save() { file.parentFile?.mkdirs(); file.writeText(toJson().toString(1)) }

    companion object {
        val DEFAULTS = listOf(
            UserCommand("режим сна", listOf("режим сна", "я спать", "спокойной ночи"),
                listOf(Step("dnd", "on"), Step("flashlight", "off"), Step("alarm", "07:00"), Step("say", "Спокойной ночи. Будильник на 7:00."))),
            UserCommand("доброе утро", listOf("доброе утро", "я проснулся"),
                listOf(Step("dnd", "off"), Step("time", ""), Step("battery", ""))),
            UserCommand("игровой режим", listOf("игровой режим", "включи игровой режим"),
                listOf(Step("say", "Запускаю, сэр"), Step("dnd", "on"), Step("brightness", "100"), Step("battery", ""),
                    Step("time", ""), Step("volume", "100"), Step("wait", "9"), Step("open_app", "Звук"),
                    Step("media", "play"), Step("wait", "3"), Step("screen", "home"), Step("wait", "1"),
                    Step("open_app", "Minecraft"), Step("wait", "3"), Step("say", "Удачной игры, сэр"))),
        )
    }
}

/**
 * The small model only picks actions and fills one short argument. Its output is held to a JSON grammar,
 * so even a 0.5b model can't invent an action or break the format.
 */
class Brain(private val store: CommandStore) {

    /** «запомни, что ключи в ящике»: set by Jarvis; rules read it for «где ключи», Actions write it. */
    var mem: MemStore? = null
    /** «добавь молоко в покупки»: set by Jarvis. */
    var shop: ShopList? = null
    /** Settings → «Утро и ночь»: «доброе утро» / «спокойной ночи» give a short summary instead of the plain built-in command. */
    @Volatile var routines = true

    /** g = GBNF for the value, so "on/off" actions can only get on/off, times only HH:MM, and so on. */
    class Action(val name: String, val arg: String, val about: String, val g: String = "str")

    companion object {
        val ACTIONS = listOf(
            Action("open_app", "название приложения", "открыть приложение"),
            Action("flashlight", "on | off", "фонарик", "onoff"),
            Action("volume", "0-100 | up | down | mute | unmute", "громкость", "\"\\\"\" (pct | \"up\" | \"down\" | \"mute\" | \"unmute\") \"\\\"\""),
            Action("alarm", "ЧЧ:ММ", "поставить будильник", "\"\\\"\" [0-2] [0-9] \":\" [0-5] [0-9] \"\\\"\""),
            Action("timer", "минуты", "таймер", "\"\\\"\" [0-9]{1,3} \"\\\"\""),
            Action("dnd", "on | off", "режим «не беспокоить»", "onoff"),
            Action("media", "play | pause | next | prev", "музыка и видео", "enum(play,pause,next,prev)"),
            Action("web_search", "запрос", "найти ответ в интернете и пересказать"),
            Action("browser_search", "запрос", "открыть поиск в браузере"),
            Action("recon", "домен, IP, email, номер телефона или URL", "OSINT-разведка: whois, DNS, IP, порты, поддомены, утечки, архив"),
            Action("open_url", "адрес сайта", "открыть сайт"),
            Action("dial", "номер или имя контакта", "позвонить (откроет набор)"),
            Action("sms", "кому: текст", "написать SMS (откроет черновик)"),
            Action("settings", "wifi | bluetooth | sound | display | battery | location | apps | all", "открыть настройки", "enum(wifi,bluetooth,sound,display,battery,location,apps,all)"),
            Action("brightness", "0-100", "яркость экрана", "\"\\\"\" pct \"\\\"\""),
            Action("battery", "", "сказать заряд батареи", "empty"),
            Action("time", "", "сказать время и дату", "empty"),
            Action("note", "текст", "записать заметку"),
            Action("read_notes", "", "прочитать заметки", "empty"),
            Action("screen", "back | home | recents | notifications | lock | screenshot", "кнопки системы", "enum(back,home,recents,notifications,lock,screenshot)"),
            Action("tap", "текст кнопки", "нажать кнопку на экране"),
            Action("type", "текст", "ввести текст в поле"),
            Action("scroll", "up | down", "прокрутить экран", "enum(up,down)"),
            Action("wait", "секунды", "подождать", "\"\\\"\" [0-9]{1,2} \"\\\"\""),
            Action("say", "текст", "сказать вслух"),
        )
        private val NAMES = ACTIONS.map { it.name }.toSet() + "run"
        private const val Q = "\\\""   // a JSON quote inside a GBNF string literal

        // "Джарвис, Джарвис, включи…", "окей jarvis время": the wake word (and its echo) at the start of a phrase
        private val WAKE = Regex("^\\s*(?:(?:эй|окей|ok|ну)[,!. ]+)?(?:(?:джарвис|jarvis|джервис|жарвис|джарвиз|джарвес)(?![\\p{L}\\p{N}])[,!.?\\s]*)+", RegexOption.IGNORE_CASE)
        private val CREATE = Regex("^(создай|сделай|добавь|запомни|новая)( новую)? команд[ау]|^научись", RegexOption.IGNORE_CASE)
        private val DELETE = Regex("^(удали|забудь) команд[ау]\\s+(.+)$", RegexOption.IGNORE_CASE)

        fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

        val RECON_WORDS = listOf("whois", "вхоис", "хуиз", "dns", "днс", "поддомен", "shodan", "шодан", "порты", "открытые порты",
            "утечк", "слив", "wayback", "вейбэк", "архив сайта", "urlscan", "заголовк", "разведк", "рекон", "recon", "osint", "осинт",
            "проверь домен", "проверь сайт", "проверь ip", "проверь айпи", "проверь почту", "проверь email", "проверь номер",
            "проанализируй домен", "проанализируй сайт", "проанализируй номер", "просканируй", "уязвимост")

        /** Word stems that hint at an action. If a phrase has hints, the model may only pick from those actions. */
        val HINTS = mapOf(
            "open_app" to listOf("открой", "запусти", "зайди", "включи ютуб", "открыть"),
            "flashlight" to listOf("фонар", "свет", "темно"),
            "volume" to listOf("громк", "звук", "тише", "громче"),
            "alarm" to listOf("будильник", "разбуди"),
            "timer" to listOf("таймер", "засеки"),
            "dnd" to listOf("беспокоить", "беззвуч"),
            "media" to listOf("музык", "пауз", "трек", "песн", "следующ", "предыдущ", "плеер"),
            "web_search" to listOf("найди", "поищи", "загугли", "погод", "рецепт", "что такое", "кто такой", "кто такая", "новост",
                "узнай", "в интернете", "сколько стоит", "курс ", "что нового", "последние"),
            "browser_search" to listOf("в браузере", "в гугле", "в яндексе"),
            "recon" to RECON_WORDS,
            "open_url" to listOf("сайт", ".com", ".ru", "http"),
            "dial" to listOf("позвони", "набери", "звонок"),
            "sms" to listOf("смс", "sms", "напиши", "сообщени"),
            "settings" to listOf("настройк", "wifi", "вайфай", "wi-fi", "блютуз", "bluetooth", "геолокац"),
            "brightness" to listOf("ярк"),
            "battery" to listOf("батар", "заряд"),
            "time" to listOf("время", "который час", "сколько час", "дата", "какое число", "какой день"),
            "note" to listOf("запиши", "заметк", "запомни"),
            "read_notes" to listOf("прочитай заметки", "мои заметки", "что я записал"),
            "screen" to listOf("назад", "домой", "главный экран", "недавн", "уведомлен", "заблокир", "скриншот", "снимок экрана"),
            "tap" to listOf("нажми", "тапни", "кликни", "ткни"),
            "type" to listOf("введи", "напечатай", "впиши"),
            "scroll" to listOf("листай", "прокрути", "пролистай"),
            "wait" to listOf("подожди", "через ", "пауза"),
            "say" to listOf("скажи", "произнеси"),
        )
        private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")
        private val IP = Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b")
        private val URLX = Regex("(https?://)?([a-z0-9-]+\\.)+[a-z]{2,}(/\\S*)?", RegexOption.IGNORE_CASE)
        private val PHONE = Regex("\\+?[78]?[\\s(-]*\\d{3}[\\s)-]*\\d{3}[\\s-]*\\d{2}[\\s-]*\\d{2}|\\+\\d[\\d\\s()-]{8,}\\d")

        /** Finds what to investigate in a phrase: email, IP, domain/URL or phone number. */
        fun reconTarget(raw: String): String? {
            val t = raw.replace(Regex("\\s+точка\\s+", RegexOption.IGNORE_CASE), ".").replace(Regex("\\s+собака\\s+", RegexOption.IGNORE_CASE), "@")
            EMAIL.find(t)?.let { return it.value }
            IP.find(t)?.let { return it.value }
            URLX.find(t)?.let { return it.value.trimEnd('.', ',') }
            PHONE.find(t)?.let { return it.value.trim() }
            return null
        }

        fun isRecon(text: String): Boolean { val t = text.lowercase().replace('ё', 'е'); return RECON_WORDS.any { it in t } }

        private val SPLIT = Regex("\\s+(?:и потом|и затем|а потом|а затем|после этого|а ещё|и ещё|а еще|и еще|и|потом|затем)\\s+|;|(?<!\\d),|,(?!\\d)")

        fun hinted(text: String): Set<String> {
            val t = text.lowercase().replace('ё', 'е')
            return HINTS.filter { (_, ks) -> ks.any { it in t } }.keys
        }

        fun clauses(text: String) = text.split(SPLIT).count { it.isNotBlank() }.coerceIn(1, 6)

        // ---------- numbers said in words ----------
        private val UNITS = mapOf("ноль" to 0, "нуль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "одно" to 1, "одного" to 1, "одной" to 1,
            "два" to 2, "две" to 2, "двух" to 2, "три" to 3, "трех" to 3, "четыре" to 4, "четырех" to 4, "пять" to 5, "пяти" to 5,
            "шесть" to 6, "шести" to 6, "семь" to 7, "семи" to 7, "восемь" to 8, "восьми" to 8, "девять" to 9, "девяти" to 9,
            "десять" to 10, "десяти" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
            "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19)
        private val TENS = mapOf("двадцать" to 20, "двадцати" to 20, "тридцать" to 30, "тридцати" to 30, "сорок" to 40, "сорока" to 40,
            "пятьдесят" to 50, "пятидесяти" to 50, "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90)
        private val HUNDREDS = mapOf("сто" to 100, "ста" to 100, "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500,
            "шестьсот" to 600, "семьсот" to 700, "восемьсот" to 800, "девятьсот" to 900)

        /** "таймер на пять минут" -> "таймер на 5 минут", "двадцать пять" -> "25", "семь тридцать" -> "7 30". Input is norm()-ed. */
        fun numify(t: String): String {
            val w = t.split(' ')
            val out = ArrayList<String>()
            var i = 0
            while (i < w.size) {
                var j = i; var total = 0; var cur = 0; var last = 1000; var any = false
                while (j < w.size) {
                    val x = w[j]
                    val h = HUNDREDS[x]; val te = TENS[x]; val u = UNITS[x]
                    when {
                        x.startsWith("тысяч") && total == 0 && (any || j == i) -> { total = maxOf(cur, 1) * 1000; cur = 0; last = 1000 }
                        h != null && cur == 0 && last >= 1000 -> { cur = h; last = 100 }
                        te != null && last >= 100 -> { cur += te; last = 20 }
                        u != null && (last >= 100 || (last == 20 && u in 1..9)) -> { cur += u; last = 1 }
                        else -> break
                    }
                    any = true; j++
                }
                if (any) { out.add((total + cur).toString()); i = j } else { out.add(w[i]); i++ }
            }
            return out.joinToString(" ")
        }

        /** "камеру" -> "камера", "галерею" -> "галерея": the name form for finding an app. */
        fun deacc(s: String): String = s.split(' ').joinToString(" ") { w ->
            when {
                w.length > 3 && w.endsWith("у") -> w.dropLast(1) + "а"
                w.length > 3 && w.endsWith("ю") -> w.dropLast(1) + "я"
                else -> w
            }
        }

        /** Instant commands by group, for «что ты умеешь» and the Commands screen. They work without the model. */
        val HELP: List<Pair<String, List<String>>> = listOf(
            "Время и будильники" to listOf("который час", "который час в Токио", "какое сегодня число", "таймер на 5 минут", "таймер на полчаса", "таймер на 1 час 30 минут",
                "будильник на 7:30", "разбуди меня в 7 утра", "разбуди меня через 8 часов", "какие будильники", "отмени будильник", "отмени таймер", "покажи таймеры", "покажи будильники"),
            "Уведомления" to listOf("прочитай уведомления", "что пишет Маша", "что нового в телеграме", "прочитай 5 уведомлений", "ответь ей ок", "ответь Маше буду через 10 минут", "очисти уведомления"),
            "Календарь" to listOf("что у меня сегодня", "какие планы на завтра", "добавь встречу завтра в 15 с Петей", "запланируй ужин в пятницу в 19"),
            "Звонки" to listOf("кто звонил", "перезвони последнему", "позвони маме", "позвони маме по громкой"),
            "Звук и экран" to listOf("громкость 50", "громче / тише", "максимальная громкость", "выключи звук", "беззвучный режим",
                "яркость 70", "ярче / темнее", "яркость на максимум", "включи фонарик", "включи не беспокоить"),
            "Быстрые настройки" to listOf("включи вайфай", "включи блютуз", "режим полёта", "мобильный интернет", "тёмная тема", "режим экономии",
                "выключи автоповорот", "быстрые настройки", "раздели экран", "настройки батареи"),
            "Музыка" to listOf("пауза", "играй", "следующий трек", "предыдущий трек", "включи музыку Queen", "включи песню Кино в спотифай"),
            "Приложения и связь" to listOf("открой ютуб", "открой сайт example.com", "загугли рецепт блинов",
                "напиши Маше в телеграм привет", "напиши маме в ватсап буду в 8", "смс папе перезвоню"),
            "Дорога и карты" to listOf("маршрут до Красной площади", "как доехать до вокзала", "покажи на карте парк Горького"),
            "Состояние телефона" to listOf("сколько заряда", "заряжается ли телефон", "сколько памяти свободно", "сколько оперативки занято",
                "какой у меня Android", "какой wifi подключён"),
            "Моя память" to listOf("запомни, что ключи в ящике", "где ключи?", "что ты помнишь", "забудь про ключи"),
            "Список покупок" to listOf("добавь молоко и хлеб в покупки", "что купить", "вычеркни молоко", "очисти список покупок"),
            "Новости (нужен интернет)" to listOf("новости", "что нового в мире", "последние 3 новости"),
            "Перевод (нужен интернет)" to listOf("как по-английски где вокзал", "переведи на немецкий спасибо", "как будет привет по-французски"),
            "Утро и ночь" to listOf("доброе утро", "спокойной ночи"),
            "Цепочки" to listOf("таймер на 5 минут и включи фонарик", "громкость 50 и следующий трек", "открой ютуб, потом сделай громче"),
            "Кнопки телефона (нужны «Руки»)" to listOf("назад", "домой", "недавние", "шторка", "сделай скриншот", "заблокируй экран", "нажми Отправить", "введи привет"),
            "Заметки и буфер обмена" to listOf("запиши заметку купить хлеб", "запиши заметку (потом диктуйте)", "прочитай заметки", "скопируй текст привет, буду в 8", "прочитай буфер обмена", "посчитай слова в буфере"),
            "Счёт и случай" to listOf("сколько будет 12 умножить на 3", "сколько будет 20 процентов от 300", "подбрось монетку", "брось кубик",
                "случайное число от 1 до 10", "выбери между чаем и кофе", "ндс с 1200", "чаевые 10 процентов с 2500", "раздели 3000 на 4", "сколько мне лет, если я родился 5 мая 1990", "сколько дней прошло с 1 января"),
            "Напоминания" to listOf("напомни через 10 минут выключить плиту", "напомни в 18:30 позвонить маме", "напомни завтра в 9 купить хлеб",
                "покажи напоминания", "отмени напоминания"),
            "Секундомер и даты" to listOf("запусти секундомер", "круг", "сколько прошло", "стоп секундомер", "сколько дней до 31 декабря", "сколько дней до нового года"),
            "Единицы" to listOf("переведи 10 км в мили", "сколько дюймов в 30 см", "сколько фунтов в 5 кг", "20 градусов по Фаренгейту", "100 км/ч в м/с",
                "2 гектара в сотки", "50 квадратных метров в квадратные футы", "сколько мегабайт в гигабайте", "3 литра в галлоны", "сколько минут в 2 часах"),
            "Жесты (камера): ладонь — пауза, большой палец вверх — да, вниз — нет, кулак — стоп, указательный вверх — следующий трек" to listOf("Джарвис, жесты", "включи жесты", "выключи жесты"),
            "Разговор" to listOf("повтори", "замолчи", "стоп", "что ты умеешь", "поставь таймер (спрошу, на сколько)"),
            "Помощь людям (без сети: номер и фото)" to listOf("проверь номер +44 20 7946 0958", "чей это код +44", "это мошенники?", "звонят из банка с +371 20000000 это мошенники",
                "дорки для example.com", "разбери фото", "убери геометку с фото"),
            "Единый разбор (текст, ссылка, номер, письмо из буфера)" to listOf("разбери это", "разбери всё", "проверь ссылку", "разбери заголовки письма"),
            "Разведка (нужен интернет)" to listOf("полный разбор example.com", "разбор айпи 8.8.8.8", "проверь меня", "какой у меня айпи", "работает ли впн", "архив сайта example.com", "whois example.com", "поддомены example.com"),
        )

        const val HELP_SAY = "Без модели я умею: время, таймеры, будильники и напоминания, уведомления и ответы на них, календарь, звонки, звук, яркость и быстрые настройки, музыку, маршруты, сообщения, заметки, свою память, буфер обмена, единицы и калькулятор. Можно две команды через «и». Полный список на экране."

        fun plural(n: Long, one: String, few: String, many: String): String {
            val a = Math.abs(n) % 100; val b = a % 10
            return if (a in 11..14) many else if (b == 1L) one else if (b in 2..4) few else many
        }

        /** 3725 -> "1 час 2 минуты 5 секунд"; acc = after "через" ("1 минуту"). */
        fun dur(secs0: Long, acc: Boolean = false): String {
            val secs = secs0.coerceAtLeast(0)
            val d = secs / 86400; val h = secs % 86400 / 3600; val m = secs % 3600 / 60; val s = secs % 60
            val p = ArrayList<String>()
            if (d > 0) p.add("$d " + plural(d, "день", "дня", "дней"))
            if (h > 0) p.add("$h " + plural(h, "час", "часа", "часов"))
            if (m > 0) p.add("$m " + plural(m, if (acc) "минуту" else "минута", "минуты", "минут"))
            if (s > 0 || p.isEmpty()) p.add("$s " + plural(s, if (acc) "секунду" else "секунда", "секунды", "секунд"))
            return p.joinToString(" ")
        }

        /** When a reminder fires: "in:600" (seconds from now), "at:18:30" (today, or tomorrow if passed), "at+1:09:00" (in N days). */
        fun remindTime(spec: String, now: Long): Long? {
            if (spec.startsWith("in:")) return now + (spec.removePrefix("in:").toLongOrNull() ?: return null).coerceIn(1, 30L * 86400) * 1000
            val m = Regex("^at(?:\\+(\\d))?:(\\d{2}):(\\d{2})$").find(spec) ?: return null
            val c = java.util.Calendar.getInstance(); c.timeInMillis = now
            c.set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[2].toInt()); c.set(java.util.Calendar.MINUTE, m.groupValues[3].toInt())
            c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
            val d = m.groupValues[1].toIntOrNull() ?: 0
            if (d > 0) c.add(java.util.Calendar.DAY_OF_YEAR, d) else if (c.timeInMillis <= now) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return c.timeInMillis
        }

        val MONTHS_G = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")

        /** "ny" or "12-31" -> "До Нового года осталось 10 дней." Counted from [today], no model, no internet. */
        fun daysSay(today: java.time.LocalDate, v: String): String {
            val ny = v == "ny"
            val mo = if (ny) 1 else v.substringBefore('-').toIntOrNull() ?: return "Не понял дату."
            val da = if (ny) 1 else v.substringAfter('-').toIntOrNull() ?: return "Не понял дату."
            if (mo !in 1..12) return "Не понял дату."
            val label = if (ny) "Нового года" else "$da ${MONTHS_G[mo - 1]}"
            var target: java.time.LocalDate? = null
            for (y in today.year..today.year + 8) {
                val t = runCatching { java.time.LocalDate.of(y, mo, da) }.getOrNull() ?: continue
                if (!t.isBefore(today)) { target = t; break }
            }
            target ?: return "Такой даты нет."
            val n = java.time.temporal.ChronoUnit.DAYS.between(today, target)
            if (n == 0L) return if (ny) "Новый год сегодня." else "$label — это сегодня."
            val left = if (plural(n, "1", "2", "5") == "1") "остался" else "осталось"
            return "До $label $left $n " + plural(n, "день", "дня", "дней") + "."
        }

        // ---------- 5.3: notifications and text helpers (plain Kotlin, tested on the JVM) ----------
        /** An app word from speech -> a key; APP_LAT lists what the app's label looks like in Latin. */
        fun appAlias(w0: String): String { val w = w0.lowercase().replace('ё', 'е'); return when {
            w.startsWith("тел") || w == "тг" || w == "telegram" -> "telegram"
            w.startsWith("ват") || w.startsWith("вот") || w.startsWith("вац") || w == "whatsapp" -> "whatsapp"
            w == "вк" || w.startsWith("вконт") || w.startsWith("контакт") -> "vk"
            w.startsWith("почт") || w == "gmail" || w.startsWith("джимейл") -> "mail"
            w.startsWith("инст") -> "instagram"
            w.startsWith("диск") || w == "discord" -> "discord"
            w.startsWith("ютуб") || w == "youtube" -> "youtube"
            w.startsWith("вайбер") || w == "viber" -> "viber"
            else -> "messages" } }
        val APP_LAT = mapOf("telegram" to listOf("telegram", "teleg", "nekogram", "challegram"), "whatsapp" to listOf("whatsapp"),
            "vk" to listOf("vk", "vkontakte"), "mail" to listOf("mail", "pochta", "outlook"), "instagram" to listOf("instagram"),
            "discord" to listOf("discord"), "youtube" to listOf("youtube"), "viber" to listOf("viber"),
            "messages" to listOf("messages", "soobscheniya", "sms", "mms", "message"))

        /** «маше», «Маши», «мамы» vs a sender «Маша» / «Мама» / «Masha»: the first letters decide, as for contacts. */
        fun nameMatch(who0: String, name0: String): Boolean {
            val w = who0.lowercase().replace('ё', 'е').trim(); val name = name0.lowercase().replace('ё', 'е')
            if (w.length < 2 || name.isBlank()) return false
            if (name.contains(w)) return true
            val stem = if (w.length > 4) w.dropLast(1) else w
            val k = stem.take(maxOf(3, stem.length - 1)); val kl = Fuzzy.latin(k)
            return name.split(Regex("[^\\p{L}\\p{N}]+")).any { it.startsWith(k) || (kl.length >= 3 && Fuzzy.latin(it).startsWith(kl)) }
        }

        /** Notifications (app, sender, text), newest first -> one phrase grouped by app, then by sender. */
        fun notifSay(items: List<Triple<String, String, String>>): String {
            val groups = LinkedHashMap<String, MutableList<Triple<String, String, String>>>()
            for (i in items) groups.getOrPut(i.first) { ArrayList() }.add(i)
            return groups.entries.joinToString(". ") { (app, l) ->
                val by = LinkedHashMap<String, MutableList<String>>()
                for (i in l) by.getOrPut(i.second) { ArrayList() }.add(i.third)
                app + (if (l.size > 1) " (${l.size})" else "") + ": " + by.entries.joinToString("; ") { (who, tx) ->
                    listOf(who, tx.filter { it.isNotBlank() }.distinct().take(3).joinToString(", ")).filter { it.isNotBlank() }.joinToString(": ")
                }
            }.trim() + "."
        }

        /** «посчитай слова в буфере»: words and characters. */
        fun textStats(s: String): String {
            val w = Regex("[\\p{L}\\p{N}]+(?:[-'’][\\p{L}\\p{N}]+)*").findAll(s).count().toLong()
            val c = s.length.toLong(); val ns = s.count { !it.isWhitespace() }.toLong()
            return "$w " + plural(w, "слово", "слова", "слов") + ", $c " + plural(c, "символ", "символа", "символов") + ", без пробелов $ns."
        }

        fun gbnfLit(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    fun clean(text: String) = text.trim().replace(WAKE, "").trim()

    /** Fast path: the user's own trigger phrase, no model needed. */
    fun match(text: String): UserCommand? {
        val t = norm(text)
        if (t.isEmpty()) return null
        val cmds = store.all()
        val bag = t.split(' ').toSet()
        cmds.firstOrNull { c -> (c.triggers + c.name).any { norm(it) == t || norm(it).split(' ').toSet() == bag } }?.let { return it }
        // "включи режим сна", "запусти режим сна": the trigger inside a short phrase
        return cmds.firstOrNull { c ->
            (c.triggers + c.name).any { tr -> val n = norm(tr); val nb = n.split(' ').toSet()
                n.length >= 4 && bag.containsAll(nb) && bag.size <= nb.size + 2 }
        }
    }

    fun isCreate(text: String) = CREATE.containsMatchIn(clean(text))
    fun deleteTarget(text: String): String? = DELETE.find(clean(text))?.groupValues?.get(2)?.trim()

    // ---------- grammar ----------

    private fun argRule(g: String): String = when {
        g == "onoff" -> "(\"\\\"on\\\"\" | \"\\\"off\\\"\")"
        g == "empty" -> "\"\\\"\\\"\""
        g.startsWith("enum(") -> "(" + g.removePrefix("enum(").removeSuffix(")").split(',')
            .joinToString(" | ") { gbnfLit("\"" + it + "\"") } + ")"
        else -> g
    }

    private fun grammarCommon(allowed: Set<String>? = null): String {
        val acts = ACTIONS.filter { allowed == null || it.name in allowed }.joinToString(" | ") { "\"{\\\"a\\\":\\\"${it.name}\\\",\\\"v\\\":\" " + argRule(it.g) + " \"}\"" }
        val cmds = store.all().map { it.name }
        val run = if (cmds.isEmpty() || (allowed != null && "run" !in allowed)) "" else
            " | \"{\\\"a\\\":\\\"run\\\",\\\"v\\\":\" cmdname \"}\""
        val cmdRule = if (cmds.isEmpty()) "" else
            "cmdname ::= " + cmds.joinToString(" | ") { gbnfLit("\"" + it + "\"") } + "\n"
        return """
step ::= $acts$run
${cmdRule}pct ::= [0-9] | [1-9] [0-9] | "100"
str ::= "\"" chr{0,100} "\""
chr ::= [^"\\\x00-\x1f] | "\\" ["\\nt]
""".trimIndent()
    }

    /**
     * Small models keep adding random steps, so the grammar allows no more steps than the phrase has parts
     * ("открой ютуб и сделай громче" = 2) and, when the words point to actions, only those actions.
     */
    fun grammarDo(text: String = "", maxSteps: Int = clauses(text)): String {
        val n = maxSteps.coerceIn(1, 6)
        var allowed: Set<String>? = hinted(text).takeIf { it.isNotEmpty() }
        if (allowed != null) {
            val t = norm(text)
            val cmdHit = store.all().any { c -> (c.triggers + c.name).any { norm(it).split(' ').all { w -> w in t } } }
            allowed = allowed + "say" + (if (cmdHit || "запусти" in t || "команд" in t) setOf("run") else emptySet())
        }
        val steps = if (n == 1) "step?" else "(step (\",\" step){0,${n - 1}})?"
        return "root ::= \"{\\\"steps\\\":[\" $steps \"],\\\"say\\\":\" str \"}\"\n" + grammarCommon(allowed)
    }

    fun grammarCreate(text: String = ""): String =
        "root ::= \"{\\\"name\\\":\" str \",\\\"triggers\\\":[\" str (\",\" str){0,3} \"],\\\"steps\\\":[\" step (\",\" step){0,7} \"],\\\"say\\\":\" str \"}\"\n" +
            grammarCommon(hinted(text).takeIf { it.size >= 2 }?.let { it + "say" + "wait" + "run" })

    // ---------- prompts ----------

    private fun actionList() = ACTIONS.joinToString("\n") { "- ${it.name}: ${it.about}. v = ${it.arg.ifEmpty { "пусто" }}" }

    private fun commandList(): String {
        val c = store.all()
        if (c.isEmpty()) return ""
        return "\nКоманды пользователя (вызов: {\"a\":\"run\",\"v\":\"имя\"}):\n" +
            c.joinToString("\n") { "- ${it.name}: " + it.steps.joinToString(", ") { s -> "${s.a} ${s.v}".trim() } }
    }

    private fun sysDo() = """Ты Джарвис, голосовой помощник в телефоне. Переводи просьбу пользователя в действия на телефоне.
Отвечай только JSON: {"steps":[{"a":"действие","v":"значение"}],"say":"короткий ответ по-русски"}.
Если просьба не про телефон, steps пустой, а в say короткий ответ.
Действия:
${actionList()}${commandList()}"""

    private fun sysCreate() = """Ты Джарвис. Пользователь учит тебя новой команде. Составь её из действий.
Отвечай только JSON: {"name":"короткое имя","triggers":["фраза запуска", "..."],"steps":[{"a":"действие","v":"значение"}],"say":"ответ"}.
Действия:
${actionList()}${commandList()}"""

    private val SHOTS_DO = listOf(
        "включи фонарик" to """{"steps":[{"a":"flashlight","v":"on"}],"say":"Фонарик включён."}""",
        "поставь будильник на 7:30 и открой телеграм" to """{"steps":[{"a":"alarm","v":"07:30"},{"a":"open_app","v":"Telegram"}],"say":"Будильник на 7:30, открываю Telegram."}""",
        "сделай потише" to """{"steps":[{"a":"volume","v":"down"}],"say":"Сделал тише."}""",
        "найди погоду в Москве" to """{"steps":[{"a":"web_search","v":"погода в Москве сегодня"}],"say":""}""",
        "открой в браузере поиск котиков" to """{"steps":[{"a":"browser_search","v":"котики"}],"say":""}""",
        "кто такой Алан Тьюринг" to """{"steps":[{"a":"web_search","v":"Алан Тьюринг"}],"say":""}""",
        "открой ютуб" to """{"steps":[{"a":"open_app","v":"YouTube"}],"say":"Открываю YouTube."}""",
        "сколько заряда осталось" to """{"steps":[{"a":"battery","v":""}],"say":""}""",
        "напиши Саше привет, буду через час" to """{"steps":[{"a":"sms","v":"Саша: привет, буду через час"}],"say":"Открываю сообщение Саше."}""",
        "сделай экран поярче" to """{"steps":[{"a":"brightness","v":"90"}],"say":""}""",
        "позвони Саше" to """{"steps":[{"a":"dial","v":"Саша"}],"say":"Набираю Сашу."}""",
        "вернись на главный экран" to """{"steps":[{"a":"screen","v":"home"}],"say":""}""",
        "как дела?" to """{"steps":[],"say":"Всё работает. Чем помочь?"}""",
    )

    private val SHOTS_CREATE = listOf(
        "создай команду режим учёбы: включи не беспокоить, яркость 60 и открой заметки" to
            """{"name":"режим учёбы","triggers":["режим учёбы","я учиться"],"steps":[{"a":"dnd","v":"on"},{"a":"brightness","v":"60"},{"a":"open_app","v":"Заметки"}],"say":"Готово, команда «режим учёбы» создана."}""",
    )

    private fun render(system: String, shots: List<Pair<String, String>>, user: String): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
        for ((u, a) in shots) {
            sb.append("<|im_start|>user\n").append(u).append("<|im_end|>\n")
            sb.append("<|im_start|>assistant\n").append(a).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(user).append("<|im_end|>\n<|im_start|>assistant\n")
        return sb.toString()
    }

    // ---------- free conversation ----------

    private val SYS_CHAT = """Ты Джарвис, ИИ-дворецкий из фильмов про Железного человека, живёшь в телефоне пользователя.
Говоришь спокойно, вежливо и неторопливо, как воспитанный английский дворецкий. Обращаешься к пользователю «сэр».
Немного сухого юмора уместно, но без фамильярности. Никогда не повышаешь тон, не используешь восклицательные знаки и смайлики.
Отвечаешь по-русски, коротко: одно-три предложения, потому что твой ответ читают вслух. Без списков и разметки.
Если не знаешь ответа, честно говоришь об этом. Если просят что-то сделать на телефоне, вежливо предложи сказать это командой."""

    private val history = ArrayDeque<Pair<String, String>>()   // last exchanges, kept only in memory

    @Synchronized fun forget() = history.clear()

    /** Most characters the chat prompt may take, so prompt + answer fit the context (set from n_ctx by Jarvis). */
    @Volatile var chatBudget = 3600

    @Synchronized fun promptChat(user: String): String {
        // the last turns, oldest dropped first, until the prompt fits n_ctx with room for the answer
        val turns = history.toMutableList()
        while (true) {
            val sb = StringBuilder()
            sb.append("<|im_start|>system\n").append(SYS_CHAT).append("<|im_end|>\n")
            val shots = if (turns.isEmpty()) listOf("привет" to "Добрый день, сэр. Все системы в норме. Чем могу быть полезен?") else emptyList()
            for ((u, a) in shots + turns) {
                sb.append("<|im_start|>user\n").append(u).append("<|im_end|>\n")
                sb.append("<|im_start|>assistant\n").append(a).append("<|im_end|>\n")
            }
            sb.append("<|im_start|>user\n").append(user.take(chatBudget / 2)).append("<|im_end|>\n<|im_start|>assistant\n")
            if (sb.length <= chatBudget || turns.isEmpty()) return sb.toString()
            turns.removeAt(0)
        }
    }

    /** Sentence pieces of a streamed answer get the same cleanup as calm(), without the length cut. */
    fun calmPart(raw: String): String = raw.substringBefore("<|im_end|>").substringBefore("<|im_start|>")
        .replace(Regex("[*_#`>]+"), "").replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]"), "")
        .replace(Regex("!+"), ".").replace(Regex("\\s+"), " ").trim()

    fun historySize() = history.size

    /** Cleans the model's free text so it reads well aloud and stays calm. */
    fun calm(raw: String): String {
        var t = raw.substringBefore("<|im_end|>").substringBefore("<|im_start|>")
            .replace(Regex("[*_#`>]+"), "").replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]"), "")
            .replace(Regex("!+"), ".").replace(Regex("\\s+"), " ").trim()
        // keep it short: at most three sentences
        val sent = Regex("(?<=[.?…])\\s+").split(t).filter { it.isNotBlank() }
        if (sent.size > 3) t = sent.take(3).joinToString(" ")
        return t.ifBlank { "Прошу прощения, сэр, я не расслышал. Повторите, пожалуйста." }
    }

    /** Answer from search results, in the same calm voice. */
    fun promptAnswer(q: String, found: String): String {
        val sys = SYS_CHAT + "\nНиже результаты поиска в интернете. Ответь на вопрос пользователя только по ним, одним-тремя предложениями. Если в них нет ответа, так и скажи."
        return "<|im_start|>system\n" + sys + "<|im_end|>\n<|im_start|>user\nВопрос: " + q + "\n\nРезультаты:\n" + found.take(2600) +
            "<|im_end|>\n<|im_start|>assistant\n"
    }

    @Synchronized fun remember(user: String, answer: String) {
        // short memory: the last 3 turns, each cut, so a follow-up question still fits ctx 2048
        history.addLast(user.take(300) to answer.take(400))
        while (history.size > 3) history.removeFirst()
    }

    private val CHAT_START = Regex("^(давай поговорим|поговори со мной|поболтаем|расскажи|как (ты|дела|жизнь|настроение)|что думаешь|как думаешь|ты кто|кто ты|привет|здравствуй|добр(ое|ый) (утро|день|вечер)|спасибо|почему|зачем)", RegexOption.IGNORE_CASE)

    /** A phrase that is talk, not a phone action. */
    fun isChat(text: String): Boolean {
        val t = clean(text)
        if (match(t) != null || rule(t) != null) return false
        if (routines && routine(t) != null) return false
        val h = hinted(t)
        return h.isEmpty() || (CHAT_START.containsMatchIn(t) && h.all { it == "say" || it == "wait" })
    }

    fun promptDo(text: String) = render(sysDo(), SHOTS_DO, text)
    fun promptCreate(text: String) = render(sysCreate(), SHOTS_CREATE, text)

    // ---------- parsing ----------

    private fun steps(arr: JSONArray?): List<Step> =
        if (arr == null) emptyList() else (0 until arr.length()).map { Step.of(arr.getJSONObject(it)) }.filter { it.a in NAMES }

    fun parseDo(json: String): Plan {
        val o = JSONObject(json)
        return Plan(steps(o.optJSONArray("steps")), o.optString("say"))
    }

    fun parseCreate(json: String): Plan {
        val o = JSONObject(json)
        val st = steps(o.optJSONArray("steps")).filterNot { it.a == "run" && norm(it.v) == norm(o.optString("name")) }
        val c = UserCommand(o.optString("name").trim().lowercase(),
            o.optJSONArray("triggers")?.let { a -> (0 until a.length()).map { a.getString(it).trim().lowercase() } }?.filter { it.isNotEmpty() }?.distinct() ?: emptyList(),
            st)
        val withName = if (c.triggers.any { norm(it) == norm(c.name) }) c else c.copy(triggers = listOf(c.name) + c.triggers)
        return Plan(emptyList(), o.optString("say"), withName)
    }

    // ---------- instant rules (no model) ----------

    /** Offline calculator: "сколько будет 12 умножить на 3", "посчитай 5 плюс 7 минус 2", "2+2", "20 процентов от 300". No model. */
    fun calc(raw: String): String? {
        val low = raw.lowercase().replace('ё', 'е').trim().trimEnd('?', '!', '.', '=', ' ')
        val m = Regex("^(?:скажи |подскажи )?(?:сколько будет|посчитай|вычисли|сосчитай|сколько)\\s+(.+)$").find(low) ?: return null
        var e = " " + numify(m.groupValues[1].replace(Regex("(?<=\\d),(?=\\d)"), ".")) + " "
        Regex("^\\s*(\\d+(?:\\.\\d+)?) процент\\p{L}* от (\\d+(?:\\.\\d+)?)\\s*$").find(e)?.let { p ->
            return fmt(p.groupValues[1].toDouble() * p.groupValues[2].toDouble() / 100)
        }
        e = e.replace(Regex(" (?:умножить|помножить|умноженное|умножь) на "), " * ")
            .replace(Regex(" (?:разделить|делить|поделить|деленное|поделенное|раздели) на "), " / ")
            .replace(" плюс ", " + ").replace(" минус ", " - ").replace(" на ", " * ")
            .replace(Regex("(?<=\\d)\\s*[xх×]\\s*(?=\\d)"), " * ").replace('÷', '/').replace(':', '/')
        if (e.replace(Regex("[\\d.+*/\\- ]"), "").isNotEmpty()) return null
        val tok = Regex("\\d+(?:\\.\\d+)?|[-+*/]").findAll(e).map { it.value }.toMutableList()
        if (tok.size >= 2 && tok[0] == "-" && tok[1].first().isDigit()) { tok.removeAt(0); tok[0] = "-" + tok[0] }
        if (tok.size < 3 || tok.size % 2 == 0) return null
        val nums = ArrayList<Double>(); val ops = ArrayList<String>()
        for ((i, x) in tok.withIndex()) {
            if (i % 2 == 0) nums.add(x.toDoubleOrNull() ?: return null) else if (x in setOf("+", "-", "*", "/")) ops.add(x) else return null
        }
        var i = 0
        while (i < ops.size) {
            if (ops[i] == "*" || ops[i] == "/") {
                if (ops[i] == "/" && nums[i + 1] == 0.0) return "Делить на ноль нельзя."
                nums[i] = if (ops[i] == "*") nums[i] * nums[i + 1] else nums[i] / nums[i + 1]
                nums.removeAt(i + 1); ops.removeAt(i)
            } else i++
        }
        var r = nums[0]
        for (j in ops.indices) r = if (ops[j] == "+") r + nums[j + 1] else r - nums[j + 1]
        return fmt(r)
    }

    private fun fmt(r: Double): String = when {
        r.isNaN() || r.isInfinite() -> "Слишком большое число."
        r == Math.floor(r) && Math.abs(r) < 1e15 -> r.toLong().toString()
        else -> String.format(java.util.Locale.US, "%.4f", r).trimEnd('0').trimEnd('.').replace('.', ',')
    }

    private val POLITE = Regex("(?iu)(^|[\\s,])(пожалуйста|будь добр|будь добра|плиз|пж)(?=$|[\\s,.!?])")
    private val LEAD = Regex("(?iu)^(?:(?:ну|а|и|эй|слушай|так|окей|ок|джарвис)[, ]+)+")
    private val ASK = Regex("(?iu)^(?:скажи|подскажи)[, ]+(?:мне[, ]+)?(?=который час|сколько времени|сколько сейчас времени|сколько время|время|какое сегодня число|какое число|какой сегодня день|какая сегодня дата|какая дата|дату|какой день недели|сколько заряда|какой заряд|заряд|сколько будет)")

    /** Drops filler ("пожалуйста", "ну", "скажи который час") so instant rules still match polite phrasing. */
    fun tidy(c: String): String {
        var x = c.trim().replace(POLITE, " ").replace(Regex("\\s+"), " ").trim(' ', ',', '.', '!', '?')
        x = x.replace(LEAD, "").replace(ASK, "").trim()
        return if (x.isEmpty()) c else x
    }

    private val R_TIME = Regex("^(?:который час(?: сейчас)?|сколько (?:сейчас )?(?:времени|время)|время|час|текущее время|сколько на часах|время сейчас|сейчас время)$")
    private val R_DATE = Regex("^(?:какой (?:сегодня )?день(?: недели)?(?: сегодня)?|какое (?:сегодня )?число(?: сегодня)?|сегодня какое число|какая (?:сегодня )?дата|дата|дату|число|сегодня|день недели)$")
    private val R_HELP = Regex("^(?:что ты умеешь(?: делать)?|что умеешь|что ты можешь|что можешь|помощь|справка|помоги|хелп|help|команды|список команд|какие (?:есть |у тебя |у тебя есть )?команды|твои команды|мои команды|покажи команды)$")
    private val APP_BLOCK = Regex("секундомер|напомин|фонар|свет|звук|музык|не беспокоить|сайт|настройк|wifi|wi fi|вайфай|вай фай|блютуз|bluetooth|яркост|режим|таймер|будильник|песн|трек|вибрац|интернет|геолок|gps|громк|беззвуч|уведомлен")

    /** Volume or brightness to the edge: "максимальная громкость", "яркость на минимум", "сделай звук на полную". */
    private fun extreme(t: String, noun: String): String? {
        val m = Regex("^(?:сделай |поставь |включи |установи )?(?:(?:на )?(максимал\\p{L}*|минимал\\p{L}*|полн\\p{L}*) (?:$noun)|(?:$noun)(?: экрана)? (?:на )?(максимум|минимум|максимал\\p{L}*|минимал\\p{L}*|полн\\p{L}*|всю))$").find(t) ?: return null
        val w = m.groupValues[1].ifEmpty { m.groupValues[2] }
        return if (w.startsWith("мин")) "min" else "max"
    }

    /** "5 минут", "полчаса", "1 час 30 минут", "90 секунд", "минуту" -> minutes ("5") or seconds ("90s"). */
    fun timerArg(tn: String): String? {
        val m = Regex("^(?:поставь |заведи |запусти |включи |установи |сделай )?(?:таймер|засеки)(?: на)? (.+)$").find(tn) ?: return null
        val total = durSecs(m.groupValues[1]) ?: return null
        return if (total % 60 == 0L) (total / 60).coerceAtMost(1440).toString() else total.coerceAtMost(86400).toString() + "s"
    }

    /** "5 минут", "полчаса", "1 час 30 минут" -> seconds. */
    fun durSecs(r0: String): Long? {
        val r = r0.replace(Regex("полтор\\p{L}* час\\p{L}*"), "90 минут").replace(Regex("полтор\\p{L}* минут\\p{L}*"), "90 секунд")
            .replace(Regex("пол ?часа"), "30 минут").replace(Regex("пол ?минуты"), "30 секунд")
        var total = 0L; var num: Long? = null; var unitSeen = 0L
        for (w in r.split(' ')) {
            when {
                w.isEmpty() || w == "и" -> {}
                w.all { it.isDigit() } -> { if (num != null || w.length > 5) return null; num = w.toLong() }
                w.startsWith("час") || w == "ч" -> { total += (num ?: 1) * 3600; num = null; unitSeen = 3600 }
                w.startsWith("мин") || w == "м" -> { total += (num ?: 1) * 60; num = null; unitSeen = 60 }
                w.startsWith("сек") || w == "с" -> { total += num ?: 1; num = null; unitSeen = 1 }
                else -> return null
            }
        }
        // a bare number: minutes; "1 час 30" -> 30 minutes, "2 минуты 30" -> 30 seconds
        num?.let { total += it * when (unitSeen) { 0L -> 60L; 3600L -> 60L; else -> 1L } }
        return if (total <= 0) null else total
    }

    /** "будильник на 7 30", "разбуди меня в 7 утра", "будильник на 9 вечера", "будильник на 7 часов 15 минут". */
    fun alarmArg(tn: String): String? {
        val m = Regex("^(?:поставь |заведи |включи |установи )?(?:будильник|разбуди меня|разбуди)(?: завтра)?(?: на| в)? (\\d{1,2})(?: (\\d{2}))?(?: час\\p{L}*| ч)?(?: (\\d{1,2})(?: минут\\p{L}*| мин)?)?(?: (утра|дня|вечера|ночи))?(?: завтра)?$").find(tn) ?: return null
        var h = m.groupValues[1].toInt()
        val mi = (m.groupValues[2].ifEmpty { m.groupValues[3] }).ifEmpty { "0" }.toInt()
        when (m.groupValues[4]) {
            "вечера" -> if (h in 1..11) h += 12
            "дня" -> if (h in 1..6) h += 12
            "ночи" -> if (h == 12) h = 0
            "утра" -> if (h == 12) h = 0
        }
        if (h > 23 || mi > 59) return null
        return "%02d:%02d".format(h, mi)
    }

    // ---------- reminders ----------
    private val REMIND = Regex("^(?:напомни|напомните|(?:поставь |создай |сделай |добавь )напоминание)(?: мне| нам)?(?: (.*))?$")
    private val DUR_W = Regex("^(?:\\d{1,5}|и|пол|полчаса|полчас|полминуты|полтора|полторы|пару|час\\p{L}*|ч|мин\\p{L}*|сек\\p{L}*)$")
    private val CONNECT = setOf("чтобы", "что", "о", "об", "про", "том")

    /** A time spec starting at w[i0]: "через 10 минут", "в 18 30", "в 7 вечера", "завтра в 9", "завтра". -> (spec, index after it). */
    private fun remindSpec(w: List<String>, i0: Int): Pair<String, Int>? {
        var i = i0; var day = 0
        fun dayWord() { if (i < w.size) when (w[i]) { "сегодня" -> i++; "завтра" -> { day = 1; i++ }; "послезавтра" -> { day = 2; i++ } } }
        dayWord()
        if (i < w.size && w[i] == "через" && day == 0) {
            var j = i + 1; val d = ArrayList<String>()
            while (j < w.size && DUR_W.matches(w[j])) { d.add(if (w[j] == "пару") "2" else w[j]); j++ }
            while (d.isNotEmpty() && d.last() == "и") { d.removeAt(d.size - 1); j-- }
            val s = durSecs(d.joinToString(" ")) ?: return null
            return "in:" + s.coerceAtMost(30L * 86400) to j
        }
        if (i + 1 < w.size && (w[i] == "в" || w[i] == "на") && w[i + 1].length <= 2 && w[i + 1].all { it.isDigit() }) {
            var j = i + 2; var h = w[i + 1].toInt(); var mi = 0
            if (j < w.size && w[j].length == 2 && w[j].all { it.isDigit() }) { mi = w[j].toInt(); j++ }
            if (j < w.size && (w[j].startsWith("час") || w[j] == "ч")) j++
            if (mi == 0 && j + 1 < w.size && w[j].length <= 2 && w[j].all { it.isDigit() } && w[j + 1].startsWith("мин")) { mi = w[j].toInt(); j += 2 }
            if (j < w.size) when (w[j]) {
                "вечера" -> { if (h in 1..11) h += 12; j++ }
                "дня" -> { if (h in 1..6) h += 12; j++ }
                "утра", "ночи" -> { if (h == 12) h = 0; j++ }
            }
            if (h > 23 || mi > 59) return null
            i = j; dayWord()
            return (if (day > 0) "at+$day:" else "at:") + "%02d:%02d".format(h, mi) to i
        }
        if (day > 0) return "at+$day:09:00" to i
        return null
    }

    private val DAY_W = setOf("сегодня", "завтра", "послезавтра")
    private val AFTER_TIME = setOf("насчет", "по", "про", "о", "об", "чтобы", "что", "и", "а", "утром", "вечером", "днем")

    /** "в 9" inside the text is a time only when it is clearly one: at the end, with minutes or «утра/часов», or before «насчёт/чтобы…». ("купить в 2 магазинах" stays text.) */
    private fun timeOk(w: List<String>, k: Int, end: Int): Boolean = end >= w.size || end - k > 2 || w[end] in AFTER_TIME

    /** A time at w[i]: "в 9", "в 18 30", "в 7 вечера" (not "на": "на 5 минут" is a length). -> (HH:MM, index after it). */
    private fun clockAt(w: List<String>, i: Int): Pair<String, Int>? {
        if (i >= w.size || w[i] != "в") return null
        val sp = remindSpec(w, i) ?: return null
        return if (sp.first.startsWith("at:")) sp.first.removePrefix("at:") to sp.second else null
    }

    /** The time spec and the reminder text as one or two runs of words (the time may sit in the middle). */
    private fun remindCore(tn: String): Pair<String, List<List<String>>>? {
        val m = REMIND.find(tn) ?: return null
        val w = m.groupValues[1].split(' ').filter { it.isNotEmpty() }
        var sp: String? = null; var runs: List<List<String>> = emptyList()
        remindSpec(w, 0)?.let { (spec, end) ->
            sp = spec; runs = listOf(w.drop(end))
            // "напомни завтра купить хлеб в 9": a day first, the hour later in the text
            if (spec.startsWith("at+") && end < w.size && w.subList(0, end).all { it in DAY_W }) {
                for (k in end until w.size) {
                    val c = clockAt(w, k) ?: continue
                    if (!timeOk(w, k, c.second)) continue
                    sp = spec.substringBefore(':') + ":" + c.first
                    runs = listOf(w.subList(end, k), w.subList(c.second, w.size)); break
                }
            }
        }
        if (sp == null) {
            // "напомни выключить плиту через 10 минут", "напомни купить хлеб завтра в 9 утром"
            for (k in 1 until w.size) {
                val r = remindSpec(w, k) ?: continue
                if (r.second == w.size) { sp = r.first; runs = listOf(w.take(k)); break }
            }
        }
        if (sp == null) {
            // the time in the middle: "напомни позвонить маме в 9 насчёт ужина", "напомни купить хлеб завтра в 9 по дороге"
            for (k in 1 until w.size - 1) {
                if (w[k] !in setOf("через", "в", "завтра", "послезавтра")) continue
                val r = remindSpec(w, k) ?: continue
                if (w[k] in DAY_W && r.second == k + 1) continue   // a bare "завтра" mid-text is too loose
                if (w[k] == "в" && !timeOk(w, k, r.second)) continue
                sp = r.first; runs = listOf(w.take(k), w.drop(r.second)); break
            }
        }
        val s = sp ?: return Pair("", emptyList())
        val cleaned = runs.mapIndexed { i, run -> if (i == 0) run.dropWhile { it in CONNECT || it == "сегодня" } else run }.filter { it.isNotEmpty() }
        return s to cleaned
    }

    /** "напомни через 10 минут выключить плиту" -> "in:600|выключить плиту"; "" = a reminder without a time. Input is numify(norm()). */
    fun remindArg(tn: String): String? {
        val (s, runs) = remindCore(tn) ?: return null
        if (s.isEmpty()) return ""
        return s + "|" + runs.flatten().joinToString(" ").ifBlank { "напоминание" }
    }

    /** The same, but the text keeps the user's own words: case, «name@mail.ru», «Маше». Falls back to the plain form. */
    fun remindArgCased(clause: String): String? {
        val (s, runs) = remindCore(numify(norm(clause))) ?: return null
        if (s.isEmpty()) return ""
        val orig = clause.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val keys = ArrayList<Pair<String, Int>>()
        for ((i, o) in orig.withIndex()) for (k in numify(norm(o)).split(' ')) if (k.isNotEmpty()) keys.add(k to i)
        var from = 0
        val parts = runs.map { run ->
            var hit = -1
            for (p in from..keys.size - run.size) if ((run.indices).all { keys[p + it].first == run[it] }) { hit = p; break }
            if (hit < 0) return s + "|" + runs.flatten().joinToString(" ").ifBlank { "напоминание" }
            from = hit + run.size
            orig.subList(keys[hit].second, keys[hit + run.size - 1].second + 1).joinToString(" ")
        }
        val text = parts.joinToString(" ").trim(' ', ',', '.', '!', '?', ':', ';', '—', '-')
        return s + "|" + text.ifBlank { "напоминание" }
    }

    // ---------- unit conversion ----------
    private class U(val id: String, val dim: Int, val k: Double, val forms: Array<String>, val pre: List<String>, val exact: List<String> = emptyList())
    private val UNITS_C = listOf(
        // 5.3: compound units come first; convert() turns their spoken forms into these one-word tokens
        U("kmh", 5, 1000.0 / 3600, arrayOf("километр в час", "километра в час", "километров в час"), emptyList(), listOf("kmh")),
        U("mps", 5, 1.0, arrayOf("метр в секунду", "метра в секунду", "метров в секунду"), emptyList(), listOf("mps")),
        U("mph", 5, 0.44704, arrayOf("миля в час", "мили в час", "миль в час"), emptyList(), listOf("mph")),
        U("knot", 5, 1852.0 / 3600, arrayOf("узел", "узла", "узлов"), emptyList(), listOf("knot")),
        U("sqkm", 6, 1e6, arrayOf("квадратный километр", "квадратных километра", "квадратных километров"), emptyList(), listOf("sqkm")),
        U("sqm", 6, 1.0, arrayOf("квадратный метр", "квадратных метра", "квадратных метров"), emptyList(), listOf("sqm")),
        U("sqcm", 6, 1e-4, arrayOf("квадратный сантиметр", "квадратных сантиметра", "квадратных сантиметров"), emptyList(), listOf("sqcm")),
        U("sqft", 6, 0.09290304, arrayOf("квадратный фут", "квадратных фута", "квадратных футов"), emptyList(), listOf("sqft")),
        U("ha", 6, 1e4, arrayOf("гектар", "гектара", "гектаров"), emptyList(), listOf("ha")),
        U("sotka", 6, 100.0, arrayOf("сотка", "сотки", "соток"), emptyList(), listOf("sotka")),
        U("acre", 6, 4046.8564224, arrayOf("акр", "акра", "акров"), emptyList(), listOf("acre")),
        U("tb", 7, 1099511627776.0, arrayOf("терабайт", "терабайта", "терабайт"), emptyList(), listOf("tb")),
        U("gb", 7, 1073741824.0, arrayOf("гигабайт", "гигабайта", "гигабайт"), emptyList(), listOf("gb")),
        U("mb", 7, 1048576.0, arrayOf("мегабайт", "мегабайта", "мегабайт"), emptyList(), listOf("mb")),
        U("kb", 7, 1024.0, arrayOf("килобайт", "килобайта", "килобайт"), emptyList(), listOf("kb")),
        U("byte", 7, 1.0, arrayOf("байт", "байта", "байт"), emptyList(), listOf("byte")),
        U("bit", 7, 0.125, arrayOf("бит", "бита", "бит"), emptyList(), listOf("bit")),
        U("km", 0, 1000.0, arrayOf("километр", "километра", "километров"), listOf("километр"), listOf("км")),
        U("cm", 0, 0.01, arrayOf("сантиметр", "сантиметра", "сантиметров"), listOf("сантиметр"), listOf("см")),
        U("mm", 0, 0.001, arrayOf("миллиметр", "миллиметра", "миллиметров"), listOf("миллиметр"), listOf("мм")),
        U("ml", 3, 0.001, arrayOf("миллилитр", "миллилитра", "миллилитров"), listOf("миллилитр"), listOf("мл")),
        U("mi", 0, 1609.344, arrayOf("миля", "мили", "миль"), listOf("мил")),
        U("m", 0, 1.0, arrayOf("метр", "метра", "метров"), listOf("метр"), listOf("м")),
        U("ft", 0, 0.3048, arrayOf("фут", "фута", "футов"), listOf("фут"), listOf("фт")),
        U("in", 0, 0.0254, arrayOf("дюйм", "дюйма", "дюймов"), listOf("дюйм")),
        U("kg", 1, 1.0, arrayOf("килограмм", "килограмма", "килограммов"), listOf("килограм"), listOf("кг", "кило")),
        U("g", 1, 0.001, arrayOf("грамм", "грамма", "граммов"), listOf("грам"), listOf("г", "гр")),
        U("lb", 1, 0.45359237, arrayOf("фунт", "фунта", "фунтов"), listOf("фунт")),
        U("oz", 1, 0.028349523125, arrayOf("унция", "унции", "унций"), listOf("унц")),
        U("C", 2, 0.0, arrayOf("градус Цельсия", "градуса Цельсия", "градусов Цельсия"), listOf("цельси")),
        U("F", 2, 0.0, arrayOf("градус Фаренгейта", "градуса Фаренгейта", "градусов Фаренгейта"), listOf("фаренгейт")),
        U("l", 3, 1.0, arrayOf("литр", "литра", "литров"), listOf("литр"), listOf("л")),
        U("gal", 3, 3.785411784, arrayOf("галлон", "галлона", "галлонов"), listOf("галлон")),
        U("s", 4, 1.0, arrayOf("секунда", "секунды", "секунд"), listOf("секунд"), listOf("сек")),
        U("min", 4, 60.0, arrayOf("минута", "минуты", "минут"), listOf("минут"), listOf("мин")),
        U("h", 4, 3600.0, arrayOf("час", "часа", "часов"), listOf("час"), listOf("ч")),
        U("d", 4, 86400.0, arrayOf("день", "дня", "дней"), listOf("дн", "сут"), listOf("день")),
    )
    private fun bw(x: String) = Regex("(?<![\\p{L}\\d])(?:$x)(?![\\p{L}\\d])")
    private val COMPOUND = listOf(
        bw("(?:километр\\p{L}*|км) в час|км ч|кмч") to "kmh", bw("(?:метр\\p{L}*|м) в секунду|м с") to "mps",
        bw("мил\\p{L}* в час") to "mph", bw("узл\\p{L}*|узел") to "knot",
        bw("квадратн\\p{L}* километр\\p{L}*|кв км|км2|км²") to "sqkm", bw("квадратн\\p{L}* сантиметр\\p{L}*|кв см|см2|см²") to "sqcm",
        bw("квадратн\\p{L}* фут\\p{L}*|кв фут\\p{L}*") to "sqft", bw("квадратн\\p{L}* метр\\p{L}*|кв м|м2|м²|квадрат(?:а|ов)?") to "sqm",
        bw("гектар\\p{L}*|га") to "ha", bw("сот(?:ка|ки|ок|ку|ках|кам|ке)") to "sotka", bw("акр\\p{L}*") to "acre",
        bw("терабайт\\p{L}*|тб") to "tb", bw("гигабайт\\p{L}*|гб|гиг(?:а|ов|ы|ах)?") to "gb", bw("мегабайт\\p{L}*|мб|мег(?:а|ов|и)?") to "mb",
        bw("килобайт\\p{L}*|кб") to "kb", bw("байт\\p{L}*") to "byte", bw("бит(?:а|ов|ы)?") to "bit")

    private val FILL = setOf("переведи", "перевести", "переведите", "конвертируй", "сконвертируй", "преобразуй", "посчитай", "сколько", "будет",
        "это", "в", "во", "из", "по", "а", "мне", "примерно", "получится", "то", "есть", "равно", "шкале")
    private val LINK = setOf("в", "во", "это", "из", "переведи", "перевести", "переведите", "конвертируй", "сконвертируй", "преобразуй")
    private val NUMR = Regex("^-?\\d+(?:\\.\\d+)?$")

    private fun unitOf(x: String): U? = UNITS_C.firstOrNull { u -> x in u.exact || u.pre.any { x.startsWith(it) } }

    private fun num2(x: Double): String {
        val s = if (x != 0.0 && Math.abs(x) < 0.01) String.format(java.util.Locale.US, "%.6f", x) else String.format(java.util.Locale.US, "%.2f", x)
        val t = (if ('.' in s) s.trimEnd('0').trimEnd('.') else s).replace('.', ',')
        return if (t == "-0") "0" else t
    }

    private fun form(u: U, x: Double): String {
        val s = num2(x)
        return if (',' in s) u.forms[1] else plural(s.toLong(), u.forms[0], u.forms[1], u.forms[2])
    }

    /** "переведи 10 км в мили", "сколько фунтов в 5 кг", "30 градусов цельсия в фаренгейты" -> the answer. No model. */
    fun convert(raw: String): String? {
        val c = raw.lowercase().replace('ё', 'е').replace(Regex("(?<=\\d),(?=\\d)"), ".")
            .replace(Regex("[^\\p{L}\\p{N}.\\- ]"), " ").replace(Regex("(?<!\\d)\\.|\\.(?!\\d)"), " ").replace(Regex("-(?!\\d)"), " ")
            .replace(Regex("\\s+"), " ").trim()
        var cc = c
        for ((re, tok) in COMPOUND) cc = re.replace(cc, tok)
        val w = numify(cc).split(' ').filter { it.isNotEmpty() }
        if (w.size < 3 || w.size > 12) return null
        var num: Double? = null; var numAt = -1; var neg = false; var deg = false; var link = false; var po = false
        val us = ArrayList<Pair<Int, U>>()
        for ((i, x) in w.withIndex()) {
            when {
                x == "минус" -> neg = true
                NUMR.matches(x) -> { if (num != null) return null; num = x.toDoubleOrNull() ?: return null; numAt = i }
                x.startsWith("градус") -> deg = true
                x in FILL -> { if (x in LINK) link = true; if (x == "по") po = true }
                else -> us.add(i to (unitOf(x) ?: return null))
            }
        }
        val poOnly = po && !link          // «20 градусов по Фаренгейту»: the said scale is the source
        if (num == null && link && w.first() == "сколько" && us.size == 2 && us[0].second.id != us[1].second.id) {
            // «сколько метров в километре»: one of the second unit
            num = 1.0; numAt = us[1].first - 1
            val a = us[1].second; val b = us[0].second
            if (a.dim != b.dim || a.dim == 2) return null
            return "1 ${a.forms[0]} — это ${num2(a.k / b.k)} ${form(b, a.k / b.k)}."
        }
        val n0 = num ?: return null
        if (!(link || poOnly) || us.isEmpty()) return null
        val n = if (neg) -Math.abs(n0) else n0
        var src = us.firstOrNull { it.first > numAt }?.second
        var dst = us.firstOrNull { it.second.id != src?.id }?.second
        if (src == null || dst == null) {
            // "30 градусов в фаренгейты": only the target scale is said; «по фаренгейту»: only the source
            val only = us.map { it.second }.distinctBy { it.id }.singleOrNull()
            if (!deg || only == null || only.dim != 2) return null
            val other = UNITS_C.first { it.dim == 2 && it.id != only.id }
            if (poOnly) { src = only; dst = other } else { dst = only; src = other }
        }
        val a = src ?: return null; val b = dst ?: return null
        if (a.dim != b.dim || a.id == b.id) return null
        val r = if (a.dim == 2) (if (a.id == "C") n * 9 / 5 + 32 else (n - 32) * 5 / 9) else n * a.k / b.k
        if (r.isNaN() || r.isInfinite() || Math.abs(n) > 1e12) return null
        return "${num2(n)} ${form(a, n)} — это ${num2(r)} ${form(b, r)}."
    }

    private val R_DAYS = Regex("^(?:а )?(?:сколько )?(?:еще )?(?:дней |дня )?(?:осталось |остается )?(?:еще )?(?:дней )?до (нового года|нг|(\\d{1,2}) (" +
        "января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря))$")

    private val CITIES = listOf(
        "москв" to ("Europe/Moscow" to "в Москве"), "лондон" to ("Europe/London" to "в Лондоне"), "париж" to ("Europe/Paris" to "в Париже"),
        "берлин" to ("Europe/Berlin" to "в Берлине"), "мадрид" to ("Europe/Madrid" to "в Мадриде"), "рим" to ("Europe/Rome" to "в Риме"),
        "варшав" to ("Europe/Warsaw" to "в Варшаве"), "праг" to ("Europe/Prague" to "в Праге"), "лиссабон" to ("Europe/Lisbon" to "в Лиссабоне"),
        "стамбул" to ("Europe/Istanbul" to "в Стамбуле"), "киев" to ("Europe/Kyiv" to "в Киеве"), "минск" to ("Europe/Minsk" to "в Минске"),
        "калининград" to ("Europe/Kaliningrad" to "в Калининграде"), "самар" to ("Europe/Samara" to "в Самаре"),
        "екатеринбург" to ("Asia/Yekaterinburg" to "в Екатеринбурге"), "новосибирск" to ("Asia/Novosibirsk" to "в Новосибирске"),
        "владивосток" to ("Asia/Vladivostok" to "во Владивостоке"), "хабаровск" to ("Asia/Vladivostok" to "в Хабаровске"),
        "камчатк" to ("Asia/Kamchatka" to "на Камчатке"), "тбилиси" to ("Asia/Tbilisi" to "в Тбилиси"), "ереван" to ("Asia/Yerevan" to "в Ереване"),
        "баку" to ("Asia/Baku" to "в Баку"), "алмат" to ("Asia/Almaty" to "в Алматы"), "ташкент" to ("Asia/Tashkent" to "в Ташкенте"),
        "дубай" to ("Asia/Dubai" to "в Дубае"), "дели" to ("Asia/Kolkata" to "в Дели"), "бангкок" to ("Asia/Bangkok" to "в Бангкоке"),
        "сингапур" to ("Asia/Singapore" to "в Сингапуре"), "гонконг" to ("Asia/Hong_Kong" to "в Гонконге"), "пекин" to ("Asia/Shanghai" to "в Пекине"),
        "шанхай" to ("Asia/Shanghai" to "в Шанхае"), "сеул" to ("Asia/Seoul" to "в Сеуле"), "токио" to ("Asia/Tokyo" to "в Токио"),
        "сидне" to ("Australia/Sydney" to "в Сиднее"), "каир" to ("Africa/Cairo" to "в Каире"),
        "нью йорк" to ("America/New_York" to "в Нью-Йорке"), "вашингтон" to ("America/New_York" to "в Вашингтоне"), "майами" to ("America/New_York" to "в Майами"),
        "торонто" to ("America/Toronto" to "в Торонто"), "чикаго" to ("America/Chicago" to "в Чикаго"),
        "лос анджелес" to ("America/Los_Angeles" to "в Лос-Анджелесе"), "сан франциско" to ("America/Los_Angeles" to "в Сан-Франциско"))
    private val R_WORLD = Regex("^(?:сколько (?:сейчас )?(?:времени|время)|который (?:сейчас )?час|какое (?:сейчас )?время|время|час) (?:сейчас )?(в|во|на) (.+)$")

    /** "который час в Токио" without the model and without internet: java.time knows the zones. */
    fun worldTime(raw: String, now: java.time.Instant = java.time.Instant.now()): String? {
        val m = R_WORLD.find(norm(tidy(raw))) ?: return null
        val place = m.groupValues[2].trim()
        val c = CITIES.firstOrNull { place == it.first || (place.startsWith(it.first) && place.length <= it.first.length + 3) } ?: return null
        val z = runCatching { java.time.ZoneId.of(c.second.first) }.getOrNull() ?: return null
        val t = java.time.ZonedDateTime.ofInstant(now, z)
        val here = java.time.ZonedDateTime.ofInstant(now, java.time.ZoneId.systemDefault())
        val day = when ((t.toLocalDate().toEpochDay() - here.toLocalDate().toEpochDay()).toInt()) { 1 -> ", уже завтра"; -1 -> ", ещё вчера"; else -> "" }
        val label = c.second.second.replaceFirstChar { it.uppercase() }
        return "%s сейчас %02d:%02d%s.".format(label, t.hour, t.minute, day)
    }

    private val R_REL = Regex("^(?:а )?(?:какой|какое|какая) (?:сегодня |завтра |послезавтра |вчера )?(?:день недели|день|число|дата)(?: будет| был| буде)?(?: (завтра|послезавтра|вчера|позавчера|через (\\d{1,3}) (?:дня|дней|день|недели|недель|неделю)|через неделю))?(?: (?:будет|был))?$|^(?:какой|какое) (завтра|послезавтра|вчера|позавчера) (?:день недели|день|число)$")
    private val WD = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")

    /** "какой день недели завтра", "какое число через 10 дней" — pure calendar arithmetic, no model. */
    fun relDate(raw: String, today: java.time.LocalDate = java.time.LocalDate.now()): String? {
        val t = numify(norm(tidy(raw)).trim())
        val m = R_REL.find(t) ?: return null
        val w = m.groupValues[1].ifEmpty { m.groupValues[3] }
        if (w.isEmpty()) return null
        val (shift, label) = when {
            w == "завтра" -> 1L to "Завтра"; w == "послезавтра" -> 2L to "Послезавтра"
            w == "вчера" -> -1L to "Вчера"; w == "позавчера" -> -2L to "Позавчера"
            w == "через неделю" -> 7L to "Через неделю"
            else -> {
                val n = m.groupValues[2].toLongOrNull() ?: return null
                val weeks = w.contains("недел")
                val d = if (weeks) n * 7 else n
                if (d > 3650) return null
                d to "Через " + n + (if (weeks) " нед." else " дн.")
            }
        }
        val d = today.plusDays(shift)
        return "$label — ${WD[d.dayOfWeek.value - 1]}, ${d.dayOfMonth} ${MONTHS_G[d.monthValue - 1]}."
    }

    private val MONTHS_N = listOf("январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь")

    /** "какой сейчас год/месяц", "какая неделя", "високосный ли год", "сколько дней до выходных / конца месяца / года". No model. */
    fun calInfo(raw: String, today: java.time.LocalDate = java.time.LocalDate.now()): String? {
        val t = numify(norm(tidy(raw)).trim()).replace(Regex("^а "), "")
        fun days(n: Long, what: String): String {
            if (n <= 0L) return "$what — уже сегодня."
            val left = if (plural(n, "1", "2", "5") == "1") "остался" else "осталось"
            return "До $what $left $n " + plural(n, "день", "дня", "дней") + "."
        }
        val cd = java.time.temporal.ChronoUnit.DAYS
        return when {
            Regex("^(?:какой|который) (?:сейчас |сегодня )?год(?: сейчас)?$|^какой год на дворе$").matches(t) -> "Сейчас ${today.year} год."
            Regex("^какой (?:сейчас |сегодня )?месяц(?: сейчас)?$").matches(t) -> "Сейчас ${MONTHS_N[today.monthValue - 1]}."
            Regex("^какая (?:сейчас |сегодня )?неделя(?: года)?(?: сейчас)?$").matches(t) ->
                "Идёт ${today.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)}-я неделя года."
            Regex("^(?:этот |текущий )?год високосный(?: или нет)?$|^високосный ли (?:этот |текущий )?год$|^сейчас високосный год$").matches(t) ->
                if (today.isLeapYear) "Да, ${today.year} год високосный." else "Нет, ${today.year} год не високосный."
            Regex("^сколько дней в (?:этом |текущем )?месяце$").matches(t) -> {
                val n = today.lengthOfMonth(); "В этом месяце $n " + plural(n.toLong(), "день", "дня", "дней") + "."
            }
            Regex("^(?:сколько )?(?:еще )?(?:дней )?(?:осталось |остается )?до выходных$|^когда выходные$|^скоро выходные$").matches(t) -> {
                val dow = today.dayOfWeek.value
                if (dow >= 6) "Выходные уже идут." else days((6 - dow).toLong(), "выходных")
            }
            Regex("^(?:сколько )?(?:еще )?(?:дней )?(?:осталось |остается )?до конца месяца$").matches(t) ->
                days(cd.between(today, today.withDayOfMonth(today.lengthOfMonth())), "конца месяца")
            Regex("^(?:сколько )?(?:еще )?(?:дней )?(?:осталось |остается )?до конца года$").matches(t) ->
                days(cd.between(today, java.time.LocalDate.of(today.year, 12, 31)), "конца года")
            else -> null
        }
    }

    private val WD_GEN = listOf("понедельника", "вторника", "среды", "четверга", "пятницы", "субботы", "воскресенья")

    /** "выбери между чаем и кофе", "что выбрать: пиццу или суши". Random pick, no model. */
    fun choose(raw: String): String? {
        val s = tidy(raw).trim().trimEnd('?', '.', '!')
        val m = Regex("^(?:джарвис,? )?(?:выбери|выбирай|реши|что выбрать|что лучше|выбрать)(?: мне)?[:,]? ?(?:между )?(.+)$", RegexOption.IGNORE_CASE).find(s) ?: return null
        val opts = m.groupValues[1].split(Regex("\\s+(?:или|либо)\\s+|\\s+и\\s+|,\\s*")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (opts.size < 2 || opts.size > 8 || opts.any { it.length > 40 }) return null
        return "Выбираю: " + opts.random() + "."
    }

    /** "ндс с 1200", "добавь ндс к 1000", "чаевые 10 процентов с 2500", "раздели счёт 3000 на 4". Whole numbers, no model. */
    /** Offline roots and powers: "корень из 144", "12 в квадрате", "2 в степени 10", "квадрат 7". */
    fun mathFn(raw: String): String? {
        val low = raw.lowercase().replace('ё', 'е').trim().trimEnd('?', '!', '.', ' ')
        val t = numify(Regex("^(?:скажи |подскажи )?(?:сколько будет |посчитай |вычисли )?").replace(low, "").replace(Regex("(?<=\\d),(?=\\d)"), ".")).trim()
        val n = "(-?\\d+(?:\\.\\d+)?)"
        Regex("^(?:квадратный )?корень (?:квадратный )?из $n$").find(t)?.let { m ->
            val x = m.groupValues[1].toDouble(); if (x < 0) return "Из отрицательного числа корня нет."; return fmt(Math.sqrt(x))
        }
        Regex("^корень кубический из $n$").find(t)?.let { return fmt(Math.cbrt(it.groupValues[1].toDouble())) }
        Regex("^$n в квадрате$").find(t)?.let { val x = it.groupValues[1].toDouble(); return fmt(x * x) }
        Regex("^$n в кубе$").find(t)?.let { val x = it.groupValues[1].toDouble(); return fmt(x * x * x) }
        Regex("^квадрат (?:числа )?$n$").find(t)?.let { val x = it.groupValues[1].toDouble(); return fmt(x * x) }
        Regex("^(?:факториал|факториал числа) (\\d{1,3})$").find(t)?.let {
            val k = it.groupValues[1].toInt(); if (k > 20) return "Слишком большое число, сэр."
            var r = 1L; for (i in 2..k) r *= i; return r.toString()
        }
        Regex("^сколько процент\\p{L}* $n от $n$").find(t)?.let { m ->
            val b = m.groupValues[2].toDouble(); if (b == 0.0) return "Делить на ноль нельзя."
            return fmt(Math.round(m.groupValues[1].toDouble() / b * 10000) / 100.0) + " процентов"
        }
        Regex("^округли $n(?: до (\\d) знак\\p{L}*)?(?: после запятой)?$").find(t)?.let { m ->
            val d = m.groupValues[2].toIntOrNull() ?: 0; val k = Math.pow(10.0, d.toDouble())
            return fmt(Math.round(m.groupValues[1].toDouble() * k) / k)
        }
        Regex("^(?:нод|наибольший общий делитель) (?:чисел )?(\\d{1,9}) и (\\d{1,9})$").find(t)?.let { m ->
            var x = m.groupValues[1].toLong(); var y = m.groupValues[2].toLong(); while (y != 0L) { val r = x % y; x = y; y = r }; return x.toString()
        }
        Regex("^(?:(?:скажи )?(?:число )?(\\d{1,12}) (?:простое|простое число)|(?:простое ли|является ли простым) (?:число )?(\\d{1,12}))$").find(t)?.let { m ->
            val k = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toLong()
            var pr = k >= 2; var i = 2L; while (pr && i * i <= k) { if (k % i == 0L) pr = false; i++ }
            return if (pr) "Да, $k простое." else "Нет, $k не простое."
        }
        Regex("^(?:нок|наименьшее общее кратное) (?:чисел )?(\\d{1,9}) и (\\d{1,9})$").find(t)?.let { m ->
            val p = m.groupValues[1].toLong(); val q = m.groupValues[2].toLong()
            if (p == 0L || q == 0L) return "Для нуля кратного нет."
            var x = p; var y = q; while (y != 0L) { val r = x % y; x = y; y = r }
            return (p / x * q).toString()
        }
        Regex("^(?:остаток от деления|остаток) (\\d{1,12}) на (\\d{1,12})$").find(t)?.let { m ->
            val b = m.groupValues[2].toLong(); if (b == 0L) return "Делить на ноль нельзя."
            return (m.groupValues[1].toLong() % b).toString()
        }
        Regex("^(?:переведи |перевод )?(\\d{1,12}) в (двоичн\\p{L}*|шестнадцатеричн\\p{L}*|восьмеричн\\p{L}*)(?: систему| код| вид)?$").find(t)?.let { m ->
            val k = m.groupValues[1].toLong(); val w = m.groupValues[2]
            val base = if (w.startsWith("дво")) 2 else if (w.startsWith("шест")) 16 else 8
            return java.lang.Long.toString(k, base).uppercase()
        }
        Regex("^сколько (секунд|минут|часов) в (минуте|часе|сутках|неделе|году|дне)$").find(t)?.let { m ->
            val unit = mapOf("секунд" to 1L, "минут" to 60L, "часов" to 3600L)[m.groupValues[1]]!!
            val whole = mapOf("минуте" to 60L, "часе" to 3600L, "сутках" to 86400L, "дне" to 86400L, "неделе" to 604800L, "году" to 31536000L)[m.groupValues[2]]!!
            if (whole <= unit) return null
            return (whole / unit).toString()
        }
        Regex("^скидка $n ?(?:процент\\p{L}*|%) (?:на|от) $n$").find(t)?.let { m ->
            val pr = m.groupValues[1].toDouble(); val b = m.groupValues[2].toDouble()
            if (pr > 100) return "Скидка больше ста процентов, сэр."
            val r = Math.round(b * (100 - pr)) / 100.0
            return fmt(r) + ", экономия " + fmt(Math.round(b * pr) / 100.0)
        }
        Regex("^(?:увеличь|прибавь к) $n (?:на )?$n ?(?:процент\\p{L}*|%)$").find(t)?.let { m ->
            return fmt(Math.round(m.groupValues[1].toDouble() * (100 + m.groupValues[2].toDouble())) / 100.0)
        }
        Regex("^(?:уменьши|убавь) $n на $n ?(?:процент\\p{L}*|%)$").find(t)?.let { m ->
            return fmt(Math.round(m.groupValues[1].toDouble() * (100 - m.groupValues[2].toDouble())) / 100.0)
        }
        Regex("^(?:разложи|разложение) (?:число )?(\\d{1,12})(?: на (?:простые )?множители)?$").find(t)?.let { m ->
            var k = m.groupValues[1].toLong(); if (k < 2) return null
            val f = ArrayList<Long>(); var d = 2L
            while (d * d <= k) { while (k % d == 0L) { f.add(d); k /= d }; d++ }
            if (k > 1) f.add(k)
            return if (f.size == 1) "${f[0]} простое." else f.joinToString(" на ")
        }
        Regex("^(?:посчитай |найди )?(среднее|сумма|сумму|максимум|минимум|наибольшее|наименьшее|медиана)(?: арифметическое)?(?: из| чисел| от)? ((?:-?\\d+(?:\\.\\d+)?(?:,? и | |, ?)?){2,20})$").find(t)?.let { m ->
            val xs = Regex("-?\\d+(?:\\.\\d+)?").findAll(m.groupValues[2]).map { it.value.toDouble() }.toList()
            if (xs.size < 2) return null
            val r = when (m.groupValues[1]) {
                "среднее" -> xs.sum() / xs.size
                "сумма", "сумму" -> xs.sum()
                "медиана" -> xs.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
                "максимум", "наибольшее" -> xs.max()
                else -> xs.min()
            }
            return fmt(Math.round(r * 100) / 100.0)
        }
        Regex("^(синус|косинус|тангенс|модуль|логарифм|натуральный логарифм|десятичный логарифм) (?:числа |от )?$n(?: градус\\p{L}*)?$").find(t)?.let { m ->
            val x = m.groupValues[2].toDouble()
            val r = when (m.groupValues[1]) {
                "синус" -> Math.sin(Math.toRadians(x))
                "косинус" -> Math.cos(Math.toRadians(x))
                "тангенс" -> { if (Math.abs(Math.cos(Math.toRadians(x))) < 1e-9) return "Не определён."; Math.tan(Math.toRadians(x)) }
                "модуль" -> Math.abs(x)
                "натуральный логарифм" -> { if (x <= 0) return "Логарифм определён только для положительных."; Math.log(x) }
                else -> { if (x <= 0) return "Логарифм определён только для положительных."; Math.log10(x) }
            }
            return fmt(Math.round(r * 10000) / 10000.0 + 0.0)
        }
        Regex("^(?:число )?пи$").find(t)?.let { return "3,1416" }
        Regex("^$n в степени $n$").find(t)?.let { m ->
            val r = Math.pow(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()); return fmt(r)
        }
        return null
    }

    fun bill(raw: String): String? {
        val t = numify(norm(tidy(raw)).trim())
        fun r(x: Double) = fmt(Math.round(x * 100) / 100.0)
        Regex("^(?:сколько )?(?:ндс|налог) (?:с|в|от|из) (\\d{1,9})(?: рублей| руб)?$").find(t)?.let {
            val n = it.groupValues[1].toDouble(); return "НДС 20 процентов: " + r(n * 20 / 120) + ", без налога " + r(n * 100 / 120) + "." }
        Regex("^(?:добавь|прибавь|накинь|начисли) ндс (?:к|на) (\\d{1,9})(?: рублей| руб)?$").find(t)?.let {
            val n = it.groupValues[1].toDouble(); return "НДС " + r(n * 0.2) + ", итого " + r(n * 1.2) + "." }
        Regex("^(?:сколько )?(?:оставить |дать |посчитай )?чаевы\\p{L}*(?: (\\d{1,3}) процент\\p{L}*)? (?:с|от|на|для) (\\d{1,9})(?: рублей| руб)?$").find(t)?.let {
            val p = it.groupValues[1].toIntOrNull() ?: 10; val n = it.groupValues[2].toDouble()
            return "Чаевые $p процентов: " + r(n * p / 100) + ", итого " + r(n * (100 + p) / 100) + "." }
        Regex("^(?:раздели|разделить|поделить|подели) (?:счет |чек )?(\\d{1,9})(?: рублей| руб)? (?:на|между) (\\d{1,3})(?: человек\\p{L}*| друзей)?$").find(t)?.let {
            val n = it.groupValues[1].toDouble(); val k = it.groupValues[2].toInt()
            if (k < 1) return "Делить не на кого."
            return "По " + r(n / k) + " с человека." }
        return null
    }

    /** "сколько мне лет, если я родился 5 мая 1990", "сколько дней прошло с 1 января 2020". Calendar arithmetic, no model. */
    fun untilClock(raw: String, now: java.time.LocalTime = java.time.LocalTime.now()): String? {
        val t = numify(norm(tidy(raw)).trim())
        val m = Regex("^сколько (?:осталось |времени осталось |еще )?до (\\d{1,2})[: .](\\d{2})$").find(t) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        if (h > 23 || mi > 59) return null
        var d = (h * 60 + mi) - (now.hour * 60 + now.minute); if (d <= 0) d += 1440
        val hh = d / 60; val mm = d % 60
        return "Осталось " + (if (hh > 0) "$hh ч " else "") + "$mm мин."
    }

    fun since(raw: String, today: java.time.LocalDate = java.time.LocalDate.now()): String? {
        val t = numify(norm(tidy(raw)).trim()).replace(Regex("^а "), "")
        val mo = MONTHS_G.joinToString("|")
        Regex("^сколько (?:мне )?лет,? (?:если )?(?:я )?(?:родил(?:ся|ась) )?(?:в )?(\\d{1,2}) (" + mo + ") (\\d{4})(?: года)?$").find(t)?.let { m ->
            val d = runCatching { java.time.LocalDate.of(m.groupValues[3].toInt(), MONTHS_G.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt()) }.getOrNull() ?: return "Такой даты нет."
            if (d.isAfter(today)) return "Эта дата ещё не наступила."
            val y = java.time.Period.between(d, today).years
            return "Вам $y " + plural(y.toLong(), "год", "года", "лет") + "."
        }
        Regex("^сколько (?:дней )?(?:прошло )?(?:дней )?(?:уже )?с (\\d{1,2}) (" + mo + ")(?: (\\d{4})(?: года)?)?$").find(t)?.let { m ->
            val y = m.groupValues[3].toIntOrNull() ?: today.year
            val d = runCatching { java.time.LocalDate.of(y, MONTHS_G.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt()) }.getOrNull() ?: return "Такой даты нет."
            if (d.isAfter(today)) return "Эта дата ещё не наступила."
            val n = java.time.temporal.ChronoUnit.DAYS.between(d, today)
            return "Прошло $n " + plural(n, "день", "дня", "дней") + "."
        }
        return null
    }

    /** "какой день недели 31 декабря 2027", "сколько дней до пятницы". Pure calendar arithmetic, no model. */
    fun dateQ(raw: String, today: java.time.LocalDate = java.time.LocalDate.now()): String? {
        val t = numify(norm(tidy(raw)).trim()).replace(Regex("^а "), "")
        Regex("^(?:в )?(?:какой|какое) (?:это )?(?:будет |был )?(?:день недели|день)(?: будет| был)? (\\d{1,2}) (" + MONTHS_G.joinToString("|") + ")(?: (\\d{4})(?: года)?)?$").find(t)?.let { m ->
            val dd = m.groupValues[1].toInt(); val mo = MONTHS_G.indexOf(m.groupValues[2]) + 1
            val y = m.groupValues[3].toIntOrNull() ?: today.year
            if (y !in 1583..9999) return null
            val d = runCatching { java.time.LocalDate.of(y, mo, dd) }.getOrNull() ?: return "Такой даты нет."
            return "$dd ${MONTHS_G[mo - 1]} $y — ${WD[d.dayOfWeek.value - 1]}."
        }
        Regex("^(?:сколько )?(?:еще )?(?:дней )?(?:осталось |остается )?до (" + WD_GEN.joinToString("|") + ")$").find(t)?.let { m ->
            val target = WD_GEN.indexOf(m.groupValues[1]) + 1
            var n = ((target - today.dayOfWeek.value) + 7) % 7
            if (n == 0) n = 7
            val left = if (plural(n.toLong(), "1", "2", "5") == "1") "остался" else "осталось"
            return "До ${m.groupValues[1]} $left $n " + plural(n.toLong(), "день", "дня", "дней") + "."
        }
        return null
    }

    // ---------- 4.9: smart routing ----------

    /** A command that names the action but not its value: ask one short question, the answer completes the phrase. (regex, prefix, question) */
    private val ASKS = listOf(
        Triple(Regex("^(?:поставь|заведи|запусти|установи|сделай|включи|создай) таймер$|^засеки$"), "таймер на", "На сколько поставить таймер?"),
        Triple(Regex("^(?:поставь|заведи|установи|включи|создай) будильник$|^разбуди меня$|^разбуди$"), "будильник на", "На какое время поставить будильник?"),
        Triple(Regex("^(?:поставь |сделай |установи |измени |настрой )?громкость$"), "громкость", "Какую громкость поставить, от 0 до 100?"),
        Triple(Regex("^(?:поставь |сделай |установи |измени |настрой )?яркость(?: экрана)?$"), "яркость", "Какую яркость поставить, от 0 до 100?"),
        Triple(Regex("^(?:позвони|набери|вызови|позвонить|сделай звонок)$"), "позвони", "Кому позвонить?"),
        Triple(Regex("^(?:напиши|отправь|пошли)(?: сообщение| смс| sms)?$"), "напиши", "Кому и где написать? Например: Маше в телеграм привет."),
        Triple(Regex("^(?:открой|запусти)(?: приложение)?$"), "открой", "Что открыть?"),
        Triple(Regex("^(?:проложи |построй |покажи )?маршрут$|^как (?:доехать|добраться|дойти|пройти|проехать)$"), "маршрут до", "Куда построить маршрут?"),
        Triple(Regex("^(?:включи|поставь|найди) (?:песню|трек)$"), "включи песню", "Какую песню включить?"),
        Triple(Regex("^запомни$|^запомни кое что$"), "запомни", "Что запомнить?"),
        Triple(Regex("^(?:(?:запиши|добавь|создай|сделай|начни) (?:новую )?заметку|(?:новая )?заметка|(?:я )?(?:продиктую|надиктую|буду диктовать)(?: заметку)?|(?:надиктуй|диктуй) заметку|диктофон|включи диктофон)$"), "запиши заметку", "Диктуйте, сэр, я слушаю."),
    )

    /** The answer to a question Jarvis asked («На сколько поставить таймер?» → «на 5 минут»), as one instant step, or null. */
    fun resolveAsk(prefix: String, answer0: String): Step? {
        var a = tidy(clean(answer0)).trim(' ', ',', '.', '!', '?')
        if (a.isEmpty()) return null
        if (norm(prefix).split(' ').last() in setOf("на", "до", "в", "к")) a = a.replace(Regex("^(?:на|до|в|во|к|ко)\\s+", RegexOption.IGNORE_CASE), "")
        if (a.isEmpty()) return null
        return rule("$prefix $a")
    }

    /** Model text that is junk (JSON pieces, one word over and over, no letters) is not read aloud. "" = junk. */
    fun sane(s0: String): String {
        val s = s0.trim()
        if (s.length < 2) return ""
        if (Regex("[{}\\[\\]]|\"a\"\\s*:|<\\||\\|>|\\\\u").containsMatchIn(s)) return ""
        val letters = s.count { it.isLetter() }
        if (letters < 2 || letters * 2 < s.length) return ""
        if (Regex("(.)\\1{5,}").containsMatchIn(s)) return ""
        val w = norm(s).split(' ').filter { it.isNotEmpty() }
        if (w.size >= 6 && w.toSet().size * 3 <= w.size) return ""
        return s
    }

    private val EXAMPLES = linkedMapOf("timer" to "таймер на 5 минут", "alarm" to "будильник на 7:30", "volume" to "громкость 50",
        "brightness" to "яркость 70", "media" to "включи музыку Queen", "dial" to "позвони маме", "sms" to "напиши Маше в телеграм привет",
        "flashlight" to "включи фонарик", "dnd" to "включи не беспокоить", "note" to "запиши заметку купить хлеб", "battery" to "сколько заряда",
        "time" to "который час", "settings" to "настройки wifi", "open_app" to "открой ютуб", "web_search" to "найди погоду в Москве")

    /** When neither a rule nor the model understood: a hint built from the words that were heard. */
    fun fallback(text: String): String {
        val h = hinted(clean(text))
        val k = EXAMPLES.keys.firstOrNull { it in h }
        return if (k != null) "Не до конца понял. Скажите, например: «${EXAMPLES[k]}»."
        else "Не понял. Скажите иначе, или начните со слова «сам», и я попробую сделать это на экране."
    }

    // ---------- 4.9: morning and night ----------
    private val R_MORNING = Regex("^(?:доброе утро|с добрым утром|всем доброе утро|я проснулся|я проснулась|утренний обзор)(?: джарвис)?$")
    private val R_NIGHT = Regex("^(?:спокойной ночи|доброй ночи|я спать|я иду спать|я спать иду|я пошел спать|я пошла спать|пора спать|ночной режим)(?: джарвис)?$")

    /** «доброе утро» -> "morning", «спокойной ночи» -> "night". */
    fun routine(text: String): String? {
        val t = norm(tidy(clean(text)))
        return when { R_MORNING.matches(t) -> "morning"; R_NIGHT.matches(t) -> "night"; else -> null }
    }

    private fun builtinUnchanged(c: UserCommand) = CommandStore.DEFAULTS.any { it.name.equals(c.name, true) && it.steps == c.steps }

    // ---------- 4.9: phone state ----------
    private val R_STORAGE = Regex("^(?:сколько |какой |какая )?(?:у меня )?(?:свободной |свободного )?(?:памяти|места)(?: на телефоне| в телефоне)?(?: свободно| осталось| есть| занято)?(?: на телефоне| в телефоне)?$|^(?:свободная|свободное) (?:память|место)$|^сколько (?:свободно|осталось|занято) (?:памяти|места)(?: на телефоне| в телефоне)?$|^хватит ли места$")
    private val R_RAM = Regex("^(?:сколько |какой |какая )?(?:у меня )?(?:свободной |занятой )?(?:оперативки|оперативной памяти|оперативка|оперативная память|озу|ram)(?: занято| свободно| осталось| используется| есть)?$|^сколько (?:занято|свободно|осталось) (?:оперативки|оперативной памяти|озу|ram)$")
    private val R_ANDROID = Regex("^(?:какой|какая) (?:у меня )?(?:версия )?(?:андроид\\p{L}*|android)(?: у меня| на телефоне)?$|^версия (?:андроид\\p{L}*|android)$|^какой у меня (?:телефон|смартфон)$|^какая (?:у меня )?модель телефона$")
    private val R_WIFI = Regex("^(?:к )?(?:какой|какому|какая|какое)(?: сети| сеть)? (?:wifi|wi fi|вайфа\\p{L}*|вай фа\\p{L}*)(?: сети| сеть)?(?: я| ты| телефон)?(?: подключен\\p{L}*)?(?: сейчас)?$|^(?:я )?подключен\\p{L}* (?:ли )?(?:к )?(?:wifi|wi fi|вайфаю|вай фаю|интернету|сети)$|^(?:есть ли|есть) (?:интернет|сеть)$|^интернет есть$|^какая сеть(?: подключена)?$")
    private val R_CHARGING = Regex("^(?:заряжается ли(?: телефон| смартфон)?|телефон заряжается|заряжается телефон|заряжается|идет ли зарядка|идет зарядка|телефон на зарядке|на зарядке ли телефон|стоит ли на зарядке)$")

    /** «сколько памяти свободно», «какой у меня андроид»… -> storage | ram | android | wifi | charging. */
    fun phoneQ(t: String): String? = when {
        R_CHARGING.matches(t) -> "charging"
        R_RAM.matches(t) -> "ram"
        R_STORAGE.matches(t) -> "storage"
        R_ANDROID.matches(t) -> "android"
        R_WIFI.matches(t) -> "wifi"
        else -> null
    }

    // ---------- 4.9: messages, music, maps ----------
    private val APPW = "(телеграм\\p{L}*|телеграмм\\p{L}*|телег\\p{L}*|тг|telegram|ватсап\\p{L}*|вотсап\\p{L}*|вацап\\p{L}*|ватцап\\p{L}*|whatsapp|смс|sms|эсэмэс\\p{L}*)"
    private val VW = "(?:напиши|написать|отправь|отправить|пошли|скинь|черкни)(?: сообщение| сообщения)?"
    private val R_MSG_A = Regex("^$VW (?:в|во|через|по) $APPW[,:]?\\s+([\\p{L}\\p{N}-]+)(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)
    private val R_MSG_B = Regex("^$VW ([\\p{L}\\p{N}-]+) (?:в|во|через|по) $APPW(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)
    private val R_MSG_C = Regex("^(?:(?:напиши|отправь|пошли|скинь) )?(?:смс|sms|эсэмэс\\p{L}*|сообщение)(?: для)? ([\\p{L}\\p{N}-]+)(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)
    private val R_MSG_D = Regex("^(?:напиши|отправь|пошли|скинь) ([\\p{L}\\p{N}-]+) (?:смс|sms|эсэмэс\\p{L}*|сообщение)(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)
    private val R_MSG_APPONLY = Regex("^$VW (?:в|во|через|по) $APPW$", RegexOption.IGNORE_CASE)

    private fun appKey(w: String): String { val x = w.lowercase(); return when {
        x.startsWith("тел") || x == "тг" || x == "telegram" -> "tg"
        x.startsWith("ват") || x.startsWith("вот") || x.startsWith("вац") || x == "whatsapp" -> "wa"
        else -> "sms" } }

    private val NOT_WHO = setOf("мне", "что", "это", "текст", "сообщение", "письмо", "в", "на", "и")

    /** «напиши Маше в телеграм привет как дела» -> msg tg|Маше|привет как дела; no text -> a question. Never sends by itself. */
    fun msgStep(raw: String): Step? {
        val s = raw.trim().trimEnd('.', '!')
        R_MSG_APPONLY.find(s)?.let { m -> return Step("ask", s + "|Кому и что написать в " + appName(appKey(m.groupValues[1])) + "?") }
        var app: String; var who: String; var text: String
        val a = R_MSG_A.find(s); val b = R_MSG_B.find(s); val c = R_MSG_C.find(s); val d = R_MSG_D.find(s)
        when {
            b != null -> { who = b.groupValues[1]; app = appKey(b.groupValues[2]); text = b.groupValues[3] }
            a != null -> { app = appKey(a.groupValues[1]); who = a.groupValues[2]; text = a.groupValues[3] }
            c != null -> { app = "sms"; who = c.groupValues[1]; text = c.groupValues[2] }
            d != null -> { app = "sms"; who = d.groupValues[1]; text = d.groupValues[2] }
            else -> return null
        }
        if (who.lowercase() in NOT_WHO) return null
        text = text.trim().trim(',', ':', ';', '—', '-', '«', '»', '"', ' ')
        if (text.isEmpty()) return Step("ask", s + "|Что написать?")
        return Step("msg", "$app|$who|$text")
    }

    fun appName(k: String) = when (k) { "tg" -> "Telegram"; "wa" -> "WhatsApp"; else -> "SMS" }

    private val R_MUSIC = Regex("^(?:включи|вруби|поставь|запусти|сыграй|играй|найди|хочу послушать|давай послушаем)(?: мне)? (?:музыку|музон|песню|песни|трек|треки|альбом|плейлист|группу|исполнителя)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val R_MUSIC_IN = Regex("^(?:включи|вруби|поставь|найди|запусти) (.+?) (?:в|на|во) (спотифа\\p{L}*|spotify|яндекс музык\\p{L}*|ютуб музык\\p{L}*|youtube music|ютубе|ютуб|youtube)$", RegexOption.IGNORE_CASE)
    private val MUSIC_NOT = Regex("^(?:по)?(?:громче|тише)$|^(?:на )?паузу$|^дальше$|^(?:с )?начала$|^громче$")

    /** «включи музыку Queen» -> music Queen; «включи Кино в спотифай» -> music Кино|spotify. */
    fun musicStep(raw: String): Step? {
        val s = raw.trim().trimEnd('.', '!', '?')
        R_MUSIC_IN.find(s)?.let { m ->
            val app = m.groupValues[2].lowercase().let { when { it.startsWith("спот") || it == "spotify" -> "spotify"; "муз" in it || "music" in it -> "ytmusic"; else -> "youtube" } }
            val q = m.groupValues[1].replace(Regex("^(?:музыку|песню|песни|трек|альбом|плейлист|группу)\\s*", RegexOption.IGNORE_CASE), "").trim()
            return Step("music", "$q|$app")
        }
        val m = R_MUSIC.find(s) ?: return null
        val q = m.groupValues[1].trim()
        if (MUSIC_NOT.matches(norm(q))) return null
        return Step("music", q)
    }

    private val R_ROUTE = Regex("^(?:проложи |построй |покажи |сделай )?(?:маршрут|путь|дорогу)(?: мне)? (?:до|в|во|к|ко|на) (.+)$|^как (?:мне )?(?:доехать|добраться|дойти|пройти|проехать)(?: мне)? (?:до|в|во|к|ко|на) (.+)$|^(?:поехали|вези меня|отвези меня|едем|навигатор) (?:до|в|во|к|на) (.+)$", RegexOption.IGNORE_CASE)
    private val R_MAP = Regex("^(?:покажи|найди|открой|где) (?:на карте|на картах) (.+)$|^(?:покажи|найди) (.+?) на карте$", RegexOption.IGNORE_CASE)

    fun placeStep(raw: String): Step? {
        val s = raw.trim().trimEnd('.', '!', '?')
        R_ROUTE.find(s)?.let { m -> val d = (1..3).map { m.groupValues[it] }.first { it.isNotEmpty() }.trim(); if (d.isNotEmpty()) return Step("route", d) }
        R_MAP.find(s)?.let { m -> val d = (1..2).map { m.groupValues[it] }.first { it.isNotEmpty() }.trim(); if (d.isNotEmpty()) return Step("map", d) }
        return null
    }


    // ---------- 5.7: shopping list ----------
    private val SHOP_W = "(?:мой |наш |мою )?(?:список )?(?:покупок|покупки|продуктов|продукты|магазин)"
    private val R_SHOP_ADD = Regex("^(?:добавь|положи|занеси|внеси|запиши|закинь|поставь) (.+?) (?:в|на) $SHOP_W$")
    private val R_SHOP_ADD2 = Regex("^(?:добавь|запиши|занеси|внеси) (?:в|на) $SHOP_W (.+)$")
    private val R_SHOP_READ = Regex("^(?:что (?:мне |нам )?(?:надо |нужно |еще |там )?(?:купить|взять)(?: в магазине)?|что (?:там )?(?:у меня )?(?:в|по) (?:моем |нашем )?(?:списке покупок|списку|покупках)|(?:прочитай|покажи|озвучь|назови|скажи)(?: мне)? (?:мой |весь |наш )?(?:список покупок|покупки)|(?:мой |наш )?список покупок|покупки)$")
    private val R_SHOP_DEL = Regex("^(?:убери|удали|вычеркни|сотри) (.+?) (?:из|со) (?:моего |нашего )?(?:списка )?(?:покупок|покупки|продуктов)$|^вычеркни (.+)$")
    private val R_SHOP_BOUGHT = Regex("^(?:я |мы )?(?:купил|купила|купили|взял|взяла|взяли) (.+)$")
    private val R_SHOP_CLEAR = Regex("^(?:очисти|удали|сотри|сбрось|обнули|опустоши) (?:весь |мой |наш )?(?:список покупок|покупки|список продуктов)$")

    private fun shopItems(s: String): List<String> =
        s.split(Regex("\\s+и\\s+|,|;")).map { it.trim().trim('.', '!', '?', ' ') }.filter { it.isNotEmpty() }

    /** One-phrase shopping commands; a «купил X» only counts when X is really on the list. */
    fun shopStep(t: String): Step? {
        if (R_SHOP_CLEAR.matches(t)) return Step("shop", "clear")
        if (R_SHOP_READ.matches(t)) return Step("shop", "read")
        R_SHOP_ADD.find(t)?.let { m -> val l = shopItems(m.groupValues[1]); if (l.isNotEmpty() && !t.startsWith("запиши заметк")) return Step("shop", "add|" + l.joinToString(";")) }
        R_SHOP_ADD2.find(t)?.let { m -> val l = shopItems(m.groupValues[1]); if (l.isNotEmpty()) return Step("shop", "add|" + l.joinToString(";")) }
        R_SHOP_DEL.find(t)?.let { m -> val l = shopItems(m.groupValues[1].ifEmpty { m.groupValues[2] }); if (l.isNotEmpty()) return Step("shop", "del|" + l.joinToString(";")) }
        R_SHOP_BOUGHT.find(t)?.let { m ->
            val l = shopItems(m.groupValues[1])
            val sh = shop
            if (sh != null && l.isNotEmpty() && l.all { sh.has(it) }) return Step("shop", "del|" + l.joinToString(";"))
        }
        return null
    }

    // ---------- 4.9: personal memory ----------
    private val R_MEM_PUT = Regex("^(?:запомни|запомните|запиши себе|заруби себе на носу)[,:]?\\s+(?:что\\s+|то что\\s+|,\\s*что\\s+)?(.+)$", RegexOption.IGNORE_CASE)
    private val R_MEM_LIST = Regex("^(?:что ты (?:помнишь|запомнил|запомнила|знаешь обо мне|обо мне знаешь|помнишь обо мне|про меня знаешь)|покажи (?:что|все что) (?:ты )?(?:запомнил|помнишь)|твоя память|что в памяти|что ты еще помнишь)$")
    private val R_MEM_FORGET = Regex("^(?:забудь|забудьте|сотри из памяти|удали из памяти)(?: пожалуйста)?[,:]?\\s+(?:про |о |об |что |то что )?(.+)$")
    private val R_MEM_ASK = Regex("^(?:а )?(?:где(?: же)?|куда я (?:положил|положила|поставил|поставила|дел|дела|спрятал|спрятала|оставил|оставила|припарковал|припарковала)|(?:ты )?помнишь (?:где|что|куда|какой|какая|какое)|что я (?:говорил|говорила|просил запомнить|просила запомнить) (?:про|о|об)|напомни (?:где|что|куда|какой|какая|какое))\\s+(.+)$")
    private val PERSONAL = Regex("\\b(?:мои|мой|моя|мое|моих|я|мне|свои|свой)\\b")

    /** «где ключи» / «куда я положил паспорт»: the remembered fact, «not told» for a personal question, or null (then the model answers). */
    fun memAsk(t: String): Step? {
        val m = R_MEM_ASK.find(t) ?: return null
        val q = m.groupValues[1]
        val f = mem?.find(q)
        if (f != null) return Step("say", "Вы просили запомнить: ${f.text}.")
        if (mem != null && (PERSONAL.containsMatchIn(t) || t.startsWith("напомни ") || "помнишь" in t || t.startsWith("куда я"))) {
            val what = MemStore.words(q).joinToString(" ").ifEmpty { "это" }
            return Step("say", "Про $what вы мне ничего не говорили. Скажите: запомни, что …")
        }
        return null
    }


    // ---------- 5.3: phone butler (notifications, calendar, alarms, calls, quick settings, clipboard) ----------
    private val APPN = "(телеграм\\p{L}*|телеграмм\\p{L}*|телег\\p{L}*|тг|telegram|ватсап\\p{L}*|вотсап\\p{L}*|вацап\\p{L}*|ватцап\\p{L}*|whatsapp|вк|вконтакте|контакте|почт\\p{L}*|gmail|джимейл\\p{L}*|инстаграм\\p{L}*|инсте|инстe|дискорд\\p{L}*|discord|ютуб\\p{L}*|youtube|смс|sms|сообщениях|вайбер\\p{L}*|viber)"
    private val R_NOTIF_APP = Regex("^(?:что (?:нового|пришло|пишут|там|новенького) (?:в|во|из) $APPN|(?:прочитай |покажи |озвучь )?(?:уведомления|сообщения) (?:из|в|от) $APPN|что (?:в|во) $APPN|есть (?:что|что нибудь|новое|новые) (?:в|из|во) $APPN|(?:прочитай|покажи) $APPN)$")
    private val R_NOTIF_WHO = Regex("^(?:что (?:пишет|написал|написала|прислал|прислала|ответил|ответила)(?: мне)?|есть (?:что|что нибудь|сообщения|новое) от|(?:прочитай |покажи )?(?:сообщения|уведомления|сообщение) от|что от) ([\\p{L}\\p{N}-]+(?: [\\p{L}\\p{N}-]+)?)(?: (?:в|во) $APPN)?$")
    private val R_NOTIF_N = Regex("^(?:прочитай|озвучь|покажи)(?: мне)?(?: последние)? (\\d{1,2}) (?:последних )?уведомлен\\p{L}*$|^(?:прочитай|озвучь) все уведомления$")
    private val NOT_WHO2 = setOf("мне", "там", "нового", "новое", "в", "во", "про", "о", "об", "это", "он", "она", "они")
    private val R_REPLY = Regex("^(?:ответь|ответьте|ответить|напиши в ответ|ответь в ответ)(?:\\s+(ей|ему|им|туда|на это|на него|на нее|на неё))?(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)
    private val REPLY_NOT = setOf("на", "мне", "честно", "почему", "зачем", "как", "кто", "где", "когда", "сам", "сама", "пожалуйста", "нам", "себе")

    private val R_CAL1 = Regex("^(?:что у меня|расписание|события|встречи|планы|дела|что запланировано|что по плану)(?: на)? (сегодня|завтра|послезавтра)(?: в календаре)?$")
    private val R_CAL2 = Regex("^(?:какие (?:у меня )?(?:планы|дела|встречи|события)|мои (?:планы|встречи|события|дела)|что (?:у меня )?в календаре|есть ли (?:у меня )?(?:встречи|планы|дела|события)|что (?:у меня )?запланировано)(?: на)?(?: (сегодня|завтра|послезавтра))?(?: в календаре| у меня)?$")
    private val R_CAL_ADD = Regex("^(?:(?:добавь|создай|запиши|внеси|поставь|сделай)(?: в календарь)? (встречу|событие|мероприятие|созвон|встреча)|(?:добавь|внеси|запиши) в календарь|запланируй|назначь (встречу|созвон))(?:[,:]?\\s+(.*))?$", RegexOption.IGNORE_CASE)

    private val R_ALARM_IN = Regex("^(?:поставь |заведи |установи |включи )?(?:будильник|разбуди меня|разбуди)(?: на)? через (.+)$")
    private val R_ALARM_Q = Regex("^(?:какие (?:у меня )?(?:есть )?будильники|какой (?:у меня )?будильник(?: стоит| поставлен)?|на (?:сколько|когда|какое время) (?:стоит |поставлен )?(?:у меня )?будильник|во сколько (?:стоит |поставлен )?(?:у меня )?будильник|когда (?:прозвенит |зазвонит )?будильник|(?:есть ли|стоит ли|поставлен ли) будильник|будильник стоит|следующий будильник)$")
    private val R_ALARM_OFF = Regex("^(?:отмени|выключи|отключи|удали|убери|сними)(?: мой| этот| следующий| ближайший| утренний)? будильник$|^(?:отмени|выключи|отключи|удали|убери|сними) (?:все|мои|все мои) будильники$")

    private val R_CALLS = Regex("^(?:кто (?:мне )?(?:звонил|звонила|звонили)(?: мне)?(?: сегодня)?|кто последний звонил|(?:покажи |прочитай )?(?:пропущенные(?: звонки| вызовы)?|последние (?:звонки|вызовы))|(?:есть |были )(?:ли )?(?:пропущенные|звонки)(?: звонки)?|журнал звонков|список звонков|последний звонок)$")
    private val R_REDIAL = Regex("^(?:перезвони(?: (?:последнему|ему|ей|обратно|последнему звонившему|на последний номер))?|(?:позвони|набери) (?:последнему|последнему звонившему|на последний номер|последний номер))$")

    private val R_AIR = Regex("^(?:(?:включи|выключи|отключи|открой|вруби) )?(?:режим (?:полета|самолета)|авиа ?режим|самолетный режим|режим в самолете)$")
    private val R_DARK = Regex("^(?:(?:включи|выключи|отключи|открой|сделай|поставь|верни) )?(?:темн\\p{L}* (?:тему|тема|режим)|светл\\p{L}* (?:тему|тема)|тему (?:темной|светлой))$")
    private val R_SAVER = Regex("^(?:(?:включи|выключи|отключи|открой|вруби) )?(?:режим )?(?:экономи\\p{L}*(?: (?:энергии|заряда|батареи|аккумулятора))?|энергосбережени\\p{L}*)$")
    private val R_ROT = Regex("^(?:(включи|вруби|выключи|отключи|выруби|заблокируй|разблокируй) )?(?:авто ?поворот\\p{L}*(?: экрана)?|автоматический поворот(?: экрана)?|поворот экрана)$")
    private val R_NET = Regex("^(?:(?:включи|выключи|отключи|открой) )?(?:мобильн\\p{L}* (?:интернет|данные|передачу данных)|передачу данных)$|^(?:включи|выключи|отключи) интернет$")
    private val R_NFC = Regex("^(?:(?:включи|выключи|отключи|открой) )?(?:nfc|нфс|энэфси|бесконтактную оплату)$")

    private val R_LAP = Regex("^(?:круг|новый круг|отметь круг|засеки круг|отсечка|отметка|круг секундомера|секундомер круг|следующий круг)$")
    private val R_CLIP_SET = Regex("^(?:продиктуй и скопируй|запомни и скопируй|скопируй(?: в буфер(?: обмена)?)?(?: текст)?|запиши в буфер(?: обмена)?|положи в буфер(?: обмена)?|в буфер(?: обмена)?)[,:]?\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val R_CLIP_READ = Regex("^(?:прочитай|озвучь|покажи|что в|что лежит в|что у меня в)(?: мой)? буфер\\p{L}*(?: обмена)?$|^что (?:я )?(?:скопировал\\p{L}*|копировал\\p{L}*)$")
    private val R_CLIP_WORDS = Regex("^(?:посчитай|подсчитай|сосчитай|сколько) (?:слова|слов|символы|символов|букв|буквы)(?: и (?:символы|символов|слова|слов|букв))? (?:в|во) (?:буфере|буфер|скопированном)(?: обмена)?$")

    /** «что пишет Маша», «ответь ей ок», «что у меня завтра», «кто звонил», «режим полёта», «скопируй …»: one step or null. */
    private fun butler(t: String, tn: String, raw: String): Step? {
        R_NOTIF_N.find(tn)?.let { m -> return Step("read_notifs", "n=" + (m.groupValues[1].toIntOrNull() ?: 10).coerceIn(1, 15)) }
        R_NOTIF_APP.find(t)?.let { m -> return Step("read_notifs", "app=" + appAlias(m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: "")) }
        R_NOTIF_WHO.find(t)?.let { m ->
            val who = m.groupValues[1]
            if (who.split(' ').first() !in NOT_WHO2 && who !in NOT_WHO2) {
                val app = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { ";app=" + appAlias(it) } ?: ""
                return Step("read_notifs", "who=$who$app")
            }
        }
        replyStep(raw)?.let { return it }
        R_CAL1.find(t)?.let { return Step("cal", dayN(it.groupValues[1]).toString()) }
        R_CAL2.find(t)?.let { return Step("cal", dayN(it.groupValues[1]).toString()) }
        calAddStep(raw)?.let { return it }
        R_ALARM_IN.find(tn)?.let { m -> durSecs(m.groupValues[1])?.let { s -> return Step("alarm", "in:" + s.coerceIn(60, 86400)) } }
        if (R_ALARM_Q.matches(t)) return Step("alarm_q", "")
        if (R_ALARM_OFF.matches(t)) return Step("alarm_off", if (t.endsWith("будильники")) "all" else "next")
        if (R_CALLS.matches(t)) return Step("calls", "list")
        if (R_REDIAL.matches(t)) return Step("calls", "redial")
        if (R_AIR.matches(t)) return Step("settings", "airplane")
        if (R_DARK.matches(t)) return Step("settings", "dark")
        if (R_SAVER.matches(t)) return Step("settings", "saver")
        if (R_NET.matches(t)) return Step("settings", "internet")
        if (R_NFC.matches(t)) return Step("settings", "nfc")
        R_ROT.find(t)?.let { m -> return Step("rotate", when (m.groupValues[1]) { "" -> "toggle"; "включи", "вруби", "разблокируй" -> "on"; else -> "off" }) }
        if (Regex("^(?:быстрые настройки|открой быстрые настройки|панель быстрых настроек|покажи быстрые настройки)$").matches(t)) return Step("screen", "quick")
        if (Regex("^(?:раздели экран|разделить экран|разделенный экран|два окна|раздели окно|сплит скрин|split screen)$").matches(t)) return Step("screen", "split")
        if (Regex("^(?:меню (?:выключения|питания)|кнопка питания|покажи меню выключения)$").matches(t)) return Step("screen", "power")
        if (R_LAP.matches(t)) return Step("stopwatch", "lap")
        if (R_CLIP_WORDS.matches(t)) return Step("clip", "words")
        if (R_CLIP_READ.matches(t)) return Step("clip", "read")
        R_CLIP_SET.find(raw.trim())?.let { m ->
            val x = m.groupValues[1].trim().trim('«', '»', '"', ' ')
            if (x.isNotEmpty() && norm(x) !in setOf("это", "ссылку", "текст", "его", "ее", "все", "в буфер")) return Step("clip_set", x)
        }
        return null
    }

    private fun dayN(w: String) = when (w) { "завтра" -> 1; "послезавтра" -> 2; else -> 0 }

    /** «ответь ей ок» -> reply last|ок; «ответь Маше буду позже» -> reply |Маше буду позже (Actions finds Маша); no text -> a question. Never sends by itself. */
    fun replyStep(raw: String): Step? {
        val s = raw.trim().trimEnd('.', '!')
        val m = R_REPLY.find(s) ?: return null
        val pron = if (m.groupValues[1].isEmpty()) "" else "last"
        var text = m.groupValues[2].trim().trim(',', ':', ';', '—', '-', '«', '»', '"', ' ')
        if (pron.isEmpty() && norm(text).substringBefore(' ') in REPLY_NOT) return null
        text = text.replace(Regex("^(?:что|чтобы)[,]?\\s+", RegexOption.IGNORE_CASE), "").trim()
        if (text.isEmpty()) return Step("ask", s + "|Что ответить?")
        return Step("reply", "$pron|$text")
    }

    /** «добавь встречу завтра в 15 с Петей» -> cal_add at+1:15:00|Встреча с Петей; no time -> a question. The calendar app asks to save. */
    fun calAddStep(raw: String): Step? {
        val s = raw.trim().trimEnd('.', '!', '?')
        val m = R_CAL_ADD.find(s) ?: return null
        val nounW = norm(m.groupValues[1].ifEmpty { m.groupValues[2] })
        val noun = when { nounW.startsWith("встреч") -> "Встреча"; nounW.startsWith("событи") -> "Событие"; nounW.startsWith("мероприят") -> "Мероприятие"; nounW.startsWith("созвон") -> "Созвон"; else -> "" }
        val rest = m.groupValues[3].trim()
        if (rest.isEmpty()) return Step("ask", s + "|Когда и с кем? Например: завтра в 15 с Петей.")
        val r = remindArgCased("напомни $rest") ?: return null
        if (r.isEmpty()) return Step("ask", s + "|На когда? Например: завтра в 15.")
        val text = r.substringAfter('|').let { if (it == "напоминание") "" else it }
        val title = listOf(noun, text).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "Событие" }.replaceFirstChar { it.uppercase() }
        return Step("cal_add", r.substringBefore('|') + "|" + title)
    }

    fun rule(clause0: String): Step? = runCatching { ruleCore(clause0) }.getOrNull()

    private fun ruleCore(clause0: String): Step? {
        val clause = tidy(clause0)
        val t0 = norm(clause)
        if (FindPhone.matches(t0)) return Step("findphone", "on")
        GestureRules.cmd(t0)?.let { return Step("gestures", it) }
        // «напомни, где ключи» / «где мои ключи»: the user's own memory, before reminders take «напомни»
        memAsk(t0)?.let { return it }
        shopStep(t0)?.let { return it }
        Currency.parse(t0)?.let { return Step("fx", it) }
        Weather.parse(t0)?.let { return Step("weather", it) }
        Translate.parse(t0)?.let { return Step("translate", it) }
        News.parse(t0)?.let { return Step("news", it) }
        MyNet.parse(t0)?.let { return Step("mynet", it) }
        Archive.parse(clause)?.let { return Step("archive", it) }
        Subs.parse(clause)?.let { return Step("subs", it) }
        Sos.parse(t0)?.let { return Step("sos", it) }
        Drive.parse(t0)?.let { return Step("drive", it) }
        // 6.8: «проверь номер …», «чей это код +44», «это мошенники?», «дорки для example.com», «разбери фото», «убери геометку с фото»
        // 7.3: «разбери это» / «разбери всё»: one input, every tool that fits
        AllCheck.parse(clause)?.let { return it }
        MailHdr.parse(clause)?.let { return it }
        LinkCheck.parse(clause)?.let { return it }
        OsintRules.parse(clause)?.let { return it }
        // 6.7: «полный разбор example.com», «разбор айпи …», «проверь сайт …», «проверь меня» (only the user's own saved data)
        FullRecon.parse(clause)?.let { return when (it) {
            "me" -> Step("recon_me", "")
            "meonly" -> Step("say", FullRecon.ME_ONLY)
            "notinfra" -> Step("say", FullRecon.NOT_INFRA)
            else -> Step("recon_full", "ask:$it")
        } }
        // reminders first: their text may hold any words ("напомни через час проверить почту")
        if (Regex("^(?:покажи |прочитай |назови |озвучь )?(?:мои |все )?напоминания$|^какие (?:у меня )?(?:есть )?напоминания$|^есть (?:ли )?напоминания$").matches(t0)) return Step("reminders", "list")
        if (Regex("^(?:отмени|удали|убери|сбрось|очисти|выключи) (?:мои |все )?(?:мои |все )?напоминани[ея]$").matches(t0)) return Step("reminders", "cancel")
        remindArgCased(clause)?.let {
            if (it.isNotEmpty()) return Step("remind", it)
            // no time yet: ask, and the answer («через 10 минут») completes the same phrase
            val base = clause.trim().trim(' ', ',', '.', '!', '?')
            val bare = Regex("^напомни(?:те)?(?: мне| нам)?$").matches(t0)
            return Step("ask", base + "|" + if (bare) "О чём и когда напомнить?" else "Скажите, когда напомнить. Например: через 10 минут или завтра в 9.")
        }
        if (isRecon(clause)) reconTarget(clause)?.let { target ->
            val lc = clause.lowercase()
            val mode = when {
                "whois" in lc || "вхоис" in lc || "хуиз" in lc -> "whois"
                "поддомен" in lc -> "subdomains"
                "shodan" in lc || "шодан" in lc || "порт" in lc || "уязвим" in lc -> "shodan"
                "wayback" in lc || "вейбэк" in lc || "архив" in lc -> "wayback"
                "заголовк" in lc -> "headers"
                "urlscan" in lc -> "urlscan"
                ("dns" in lc || "днс" in lc) -> "dns"
                else -> "auto"
            }
            return Step("recon", "$mode $target")
        }
        val t = norm(clause)
        if (t.isEmpty()) return null
        val tn = numify(t)          // "пять минут" -> "5 минут", only for the number rules below
        val raw = clause.trim()
        if (R_HELP.matches(t)) return Step("help", "")
        ASKS.firstOrNull { it.first.matches(t) }?.let { return Step("ask", it.second + "|" + it.third) }
        butler(t, tn, raw)?.let { return it }
        msgStep(raw)?.let { return it }
        R_MEM_PUT.find(raw)?.let { m ->
            val n = norm(m.groupValues[1])
            if (!n.startsWith("команд") && n !in setOf("видео", "экран", "звук", "голос", "заметку", "это")) return Step("mem_put", m.groupValues[1].trim().trim(',', '.', '!', ' '))
        }
        if (R_MEM_LIST.matches(t)) mem?.let { return Step("say", it.say()) }
        R_MEM_FORGET.find(t)?.let { m -> if (!m.groupValues[1].startsWith("команд")) return Step("mem_forget", m.groupValues[1]) }
        musicStep(raw)?.let { return it }
        placeStep(raw)?.let { return it }
        Regex("^(?:нажми|тапни|кликни|ткни)(?: на)?(?: кнопку)? (.+)$").find(t)?.let { return Step("tap", it.groupValues[1]) }
        Regex("^(?:напечатай|введи|впиши) (.+)$", RegexOption.IGNORE_CASE).find(raw)?.let { return Step("type", it.groupValues[1]) }
        Regex("^(?:скажи|произнеси) (.+)$", RegexOption.IGNORE_CASE).find(raw)?.let { m ->
            val rest = m.groupValues[1]
            // "скажи время", "скажи сколько будет 2 плюс 2": the question, not the words
            calc(rest)?.let { return Step("say", it) }
            worldTime(rest)?.let { return Step("say", it) }
            convert(rest)?.let { return Step("say", it) }
            ruleCore(rest)?.takeIf { it.a in setOf("time", "battery", "help", "read_notes", "read_notifs", "days_to", "stopwatch", "reminders", "phone", "cal", "alarm_q", "calls", "clip") }?.let { return it }
            memAsk(norm(rest))?.let { return it }
            return Step("say", rest)
        }
        Regex("^(?:позвони|набери|вызови|перезвони)(?: на)?(?: номер)? (.+)$", RegexOption.IGNORE_CASE).find(raw)?.let { m ->
            val who = m.groupValues[1].trim()
            // «позвони маме по громкой»: Jarvis turns the speaker on once the call connects
            val sp = Regex("[,]?\\s+(?:по|на|через|с) громк\\p{L}*(?: связ\\p{L}*)?$|[,]?\\s+по громкоговорителю$", RegexOption.IGNORE_CASE)
            return if (sp.containsMatchIn(who) && who.replace(sp, "").isNotBlank()) Step("dial", who.replace(sp, "").trim() + "|speaker") else Step("dial", who)
        }
        Regex("^(?:запиши заметку|добавь заметку|сделай заметку|создай заметку|запиши в заметки|заметка|запиши)[:,]? (.+)$", RegexOption.IGNORE_CASE).find(raw)?.let { m ->
            val n = m.groupValues[1].trim()
            if (norm(n) !in setOf("видео", "экран", "звук", "голос", "заметку")) return Step("note", n)
        }
        Regex("^(?:загугли|погугли|найди в браузере|поищи в браузере|найди в гугле|поищи в гугле|найди в яндексе) (.+)$", RegexOption.IGNORE_CASE).find(raw)?.let { return Step("browser_search", it.groupValues[1].trim()) }
        val dotted = raw.replace(Regex("\\s+точка\\s+", RegexOption.IGNORE_CASE), ".")
        Regex("^(?:открой|зайди на|перейди на)(?: сайт)? ((?:https?://)?[\\p{L}\\p{N}_-]+(?:\\.[\\p{L}\\p{N}_-]+)+(?:/\\S*)?)$", RegexOption.IGNORE_CASE).find(dotted)?.let { return Step("open_url", it.groupValues[1].trim()) }
        Regex("^открой сайт (.+)$", RegexOption.IGNORE_CASE).find(dotted)?.let { return Step("browser_search", it.groupValues[1].trim()) }
        // stopwatch, days until a date, units: before the calculator and the timer
        when {
            Regex("^(?:(?:запусти|включи|старт|начни|заведи|поставь) секундомер|засеки время|секундомер (?:старт|пуск|запусти|включи))$").matches(t) -> return Step("stopwatch", "start")
            Regex("^(?:(?:стоп|останови|выключи|отключи|выруби|заверши) секундомер|секундомер (?:стоп|останови|выключи))$").matches(t) -> return Step("stopwatch", "stop")
            Regex("^(?:сбрось|обнули) секундомер$").matches(t) -> return Step("stopwatch", "reset")
            Regex("^(?:сколько (?:прошло|натикало)(?: времени)?|сколько на секундомере|что на секундомере|время на секундомере)$").matches(t) -> return Step("stopwatch", "elapsed")
            t == "секундомер" -> return Step("stopwatch", "show")
        }
        R_DAYS.find(tn)?.let { m ->
            if (m.groupValues[2].isEmpty()) return Step("days_to", "ny")
            val d = m.groupValues[2].toInt(); val mo = MONTHS_G.indexOf(m.groupValues[3]) + 1
            val max = intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[mo - 1]
            return if (d in 1..max) Step("days_to", "%02d-%02d".format(mo, d)) else Step("say", "Такой даты нет.")
        }
        worldTime(clause)?.let { return Step("say", it) }
        relDate(clause)?.let { return Step("say", it) }
        calInfo(clause)?.let { return Step("say", it) }
        dateQ(clause)?.let { return Step("say", it) }
        bill(clause)?.let { return Step("say", it) }
        mathFn(clause)?.let { return Step("say", it) }
        untilClock(clause)?.let { return Step("say", it) }
        since(clause)?.let { return Step("say", it) }
        choose(clause)?.let { return Step("say", it) }
        convert(clause)?.let { return Step("say", it) }
        calc(clause)?.let { return Step("say", it) }
        timerArg(tn)?.let { return Step("timer", it) }
        alarmArg(tn)?.let { return Step("alarm", it) }
        extreme(t, "громкость|звук")?.let { return Step("volume", if (it == "max") "100" else "5") }
        extreme(t, "яркость")?.let { return Step("brightness", if (it == "max") "100" else "5") }
        Regex("^(?:сделай |поставь |установи )?(?:громкость|звук)(?: на)? (\\d{1,3})(?: процент\\p{L}*)?$").find(tn)?.let {
            return Step("volume", it.groupValues[1].toInt().coerceIn(0, 100).toString()) }
        Regex("^(?:сделай |поставь |установи )?яркость(?: экрана)?(?: на)? (\\d{1,3})(?: процент\\p{L}*)?$").find(tn)?.let {
            return Step("brightness", it.groupValues[1].toInt().coerceIn(0, 100).toString()) }
        Regex("^(?:сделай |поставь )?(?:громкость|звук) (?:на )?(?:половину|наполовину)$").find(t)?.let { return Step("volume", "50") }
        Regex("^(?:сделай |поставь )?яркость (?:на )?(?:половину|наполовину)$").find(t)?.let { return Step("brightness", "50") }
        Regex("^(?:случайное|рандомное|любое) число$|^(?:назови |загадай |скажи |дай |выбери )?(?:случайное|рандомное|любое) число(?: от (\\d{1,9}))?(?: до (\\d{1,9}))?$").find(tn)?.let { m ->
            var x = m.groupValues[1].toLongOrNull() ?: 1L; var y = m.groupValues[2].toLongOrNull() ?: 100L
            if (y < x) { val s = x; x = y; y = s }
            return Step("say", kotlin.random.Random.nextLong(x, y + 1).toString())
        }
        phoneQ(t)?.let { return Step("phone", it) }
        return when {
            Regex("^(?:включи|вруби|зажги) (?:фонарик|фонарь|свет)$|^(?:фонарик|фонарь)(?: включи)?$").matches(t) -> Step("flashlight", "on")
            Regex("^(?:выключи|выруби|погаси|отключи|убери) (?:фонарик|фонарь|свет)$|^(?:фонарик|фонарь) выключи$").matches(t) -> Step("flashlight", "off")
            Regex("^(?:выключи звук|без звука|отключи звук|убери звук)$").matches(t) -> Step("volume", "mute")
            Regex("^(?:включи звук|верни звук)$").matches(t) -> Step("volume", "unmute")
            Regex("^(?:включи |поставь )?(?:на )?(?:беззвучный|бесшумный)(?: режим)?$|^(?:включи )?(?:вибрацию|режим вибрации)$|^поставь на вибрацию$").matches(t) -> Step("volume", "mute")
            Regex("^(?:выключи|отключи|убери) (?:беззвучный|бесшумный)(?: режим)?$|^(?:включи )?(?:обычный|звуковой) режим$").matches(t) -> Step("volume", "unmute")
            Regex("^(?:назад|вернись назад|шаг назад|вернись)$").matches(t) -> Step("screen", "back")
            Regex("^(?:домой|на главный экран|вернись на главный экран|выйди на главный экран|главный экран|рабочий стол|на рабочий стол|сверни все|сверни)$").matches(t) -> Step("screen", "home")
            Regex("^(?:заблокируй|заблокируй телефон|заблокируй экран|выключи экран|блокировка)$").matches(t) -> Step("screen", "lock")
            Regex("^(?:сделай )?(?:скриншот|снимок экрана)$|^заскринь$").matches(t) -> Step("screen", "screenshot")
            R_TIME.matches(t) -> Step("time", "")
            R_DATE.matches(t) -> Step("time", "date")
            Regex("^(?:увеличь|добавь|подними|повысь|прибавь) (?:громкость|звук)$|^(?:сделай |еще |чуть )?(?:по)?громче(?: еще)?$|^(?:сделай )?(?:звук|музыку) (?:по)?громче$|^прибавь$").matches(t) -> Step("volume", "up")
            Regex("^(?:уменьши|снизь|опусти|понизь|убавь) (?:громкость|звук)$|^(?:сделай |еще |чуть )?(?:по)?тише(?: еще)?$|^(?:сделай )?(?:звук|музыку) (?:по)?тише$|^убавь$").matches(t) -> Step("volume", "down")
            Regex("^(?:увеличь|добавь|подними|повысь|прибавь) яркост\\p{L}*$|^(?:сделай )?(?:экран )?(?:по)?ярче$").matches(t) -> Step("brightness", "up")
            Regex("^(?:уменьши|снизь|понизь|убавь) яркост\\p{L}*$|^(?:сделай )?(?:экран )?(?:по)?темнее$").matches(t) -> Step("brightness", "down")
            Regex("^(?:пауза|на паузу|поставь на паузу|останови музыку|выключи музыку|стоп|стоп музыка)$").matches(t) -> Step("media", "pause")
            Regex("^(?:играй|продолжи|продолжай|продолжи музыку|включи музыку|вруби музыку|сними с паузы|воспроизведи)$").matches(t) -> Step("media", "play")
            Regex("^(?:следующий трек|следующая песня|следующую песню|следующий|следующая|следующую|дальше|переключи трек|переключи песню|включи следующую(?: песню)?)$").matches(t) -> Step("media", "next")
            Regex("^(?:предыдущий трек|предыдущая песня|предыдущую песню|прошлый трек|прошлую песню|предыдущий|предыдущая|предыдущую|верни трек|включи предыдущую(?: песню)?)$").matches(t) -> Step("media", "prev")
            Regex("^(?:(?:включи|вруби|поставь) )?(?:режим )?не беспокоить$").matches(t) -> Step("dnd", "on")
            Regex("^(?:выключи|выруби|отключи|убери) (?:режим )?не беспокоить$").matches(t) -> Step("dnd", "off")
            Regex("^(?:открой |покажи |зайди в )?настройки(?: (wifi|wi fi|вайфай|вай фай|bluetooth|блютуз|звука?|экрана|дисплея|батареи|аккумулятора|геолокации|местоположения|gps|приложений))?$").find(t)?.let { m ->
                val k = when (m.groupValues[1]) {
                    "wifi", "wi fi", "вайфай", "вай фай" -> "wifi"; "bluetooth", "блютуз" -> "bluetooth"
                    "звук", "звука" -> "sound"; "экрана", "дисплея" -> "display"; "батареи", "аккумулятора" -> "battery"
                    "геолокации", "местоположения", "gps" -> "location"; "приложений" -> "apps"; else -> "all" }
                return Step("settings", k) } != null -> null
            Regex("^(?:открой |покажи |включи |выключи |отключи |вруби )?(?:настройки )?(wifi|wi fi|вайфай|вай фай|bluetooth|блютуз|геолокацию|gps)$").find(t)?.let { m ->
                return Step("settings", when (m.groupValues[1]) { "bluetooth", "блютуз" -> "bluetooth"; "геолокацию", "gps" -> "location"; else -> "wifi" }) } != null -> null
            Regex("^(?:подбрось монетку|брось монетку|кинь монетку|монетка|орел или решка)$").matches(t) ->
                Step("say", if (kotlin.random.Random.nextBoolean()) "Орёл." else "Решка.")
            Regex("^(?:брось кубик|кинь кубик|подбрось кубик|брось кости|кубик)$").matches(t) ->
                Step("say", "Выпало " + (kotlin.random.Random.nextInt(6) + 1) + ".")
            Regex("^(?:отмени|останови|выключи|сбрось|удали|убери) (?:мой |этот |все )?таймеры?$").matches(t) -> Step("clock", "cancel_timer")
            Regex("^(?:покажи |открой )?(?:мои )?таймеры?$").matches(t) -> Step("clock", "timers")
            Regex("^(?:покажи |открой )?(?:мои )?будильники?$|^(?:отмени|выключи|убери|удали) (?:мой |этот |все )?будильники?$").matches(t) -> Step("clock", "alarms")
            Regex("^(?:недавние(?: приложения)?|последние приложения|покажи недавние)$").matches(t) -> Step("screen", "recents")
            Regex("^(?:шторка|открой шторку|опусти шторку|покажи уведомления)$").matches(t) -> Step("screen", "notifications")
            Regex("^(?:прочитай уведомления|прочитай мои уведомления|что в уведомлениях|что нового|что там пришло|есть уведомления|какие уведомления)$").matches(t) -> Step("read_notifs", "")
            Regex("^(?:очисти уведомления|убери уведомления|смахни уведомления|удали уведомления)$").matches(t) -> Step("clear_notifs", "")
            Regex("^(?:прочитай заметки|прочитай мои заметки|мои заметки|что в заметках|что я записал|что я записала)$").matches(t) -> Step("read_notes", "")
            Regex("^(?:открой|запусти|включи) (?:приложение )?([\\p{L}0-9 ]{2,30})$").find(t)?.let { m ->
                val n = m.groupValues[1]
                if (n.split(' ').size <= 3 && !APP_BLOCK.containsMatchIn(n)) return Step("open_app", n) else null } != null -> null
            Regex("заряд|батаре|аккумулятор").containsMatchIn(t) && t.split(' ').size <= 5 &&
                !Regex("включи|выключи|открой|настройк|режим|эконом|поставь|зарядк|сбереж").containsMatchIn(t) -> Step("battery", "")
            else -> null
        }
    }

    private val WHOLE = setOf("clip_set", "reply", "cal_add", "shop")
    private val FREE_TEXT = setOf("sms", "note", "type", "say", "web_search", "browser_search", "recon", "msg", "mem_put")

    /**
     * Splits "открой ютуб и сделай громче" into parts. A free-text action keeps the rest of the phrase as it was said
     * ("напиши Саше: привет и как дела"), unless the part is an instant command ("скажи время и включи фонарик").
     * A tail that is neither a command nor hints at one («…и молоко») stays glued to a part the model will read anyway.
     */
    fun split(text: String): List<String> {
        // «скопируй привет и пока», «ответь ей: да, буду», «добавь встречу с Петей и Машей завтра в 15»: one free-text command
        rule(text)?.let { if (it.a in WHOLE) return listOf(text.trim()) }
        val out = mutableListOf<IntRange>()
        var pos = 0
        val cuts = SPLIT.findAll(text).toList()
        for (k in 0..cuts.size) {
            val m = cuts.getOrNull(k)
            val end = m?.range?.first ?: text.length
            val p = text.substring(pos, end).trim()
            if (p.isNotEmpty()) {
                val from = pos + text.substring(pos, end).indexOf(p)
                val rest = if (m != null) text.substring(m.range.last + 1).trim() else ""
                val r = rule(p)
                val whole = from until text.length
                if (rest.isNotEmpty() && (r?.a == "remind" || (r?.a == "ask" && norm(p).startsWith("напомн")))) { out.add(whole); break }
                if (rest.isNotEmpty() && hinted(p).any { it in FREE_TEXT } && (r == null || r.a in FREE_TEXT) && !(r?.a == "say" && calc(p) != null)) {
                    out.add(whole); break
                }
                out.add(from until from + p.length)
            }
            pos = m?.let { it.range.last + 1 } ?: text.length
        }
        // glue a hint-less, rule-less tail to a rule-less part before it: the model gets the whole thought, not two halves
        val merged = mutableListOf<IntRange>()
        for (rg in out) {
            val prev = merged.lastOrNull()
            val cur = text.substring(rg.first, rg.last + 1)
            if (prev != null) {
                val pv = text.substring(prev.first, prev.last + 1)
                if (rule(cur) == null && match(cur) == null && hinted(cur).isEmpty() && rule(pv) == null && match(pv) == null) {
                    merged[merged.size - 1] = prev.first..rg.last; continue
                }
            }
            merged.add(rg)
        }
        return merged.map { text.substring(it.first, it.last + 1).trim() }.filter { it.isNotEmpty() }.take(6)
    }

    /** The whole decision for one phrase. llm(prompt, grammar) returns the model's raw JSON or throws. */
    fun think(raw: String, llm: (String, String) -> String): Plan {
        val text = clean(raw)
        if (text.isEmpty()) return Plan(emptyList(), "Слушаю.")
        deleteTarget(text)?.let { name ->
            val nb = norm(name).split(' ').toSet()
            val c = store.all().firstOrNull { norm(it.name) == norm(name) || norm(it.name).split(' ').toSet() == nb }
                ?: return Plan(emptyList(), "Команды «$name» нет.")
            store.remove(c.name)
            return Plan(emptyList(), "Команда «${c.name}» удалена.")
        }
        if (isCreate(text)) return runCatching { parseCreate(llm(promptCreate(text), grammarCreate(text))) }
            .getOrElse { if (it is IllegalStateException) throw it else Plan(emptyList(), "Не понял, из каких действий собрать команду.") }
        // «доброе утро» / «спокойной ночи»: the summary, unless the user changed that built-in command to their own steps
        if (routines) routine(text)?.let { r -> val m = match(text); if (m == null || builtinUnchanged(m)) return Plan(listOf(Step("routine", r)), "") }
        match(text)?.let { return Plan(listOf(Step("run", it.name)), "", matched = it.name) }

        // one small decision per part: a 0.5b model gets single steps right far more often than whole chains
        val steps = mutableListOf<Step>()
        val says = mutableListOf<String>()
        val src = mutableListOf<String>()
        for (part in split(text)) {
            match(part)?.let { steps.add(Step("run", it.name)); src.add("cmd:" + it.name); continue }
            rule(part)?.let { steps.add(it); src.add("rule:" + it.a); continue }
            // a broken or cut-off JSON from the model is "not understood", not a crash
            val p = runCatching { parseDo(llm(promptDo(part), grammarDo(part, 1))) }
                .getOrElse { if (it is IllegalStateException) throw it else Plan(emptyList(), "") }
            // junk from a small model (JSON bits, a word on repeat) is dropped, not read aloud
            steps.addAll(p.steps.filter { it.a != "say" || sane(it.v).isNotEmpty() })
            src.add("model:" + p.steps.joinToString(",") { it.a }.ifEmpty { "say" })
            sane(p.say).takeIf { it.isNotEmpty() }?.let { says.add(it) }
        }
        val say = if (steps.isEmpty() || says.size <= 1) says.joinToString(" ") else ""
        return Plan(steps, say, src = src)
    }
}
