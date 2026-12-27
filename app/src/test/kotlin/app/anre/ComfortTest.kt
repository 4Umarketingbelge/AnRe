package app.anre

import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import app.anre.core.TextKind
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.Look
import app.anre.data.PhraseLook
import app.anre.data.ReadMode
import app.anre.data.TurnStyle
import app.anre.reader.Pace
import app.anre.reader.ReaderModel
import app.anre.reader.SCREEN_REST_MS
import app.anre.reader.savePosition
import app.anre.reader.wanted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Вечерний режим, чтение по ритму и своё оформление. */
class ComfortTest : UiTest() {
    private fun tap(x: Float, y: Float) { rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * x, height * y)); up() }; rule.mainClock.advanceTimeBy(700); rule.waitForIdle() }
    private fun pass(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); rule.mainClock.advanceTimeBy(ms); rule.waitForIdle() }

    /** Делает так, чтобы прямо сейчас был глубокий вечер. */
    private fun night() = LocalTime.now().let { t -> val m = t.hour * 60 + t.minute; settings { it.copy(evening = true, nightFrom = Math.floorMod(m - 180, 1440), dayFrom = Math.floorMod(m + 300, 1440)) } }

    private fun talk() = importBook(fb2("Разговор", chapters = 3, paragraphs = 30) { c, p, s ->
        when (p % 6) {
            3 -> "— Ты видел свет? — спросила Ильза."
            1 -> "— Видел, — ответил Эйрик. — Он снова горит."
            2 -> "«Только бы успеть», — подумал он."
            else -> s
        }
    }, "talk.fb2")

    private fun corner(): Int = picture().let { it.getPixel(it.width / 2, it.height - 3) }

    @Test fun eveningIsWarmAndSuggestsAStop() {
        val b = talk()
        settings { it.copy(turn = TurnStyle.NONE, mode = ReadMode.PAGES, statusLine = emptySet(), theme = "day") }
        fun open(check: () -> Unit) = ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await("Ты видел свет?"); check() }
        var day = 0
        open { day = corner() }
        night()
        open {
            val c = corner()
            assertTrue(android.graphics.Color.blue(c) < android.graphics.Color.blue(day) - 60, "синего к ночи становится меньше")
            assertTrue(android.graphics.Color.red(c) > android.graphics.Color.blue(c) + 40, "экран теплее")
            shot("60-evening")
            var n = 0
            while (current(b).chapter == 0) { assertTrue(n++ < 25); tap(0.9f, 0.85f); if (rule.onAllNodes(androidx.compose.ui.test.hasText("Хорошее место", substring = true)).fetchSemanticsNodes().isNotEmpty()) return@open; pass(700) }
            await("Хорошее место")
        }
    }

    /** Уснули с открытой книгой: экран гаснет, а касание возвращает всё как было. */
    @Test fun screenRestsWhenNobodyReads() {
        val b = talk()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { a ->
            fun lit(): Boolean { var on = false; a.onActivity { on = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0 }; return on }
            await("Ты видел свет?")
            assertTrue(lit())
            pass(SCREEN_REST_MS / 3); assertTrue(lit(), "три минуты над страницей — это ещё чтение")
            pass(SCREEN_REST_MS); assertTrue(!lit(), "книгу забыли")
            a.onActivity { it.onUserInteraction() }; pass(100); assertTrue(lit(), "читатель вернулся")
        }
    }

    @Test fun pagesTurnInRhythm() = rhythm(ReadMode.PAGES)
    @Test fun scrollMovesInRhythm() = rhythm(ReadMode.SCROLL)

    private fun rhythm(mode: ReadMode) {
        val b = talk()
        settings { it.copy(turn = TurnStyle.NONE, mode = mode, pace = 2f) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Ты видел свет?")
            tap(0.5f, 0.45f)
            awaitButton("Автопрокрутка")
            rule.onNodeWithContentDescription("Автопрокрутка").performClick()
            await("В ритме чтения")
            shot("61-rhythm-$mode")
            rule.onNodeWithText("Начать").performClick()
            eventually("текст сам дошёл до следующих страниц") { current(b).let { it.block > 8 || it.chapter > 0 } }
        }
    }

    @Test fun paceLearnsFromTheReader() {
        assertTrue(Pace.adjust(1f, 60_000, 20_000, true) > 1.1f, "листает раньше — читает быстрее")
        assertEquals(1f, Pace.adjust(1f, 60_000, 300, true), "быстрые касания подряд — просто поиск места")
        assertTrue(Pace.adjust(1f, 60_000, 20_000, false) < 1f, "вернулся назад — не успевал")
        var p = 1f
        repeat(100) { p = Pace.adjust(p, 60_000, 5_000, true) }
        assertEquals(3f, p)
    }

    @Test fun ownLooks() {
        val b = talk()
        settings { it.copy(turn = TurnStyle.NONE, looks = mapOf(TextKind.SPEECH to Look.default(TextKind.SPEECH), TextKind.THOUGHT to Look.default(TextKind.THOUGHT)), phrases = listOf(PhraseLook("Эйрик", Look(tone = 1, bold = true)))) }
        val model = runBlocking { ReaderModel.open(app, b.id) }
        assertNotNull(model)
        val blocks = runBlocking { model.chapter(0) }.blocks.filter { it.kinds.isNotEmpty() }
        assertEquals("— Ты видел свет? — ", blocks.first { it.shown.startsWith("— Ты") }.let { it.shown.substring(it.kinds[0].start, it.kinds[0].end) })
        assertEquals(setOf(TextKind.SPEECH, TextKind.PHRASE), blocks.first { it.shown.startsWith("— Видел") }.kinds.map { it.kind }.toSet())
        assertEquals(TextKind.THOUGHT, blocks.first { it.shown.startsWith("«") }.kinds.single().kind)
        // Выключили — текст снова обычный, без повторного открытия книги.
        model.wanted = AppSettings().wanted()
        assertTrue(runBlocking { model.chapter(0) }.blocks.all { it.kinds.isEmpty() })
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Ты видел свет?")
            shot("62-looks")
        }
    }

    @Test fun looksAreSetFromTheBook() {
        val b = talk()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Ты видел свет?")
            tap(0.5f, 0.45f)
            awaitButton("Оформление")
            rule.onNodeWithContentDescription("Оформление").performClick()
            reveal("Выделять реплики").performClick()
            eventually("настройка сохранена") { TextKind.SPEECH in runBlocking { app.settings.data.first() }.looks }
            reveal("Письма и цитаты")
            shot("63-looks-editor")
        }
    }
}
