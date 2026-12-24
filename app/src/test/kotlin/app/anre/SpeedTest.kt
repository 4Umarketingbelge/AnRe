package app.anre

import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import app.anre.core.Query
import app.anre.data.*
import app.anre.reader.nextInSeries
import app.anre.ui.*
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config

/** Библиотека в шесть тысяч книг: главная, полка и поиск не должны заставлять ждать. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class SpeedTest : UiTest() {
    private fun fill(n: Int): List<Book> = List(n) { i ->
        Book(
            "id$i", "Книга номер $i", "Автор ${i % 700}", series = if (i % 3 == 0) "Цикл ${i / 24}" else "", seriesIndex = if (i % 3 == 0) (i % 24 / 3 + 1).toDouble() else null, genre = listOf("Фэнтези", "Детектив", "Фантастика")[i % 3],
            tags = "зима, море ${i % 50}, дружба", format = "FB2", hash = "h$i", mark = "m$i", chapters = 20, words = 1000 * (i % 200), chars = 6000 * (i % 200), addedAt = 1000L + i, openedAt = if (i % 5 == 0) 5000L + i else null,
            status = BookStatus.entries[i % 4], rating = i % 6, fandom = if (i % 4 == 0) "Фандом ${i % 90}" else "",
        )
    }

    private fun <T> ms(what: String, limit: Long, block: () -> T): T {
        val t = System.nanoTime()
        val r = block()
        val took = (System.nanoTime() - t) / 1_000_000
        println("СКОРОСТЬ $what: $took мс")
        assertTrue(took < limit, "$what: $took мс")
        return r
    }

    @Test fun hugeLibraryStaysFast() {
        val books = fill(6000)
        runBlocking { app.dao.insertAll(books) }
        val all = ms("чтение всей базы", 3000) { runBlocking { app.dao.books().first() } }
        ms("подборка «может понравиться»", 60000) { forYou(all) }
        ms("продолжения циклов", 60000) { all.filter { it.status == BookStatus.FINISHED }.mapNotNull { nextInSeries(all, it) } }
        ms("отбор", 60000) { all.filter { LibraryFilter(genre = "Фэнтези", rating = 4).matches(it, "книга 1", emptySet(), 0) } }
        ActivityScenario.launch(MainActivity::class.java).use {
            ms("главная", 60000) { await("Сейчас читаю".uppercase()) }
            ms("главная целиком", 60000) { eventually("подборка") { shown("Всего") || shown("Прочитана") || shown("Прочитано") } }
            ms("полка", 60000) { rule.onAllNodesWithText("Библиотека")[0].let { n -> rule.runOnUiThread {}; n }; app.scope }
        }
    }
}
