package app.anre

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.core.app.ActivityScenario
import app.anre.core.Anchor
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.ReadMode
import app.anre.data.TurnStyle
import app.anre.reader.ReaderModel
import app.anre.reader.savePosition
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import android.os.Looper
import java.time.Duration
import org.robolectric.Shadows.shadowOf

/** Цикл одной книгой, «В прошлом томе» и карта книги. */
class SeriesTest : UiTest() {
    private fun volumes(joined: Boolean): List<Book> {
        val v = listOf("Первый огонь" to 1, "Второй огонь" to 2, "Третий огонь" to 3).map { (t, n) ->
            importBook(fb2(t, chapters = 2 + n, paragraphs = 8, number = n) { c, p, s -> if (p == 3) "Том $n, глава $c. Рядом стоял Эйрик, и Эйрик молчал." else s }, "v$n.fb2")
        }
        settings { it.copy(turn = TurnStyle.NONE).join("северные маяки ", joined) }
        return v
    }

    /** Отложенное сохранение позиции ждёт часов телефона, а в проверке они стоят. */
    private fun pass(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); Thread.sleep(200); rule.waitForIdle() }
    private fun tap(x: Float, y: Float) { rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * x, height * y)); up() }; rule.mainClock.advanceTimeBy(700); rule.waitForIdle() }

    /** С последней страницы тома читатель попадает на первую страницу следующего; у каждого тома остаются своя позиция и свой статус. */
    @Test fun volumesFollowEachOther() = passes(ReadMode.PAGES)
    @Test fun volumesFollowEachOtherWhenScrolling() = passes(ReadMode.SCROLL)

    private fun passes(mode: ReadMode) {
        val (a, b, c) = volumes(true)
        settings { it.copy(mode = mode) }
        runBlocking { app.savePosition(a, 2, 7, 0, null) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, a.id)).use {
            await("Абзац 3.")
            var n = 0
            while (!(current(b).openedAt != null && current(a).status == BookStatus.FINISHED)) {
                assertTrue(n++ < 12, "второй том так и не начался")
                tap(0.9f, 0.85f)
                pass(700)
            }
            eventually("второй том отмечен как начатый") { current(b).status == BookStatus.READING }
            assertTrue(current(b).chapter in 0..1, "позиция хранится по главам самого тома")
            assertEquals(2, current(a).chapter)
            assertEquals(BookStatus.NEW, current(c).status)
            // Меню говорит, какой том открыт, а оглавление общее.
            if (mode == ReadMode.PAGES) {
                tap(0.5f, 0.45f)
                awaitButton("Оглавление")
                await("Второй огонь")
                rule.onNodeWithContentDescription("Оглавление").performClick()
                await("Третий огонь"); shot("40-joined-contents")
            }
        }
        // Тот же цикл, открытый со второго тома, стоит на том же месте.
        val m = runBlocking { assertNotNull(ReaderModel.open(app, b.id)) }
        assertEquals(listOf(a.id, b.id, c.id), m.volumes.map { it.book.id })
        assertEquals(3 + current(b).chapter, m.position.chapter)
        assertEquals(12, m.index.chapters.size)
    }

    /** Заметка во втором томе принадлежит второму тому и на экране стоит на своём месте. */
    @Test fun notesStayWithTheirVolume() = runBlocking<Unit> {
        val (a, b) = volumes(true)
        app.dao.save(Note("n", b.id, NoteKind.HIGHLIGHT, 1, 1, 3, 0, 5, "Том 2", createdAt = 1))
        val m = assertNotNull(ReaderModel.open(app, a.id))
        val shown = m.shown(app.dao.allNotes()).single()
        assertEquals(3 + 1, shown.chapter)
        assertEquals(1, m.stored(shown).chapter)
        m.go(Anchor(4, 2, 0))
        m.save()
        m.bookmark(emptyList())
        rule.waitUntil(5_000) { runBlocking { app.dao.allNotes().size == 2 } }
        val mark = app.dao.allNotes().first { it.kind == NoteKind.BOOKMARK }
        assertEquals(b.id to 1, mark.bookId to mark.chapter)
        assertEquals(1 to 2, current(b).let { it.chapter to it.block })
        assertEquals(null, current(a).openedAt, "первый том не открывали")
    }

    /** Пока режим не включён, том остаётся отдельной книгой. */
    @Test fun volumesStaySeparateByDefault() = runBlocking<Unit> {
        val (a) = volumes(false)
        assertEquals(1, assertNotNull(ReaderModel.open(app, a.id)).volumes.size)
    }

    /** Новый том напоминает, чем кончился прошлый и кто в нём был. */
    @Test fun newVolumeRemindsOfThePrevious() {
        val (a, b) = volumes(false)
        runBlocking { app.library.setStatus(a.id, BookStatus.FINISHED) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("В прошлом томе")
            await("Эйрик")
            await("Абзац 3.8.")
            shot("41-before")
            rule.onNodeWithText("Начать читать").performClick()
            rule.waitUntil(10_000) { !shown("В прошлом томе") }
        }
        eventually("том открыт") { current(b).openedAt != null }
        // Второй раз не напоминаем сами, но из меню напоминание доступно.
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Глава 1")
            assertTrue(!shown("В прошлом томе"))
            tap(0.5f, 0.45f)
            awaitButton("Ещё")
            rule.onNodeWithContentDescription("Ещё").performClick()
            await("В прошлом томе")
        }
    }

    /** Карта показывает героя только там, где уже читали, и переносит по касанию. */
    @Test fun mapLeadsToTheChapter() {
        val b = importBook(fb2(chapters = 6, paragraphs = 20) { c, p, s -> if (p % 5 == 0) "Глава $c. Тут снова был Эйрик, и Эйрик молчал." else s })
        settings { it.copy(turn = TurnStyle.NONE) }
        runBlocking {
            app.savePosition(b, 3, 6, 0, app.files.chapter(app.files.content(b.id), 3))
            app.dao.save(Note("n", b.id, NoteKind.HIGHLIGHT, 2, 1, 7, 0, 5, "Абзац", createdAt = 1))
        }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 4.6.")
            tap(0.5f, 0.45f)
            awaitButton("Оглавление")
            rule.onNodeWithContentDescription("Оглавление").performClick()
            await("Карта")
            rule.onNodeWithText("Карта").performClick()
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Эйрик").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Эйрик").performClick()
            await("×8"); shot("42-map")
            // В четвёртой главе прочитан один абзац из четырёх, дальше героя карта не выдаёт.
            assertEquals(3, rule.onAllNodesWithText("×8").fetchSemanticsNodes().size)
            rule.onNodeWithContentDescription("Глава 2").performTouchInput { click(Offset(1f, height / 2f)) }
            eventually("вторая глава") { current(b).chapter == 1 }
        }
    }
}
