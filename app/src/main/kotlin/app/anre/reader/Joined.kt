package app.anre.reader

import app.anre.AnreApp
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import kotlinx.coroutines.flow.first

/** Меньше этого — том только открыли, а не читают. */
private const val BARELY = 0.01f
/** Больше этого — том дочитан: на последней странице прогресс до ста процентов не доходит. */
private const val AT_END = 0.95f
private val CLOSED = setOf(BookStatus.FINISHED, BookStatus.DROPPED)

/** Где читатель сейчас: книга или, если цикл читают как одну книгу, том вместе с остальными томами. */
class ReadingPlace(val book: Book, val volumes: List<Book> = listOf(book)) {
    val joined get() = volumes.size > 1
    val number get() = volumes.indexOfFirst { it.id == book.id } + 1
    private val before get() = volumes.take(number - 1)

    /** Доля всего цикла, как в самой читалке: том, который читают, и всё, что стоит перед ним. */
    val progress: Float get() {
        val total = volumes.sumOf { it.chars.toLong() }
        return if (!joined || total == 0L) book.progress else ((before.sumOf { it.chars.toLong() } + book.progress.toDouble() * book.chars) / total).toFloat().coerceIn(0f, 1f)
    }
    val wordsLeft get() = book.wordsLeft + volumes.drop(number).sumOf { it.words }
}

/**
 * Место в цикле, который читают как одну книгу. [latest] — том, открытый последним; null — цикл дочитан или брошен.
 * Второй том могли открыть раньше, чем включили общее чтение: пока первый не дочитан, читают его.
 */
fun joinedPlace(all: List<Book>, latest: Book): ReadingPlace? {
    if (latest.status == BookStatus.DROPPED) return null
    val volumes = joinedVolumes(all, latest)
    val at = volumes.indexOfFirst { it.id == latest.id }
    val book = if (latest.status != BookStatus.FINISHED) {
        if (latest.progress >= BARELY) latest else volumes.take(at).takeLastWhile { it.status !in CLOSED }.firstOrNull() ?: latest
    } else {
        val next = volumes.drop(at + 1).firstOrNull { it.status !in CLOSED }
        // Дочитанный том открыли снова и до конца не дошли: значит, вернулись к нему.
        val again = latest.progress < AT_END && (latest.openedAt ?: 0) > (latest.finishedAt ?: 0)
        if (again && (next == null || next.progress < BARELY)) latest else next ?: return null
    }
    return ReadingPlace(book, volumes)
}

/** Сколько последних книг листается на главной и предлагается прямо из чтения. */
const val RECENT_PLACES = 5

/** Что показать на главной под «Сейчас читаю»: последние недочитанные, цикл подряд — одним местом. [books] — от недавно открытых к давним. */
fun readingNow(books: List<Book>, s: AppSettings, limit: Int): List<ReadingPlace> {
    val seen = HashSet<String>()
    return books.asSequence().filter { it.openedAt != null }
        .mapNotNull { b ->
            if (!s.joins(b)) ReadingPlace(b).takeIf { b.status !in CLOSED }
            else if (seen.add(b.series.trim().lowercase())) joinedPlace(books, b) else null
        }
        .take(limit).toList()
}

/** Недавние книги; цикл, который читают подряд, занимает одно место, а не по месту на каждый том. */
fun recentBooks(books: List<Book>, s: AppSettings, limit: Int): List<Book> {
    val seen = HashSet<String>()
    return books.asSequence().filter { it.openedAt != null }
        .mapNotNull { b -> if (!s.joins(b)) b else if (seen.add(b.series.trim().lowercase())) joinedPlace(books, b)?.book ?: b else null }
        .take(limit).toList()
}

/** Книга для кнопки «Продолжить» вне приложения: виджет и ярлык ведут туда же, куда главная. */
suspend fun AnreApp.continued(): Book? {
    val last = dao.lastOpened() ?: return null
    return if (settings.data.first().joins(last)) joinedPlace(dao.allBooks(), last)?.book ?: last else last
}
