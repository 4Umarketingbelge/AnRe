package app.anre.core

/** Пропуски в циклах и поиск недостающего тома среди записей каталога. */
object Volumes {
    /** Номера томов, которых нет: от первого до последнего имеющегося. Том 2,5 вторым не считается. */
    fun missing(have: List<Double?>): List<Int> {
        val known = have.filterNotNull().filter { it > 0 }
        val last = known.maxOrNull()?.toInt() ?: return emptyList()
        val whole = known.filter { it % 1.0 == 0.0 }.map { it.toInt() }.toSet()
        val gaps = (1..last).filter { it !in whole }
        // Номером бывает год или номер журнала: тогда «пропусков» сотни, и смысла в них нет.
        return if (gaps.size > MAX_GAPS) emptyList() else gaps
    }

    /** Насколько запись каталога похожа на нужный том. Меньше [ENOUGH] — это другая книга. [within] — запись лежит в разделе самого цикла. */
    fun score(e: FeedEntry, series: String, author: String, volume: Int?, within: Boolean = false): Int {
        val title = fold(e.title)
        val all = title + " \n " + fold(e.summary)
        val name = fold(series)
        var n = 0
        val named = within || name.isNotEmpty() && name in all
        if (named) n += 4
        val last = fold(author).split(' ').filter { it.length > 2 }
        if (last.isNotEmpty() && last.any { it in fold(e.author) }) n += 3 else if (e.author.isNotBlank() && last.isNotEmpty()) n -= 3
        if (volume != null) {
            val numbers = number(all, name) + if (within) LOOSE.findAll(title).map { it.groupValues.drop(1).first { g -> g.isNotEmpty() }.toInt() } else emptySequence()
            if (volume in numbers) n += 4 else if (numbers.isNotEmpty() && named) n -= 3
        }
        return n
    }

    /** Номера, стоящие рядом с названием цикла или словом «том»: «Маяки #3», «Маяки-3», «Книга третья» цифрой, «(Маяки — 3)». */
    private fun number(text: String, series: String): Set<Int> {
        val out = HashSet<Int>()
        if (series.isNotEmpty()) Regex(Regex.escape(series) + """[\s\-–—:.,#№\[(]*(?:(?:том|книга|кн|часть|vol(?:ume)?|book|part)\.?\s*)?#?№?\s*(\d{1,3})(?!\d)""").findAll(text).forEach { out += it.groupValues[1].toInt() }
        Regex("""(?:том|книга|кн\.|часть|vol\.?|volume|book|part|№|#)\s*(\d{1,3})(?!\d)""").findAll(text).forEach { out += it.groupValues[1].toInt() }
        return out
    }

    private fun fold(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ").trim()

    /** Внутри раздела цикла номером бывает и простая цифра в начале или в скобках в конце: «3. Свет маяка», «Свет маяка [3]». */
    private val LOOSE = Regex("""^(\d{1,3})[.):\s]|[(\[](\d{1,3})[)\]]$""")

    /** Стоит ли заходить в раздел каталога в поисках тома: чем больше, тем раньше. 0 — не стоит. */
    fun worth(title: String, series: String, author: String): Int {
        val t = fold(title)
        val names = fold(author).split(' ', ',').filter { it.length > 2 }
        val name = fold(series)
        return when {
            name.isNotEmpty() && name in t -> 90
            names.isNotEmpty() && names.all { it in t } -> 70
            names.any { it in t } -> 55
            listOf("сери", "цикл", "series", "sequence").any { it in t } -> 50
            listOf("книг", "произведени", "book", "title").any { it in t } -> 40
            listOf("автор", "author").any { it in t } -> 35
            else -> 0
        }
    }

    const val ENOUGH = 3
    /** Совпали цикл, автор и номер: искать дальше незачем. */
    const val SURE = 11
    private const val MAX_GAPS = 60
}

/** Цитата дня: весь день одна и та же, а назавтра другая. */
object DayQuote {
    /** [turn] — просьба показать другую. Пометки последних суток ещё свежи в памяти, поэтому они ждут. */
    fun <T> pick(list: List<T>, day: Long, turn: Int = 0, now: Long, key: (T) -> String, created: (T) -> Long): T? {
        val old = list.filter { now - created(it) > 86_400_000L }.ifEmpty { list }
        if (old.isEmpty()) return null
        // Порядок зависит от дня, а не от места в списке: новая пометка не меняет сегодняшнюю цитату.
        return old.sortedBy { mix(key(it).hashCode() * 31L + day) }[turn.mod(old.size)]
    }
    private fun mix(x: Long): Long { var z = x * -0x61c8864680b583ebL; z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L; return z xor (z ushr 27) }
}

/** Повторение слов: через день, через три дня и через неделю. Ошибка возвращает слово в начало. */
object Training {
    val STEPS = listOf(1, 3, 7)
    /** Слово выучено: больше не спрашиваем. */
    val DONE = STEPS.size + 1
    private const val DAY = 86_400_000L

    /** Новое слово впервые спросят на следующий день. [step] 0 — ещё не повторяли. */
    fun due(step: Int, due: Long, created: Long, now: Long): Boolean = step < DONE && now >= if (step == 0) created + DAY / 2 else due

    /** Новая ступень и время следующего повторения. */
    fun answer(step: Int, knew: Boolean, now: Long): Pair<Int, Long> {
        if (!knew) return 1 to now + STEPS[0] * DAY / 2
        val next = maxOf(step, 1) + 1
        return if (next > STEPS.size) DONE to 0L else next to now + STEPS[next - 1] * DAY
    }

    /** Предложение, в котором встретилось слово: по нему вспоминают быстрее. */
    fun context(text: String, start: Int, end: Int): Pair<String, IntRange>? {
        if (start < 0 || end > text.length || start >= end) return null
        val s = sentences(text).firstOrNull { start in it } ?: return null
        val from = if (start - s.first > 160) text.indexOf(' ', start - 150).let { if (it in 0 until start) it + 1 else start } else s.first
        val to = if (s.last + 1 - end > 160) text.lastIndexOf(' ', end + 150).let { if (it > end) it else end } else maxOf(s.last + 1, end)
        val lead = if (from > s.first) "…" else ""
        return (lead + text.substring(from, to) + if (to < s.last + 1) "…" else "") to (start - from + lead.length until end - from + lead.length)
    }
}
