package app.anre

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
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
import app.anre.reader.continued
import app.anre.reader.joinedPlace
import app.anre.reader.readingNow
import app.anre.reader.recentBooks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import android.os.Looper
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.anre.data.PageTheme
import app.anre.data.Typography
import app.anre.reader.ScrollView
import app.anre.reader.Typesetter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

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

    /** Вернулись с первой страницы второго тома на последнюю первого: первый снова читается, и главная показывает его. */
    @Test fun turningBackReopensTheVolume() {
        val (a, b) = volumes(true)
        val model = runBlocking { app.savePosition(a, 2, 7, 0, null); assertNotNull(ReaderModel.open(app, a.id)) }
        model.moved(Anchor(3))
        eventually("первый том прочитан") { current(a).status == BookStatus.FINISHED && current(b).status == BookStatus.READING }
        model.moved(Anchor(2, 7, 0))
        eventually("первый том снова читается") { current(a).let { it.status == BookStatus.READING && it.timesRead == 0 && it.finishedAt == null } }
        runBlocking { model.save() }
        assertEquals(a.id, runBlocking { app.continued() }?.id)
        // Дальше он снова отмечается прочитанным, и ровно один раз.
        model.moved(Anchor(3))
        eventually("первый том опять прочитан") { current(a).let { it.status == BookStatus.FINISHED && it.timesRead == 1 } }
        runBlocking { model.save() }
        assertEquals(b.id, runBlocking { app.continued() }?.id)
    }

    /** Цикл объединили из второго тома: на главной первый, пока он не дочитан, и весь цикл занимает одно место. */
    @Test fun homeShowsTheJoinedBook() {
        val (a, b) = volumes(true)
        runBlocking {
            app.savePosition(a, 1, 4, 0, null)
            app.library.setStatus(a.id, BookStatus.READING)
            app.savePosition(b, 0, 0, 0, null)
            app.library.setStatus(b.id, BookStatus.READING)
            assertEquals(a.id, app.continued()?.id, "виджет ведёт туда же")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            // Сначала видна только начатая книга, остальная библиотека подгружается следом.
            await("Всего"); await("Северные маяки · часть 1 из 3"); shot("43-joined-home")
            rule.onNodeWithText("Продолжить чтение").performSemanticsAction(SemanticsActions.OnClick)
            await("Абзац 2.")
        }
    }

    @Test fun placeInTheJoinedBook() = runBlocking<Unit> {
        val (a, b, c) = volumes(true)
        val s = app.settings.data.first()
        fun at(x: Book, p: Float, opened: Long?, status: BookStatus = BookStatus.READING, finished: Long? = null) = x.copy(progress = p, openedAt = opened, status = status, finishedAt = finished, chars = 1000, words = 200)
        fun now(vararg l: Book, settings: app.anre.data.AppSettings = s) = l.sortedByDescending { it.openedAt ?: 0 }.let { readingNow(it, settings, 1).firstOrNull() }
        val done = BookStatus.FINISHED
        val new = BookStatus.NEW
        assertEquals(a.id, now(at(a, 0.4f, 1), at(b, 0f, 2), at(c, 0f, null, new))?.book?.id, "второй том только открыли")
        assertEquals(b.id, now(at(a, 0.4f, 1), at(b, 0.2f, 2), at(c, 0f, null, new))?.book?.id, "второй том уже читают")
        assertEquals(b.id, now(at(a, 0.99f, 1, done, 2), at(b, 0f, 3), at(c, 0f, null, new))?.book?.id, "первый дочитан")
        assertEquals(b.id, now(at(a, 0.99f, 1, done, 2), at(b, 0f, null, new), at(c, 0f, null, new))?.book?.id, "дальше следующий том")
        assertEquals(a.id, now(at(a, 0.3f, 5, done, 2), at(b, 0f, 3), at(c, 0f, null, new))?.book?.id, "прочитанный том открыли снова")
        assertEquals(b.id, now(at(a, 0.3f, 5, done, 2), at(b, 0.5f, 3), at(c, 0f, null, new))?.book?.id, "в прочитанный том только заглянули")
        assertEquals(null, now(at(a, 0.99f, 1, done, 2), at(b, 0.99f, 3, done, 4), at(c, 0.99f, 5, done, 6)), "цикл дочитан")
        assertEquals(null, now(at(a, 0.4f, 1), at(b, 0.1f, 2, BookStatus.DROPPED), at(c, 0f, null, new)), "цикл брошен")
        assertEquals(b.id, now(at(a, 0.4f, 1), at(b, 0f, 2), at(c, 0f, null, new), settings = s.join("Северные маяки", false))?.book?.id, "без объединения тома сами по себе")
        val place = assertNotNull(joinedPlace(listOf(at(a, 0.99f, 1, done, 2), at(b, 0.5f, 3), at(c, 0f, null, new)), at(b, 0.5f, 3)))
        assertEquals(0.5f, place.progress, 0.001f)
        assertEquals(300, place.wordsLeft)
        assertEquals(2 to 3, place.number to place.volumes.size)
        assertEquals(listOf(a.id), recentBooks(listOf(at(b, 0f, 2), at(a, 0.4f, 1), at(c, 0f, null, new)), s, 12).map { it.id })
    }

    /** Короткие главы подгружаются и выгружаются на ходу по несколько за раз: место при этом не прыгает. */
    @Test fun shortChaptersScrollWithoutJumps() {
        val b = importBook(fb2("Короткие главы", chapters = 60, paragraphs = 9) { c, p, s -> if (p <= 1 + c * 5 % 9) s.take(40) else null }, "short.fb2")
        settings { it.copy(mode = ReadMode.SCROLL, turn = TurnStyle.NONE) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Глава 1")
            fun go(x: Float, done: (Int) -> Boolean, fits: (Int, Int) -> Boolean) {
                var before = current(b).chapter
                var n = 0
                while (!done(before)) {
                    assertTrue(n++ < 60, "застряли на главе $before")
                    tap(x, 0.85f); pass(700)
                    val now = current(b).chapter
                    assertTrue(fits(before, now), "место прыгнуло с главы $before на $now")
                    before = now
                }
            }
            go(0.9f, { it >= 56 }) { was, now -> now in was..was + 9 }
            go(0.1f, { it == 0 }) { was, now -> now in was - 9..was }
        }
    }

    /** Главы подгружаются дважды, пока экран ещё не перерисован: список на экране старый, а номера строк уже новые. */
    @Test fun loadingAheadOfTheScreenKeepsThePlace() {
        val b = importBook(fb2("Короткие главы", chapters = 40, paragraphs = 9), "short.fb2")
        val model = runBlocking { app.savePosition(b, 10, 0, 0, null); assertNotNull(ReaderModel.open(app, b.id)) }
        val density = Density(2f)
        val set = Typesetter(TextMeasurer(createFontFamilyResolver(app), density, LayoutDirection.Ltr, 0), density, app.files.fonts, Typography(), PageTheme.BUILT_IN[0], "ru", 700, 1400) { null }
        val view = ScrollView(model, CoroutineScope(Dispatchers.Unconfined))
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { a ->
                a.setContent {
                    LaunchedEffect(Unit) { view.layout(set) }
                    LazyColumn(Modifier.fillMaxSize(), view.list) { items(view.blocks, key = { it.key }) { Box(Modifier.fillMaxWidth().height(60.dp)) } }
                }
            }
            eventually("страница готова") { rule.waitForIdle(); !view.settling && view.list.layoutInfo.visibleItemsInfo.isNotEmpty() }
            for (toEnd in listOf(true, false)) repeat(15) {
                rule.runOnIdle { view.list.requestScrollToItem(if (toEnd) view.blocks.size - 13 else 2) }
                rule.waitForIdle()
                rule.runOnIdle {
                    val place = view.blocks[view.list.firstVisibleItemIndex].key
                    runBlocking { repeat(3) { view.extend() } }
                    assertEquals(place, view.blocks[view.list.firstVisibleItemIndex].key, "место на экране не меняется")
                }
                rule.waitForIdle()
            }
            assertTrue(view.chapters.first().index < 10, "главы сверху подгрузились обратно")
        }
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
