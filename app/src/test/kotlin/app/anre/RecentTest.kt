package app.anre

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.TurnStyle
import app.anre.reader.RECENT_PLACES
import app.anre.reader.readingNow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Последние книги: прокрутка на главной и переход прямо из чтения. */
class RecentTest : UiTest() {
    private fun opened(b: Book, ago: Long, status: BookStatus = BookStatus.READING) = runBlocking { app.dao.update(current(b).copy(openedAt = System.currentTimeMillis() - ago * 60_000, status = status)) }

    /** Роман, текстовый файл и ещё одна книга: от недавней к давней. */
    private fun three(): List<Book> {
        settings { it.copy(turn = TurnStyle.NONE) }
        val novel = importBook(fb2("Свет маяка над очень длинным берегом", chapters = 3))
        val note = importBook("Список дел на неделю.\n\nВторая строка заметки.", "Заметка.txt")
        val old = importBook(fb2("Письма с мыса", chapters = 2), "old.fb2")
        opened(novel, 1); opened(note, 2); opened(old, 3)
        return listOf(novel, note, old)
    }

    /** Где по горизонтали середина карточки с этим названием: на экране, если книга показана. */
    private fun onScreen(title: String): Boolean {
        val width = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().size.width
        return rule.onAllNodesWithText(title).fetchSemanticsNodes().any { it.positionInRoot.y < 1000 && it.boundsInRoot.width > 0 && it.positionInRoot.x in 0f..width * 0.6f }
    }

    private fun swipeLeft(title: String) {
        val y = rule.onAllNodesWithText(title).onFirst().fetchSemanticsNode().positionInRoot.y
        rule.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(width * 0.8f, y), Offset(width * 0.2f, y), 200) }
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle()
    }

    @Test fun homeTurnsThroughRecentBooks() {
        val (novel, note, _) = three()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Всего"); await(note.title); rule.waitForIdle()
            assertTrue(onScreen(novel.title) && !onScreen(note.title), "первой стоит последняя открытая"); shot("60-recent-first")
            swipeLeft(novel.title)
            assertTrue(onScreen(note.title) && !onScreen(novel.title), "следом текстовый файл"); shot("61-recent-text")
            rule.onAllNodes(hasText(note.title) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            await("Вторая строка заметки")
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            await("Всего")
            eventually("файл встал первым и показан") { onScreen(note.title) && !onScreen(novel.title) }
            swipeLeft(note.title)
            assertTrue(onScreen(novel.title), "за ним книга, которую читали до него")
        }
    }

    @Test fun anotherBookOpensFromTheReader() {
        val (novel, note, old) = three()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, novel.id)).use {
            await("Абзац 1.1.")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            await(novel.title); shot("62-reader-title")
            rule.onAllNodesWithText(novel.title).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            await("Последние книги"); await(old.title); await(note.title)
            rule.mainClock.advanceTimeBy(1000); shot("63-switch")
            assertTrue(!shown(novel.title), "открытой книги в списке нет")
            rule.onAllNodesWithText(note.title).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            await("Вторая строка заметки")
        }
    }

    @Test fun onlyUnfinishedAndNoMoreThanFive() = runBlocking<Unit> {
        val s = app.settings.data.first()
        val b = importBook()
        val all = (1..9).map { n -> b.copy(id = "b$n", series = "", openedAt = if (n == 3) null else 100L - n, status = when (n) { 1 -> BookStatus.FINISHED; 5 -> BookStatus.DROPPED; else -> BookStatus.READING }) }
        assertEquals(listOf("b2", "b4", "b6", "b7", "b8"), readingNow(all, s, RECENT_PLACES).map { it.book.id })
    }
}
