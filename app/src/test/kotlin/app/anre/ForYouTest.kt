package app.anre

import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.HomeBlock
import app.anre.data.SettingsSerializer
import app.anre.ui.forYou
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** «Вам может понравиться»: подборка только из своих книг. */
class ForYouTest : UiTest() {
    private fun put(b: Book, change: (Book) -> Book): Book = runBlocking { app.library.edit(b.id, change); app.dao.book(b.id)!! }
    private fun book(n: Int, title: String, series: String = "", index: Double? = null, change: (Book) -> Book) =
        put(importBook(fb2(title, "Автор $n", chapters = 1, number = n) { _, p, _ -> "$title, абзац $p." }, "$n.fb2")) { change(it).copy(series = series, seriesIndex = index) }

    @Test fun suggestsUnreadBooksLikeTheLovedOne() {
        val loved = book(1, "Любимая") { it.copy(pairing = "Анна/Марк", fandom = "Маяк", rating = 5, status = BookStatus.FINISHED) }
        val same = book(2, "Та же пара") { it.copy(pairing = "Анна/Марк", fandom = "Маяк") }
        val third = book(3, "Третий том", "Берег", 3.0) { it.copy(pairing = "Анна/Марк", fandom = "Маяк") }
        val bad = book(4, "Плохая") { it.copy(pairing = "Лев/Ира", fandom = "Степь", rating = 1, status = BookStatus.FINISHED) }
        val badToo = book(5, "Как плохая") { it.copy(pairing = "Лев/Ира", fandom = "Степь") }
        val got = forYou(listOf(loved, same, third, bad, badToo))
        assertEquals(listOf(same.id), got.map { it.first.id }, "ни прочитанных, ни третьего тома раньше первого, ни похожего на нелюбимое")
        assertEquals("Любимая", got.single().second.because)
        assertEquals(emptyList(), forYou(listOf(same, third)), "пока ничего не оценено, подсказывать нечего")

        ActivityScenario.launch(MainActivity::class.java).use {
            seek("Вам может понравиться")
            seek("как в «Любимая»")
            shot("67-for-you")
            rule.onAllNodesWithText("Та же пара", substring = true).onFirst().performClick()
            await("Читать")
        }
    }

    /** У кого порядок главной сохранён прежней версией, тот увидит новый раздел, а своё расположение не потеряет. */
    @Test fun newSectionJoinsTheOrderChosenBefore() = runBlocking<Unit> {
        val old = AppSettings(home = listOf(HomeBlock.STATS, HomeBlock.RECENT))
        assertEquals(HomeBlock.entries.toSet(), old.homeBlocks.toSet())
        assertEquals(HomeBlock.entries.size, old.homeBlocks.size)
        assertTrue(old.homeBlocks.indexOf(HomeBlock.STATS) < old.homeBlocks.indexOf(HomeBlock.RECENT))
        assertEquals(AppSettings().homeBlocks.toSet(), SettingsSerializer.readFrom("{}".byteInputStream()).homeBlocks.toSet())
    }
}
