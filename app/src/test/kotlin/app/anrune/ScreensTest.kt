package app.anrune

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.withTranslation
import androidx.test.core.app.ActivityScenario
import app.anrune.data.AppSettings
import app.anrune.data.Book
import app.anrune.data.BookStatus
import app.anrune.data.CheckLog
import app.anrune.data.Note
import app.anrune.data.NoteKind
import app.anrune.data.ReadMode
import app.anrune.data.Rule as DisplayRule
import app.anrune.data.RuleKind
import app.anrune.data.Session
import app.anrune.data.TurnStyle
import app.anrune.reader.savePosition
import app.anrune.ui.AnRuneTheme
import app.anrune.ui.BookScreen
import app.anrune.ui.ChecksScreen
import app.anrune.ui.DiffScreen
import app.anrune.ui.DuplicatesScreen
import app.anrune.ui.NotesScreen
import app.anrune.ui.RulesScreen
import app.anrune.ui.SeriesScreen
import app.anrune.ui.YearScreen
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/** Проходит основные экраны так, как это делает читатель. С -Pscreenshots сохраняет снимки. */
@RunWith(RobolectricTestRunner::class)
class ScreensTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app = testApp

    private fun settings(change: (AppSettings) -> AppSettings) = runBlocking<Unit> { app.settings.updateData { change(it) } }
    private fun current(b: Book) = runBlocking { app.dao.book(b.id)!! }
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun await(text: String) = rule.waitUntil(10_000) { shown(text) }

    private fun awaitButton(label: String) = rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }

    private fun shot(name: String) {
        val dir = System.getProperty("anrune.screenshots").orEmpty().ifEmpty { return }
        rule.waitForIdle()
        File(dir).mkdirs()
        // Панели и диалоги живут в отдельных окнах: рисуем все окна по порядку.
        val views = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }.distinct()
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(views[0].width, views[0].height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            for (v in views) {
                val at = IntArray(2).also(v::getLocationOnScreen)
                canvas.withTranslation(at[0].toFloat(), at[1].toFloat()) { v.draw(this) }
            }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun shelf(): Book = runBlocking {
        val b = importBook()
        importBook(fb2("Лёд и пламя костра", "Лесная", 3), "2.fb2")
        importBook(fb2("Город под дождём", "Вольская", 2), "3.fb2").let { app.library.setStatus(it.id, BookStatus.PLANNED) }
        importBook(fb2("Письма с мыса", chapters = 2), "4.fb2").let { app.library.setStatus(it.id, BookStatus.FINISHED) }
        val now = System.currentTimeMillis()
        app.dao.insertSessions((0..20).map { Session("s$it", b.id, now - TimeUnit.DAYS.toMillis(it.toLong()), (10 + it * 7 % 40) * 60_000L, 1500 + it * 90) })
        app.savePosition(b, 2, 6, 0, app.files.chapter(app.files.content(b.id), 2))
        current(b)
    }

    @Test fun emptyLibraryInvitesToAddBooks() {
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книг пока нет")
            shot("01-empty")
        }
    }

    @Test fun sectionsOpen() {
        val b = shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await(b.title); shot("02-home")
            rule.onNodeWithText("Библиотека").performClick(); await("Город под дождём"); shot("03-library")
            rule.onNodeWithText("Источники").performClick(); await("Разрешить доступ в сеть"); shot("04-sources")
            rule.onNodeWithText("Статистика").performClick(); await("Календарь"); shot("05-stats")
            rule.onNodeWithText("Настройки").performClick(); await("Оформление"); shot("06-settings")
        }
    }

    /** Каждый вложенный экран открывается и показывает своё содержимое. */
    @Test fun innerScreensOpen() {
        val b = shelf()
        val other = runBlocking { app.dao.allBooks().first { it.title.startsWith("Лёд") } }
        importBook(fb2("Лёд и пламя костра", "Лесная", 4), "dup.fb2")
        runBlocking {
            app.dao.save(Note("n", b.id, NoteKind.ERROR, 1, 2, 7, 0, 11, "Абзац 3.7.", "сверить дату", 1))
            app.dao.save(DisplayRule("r", RuleKind.DISPLAY, "Снегг", "Снейп"))
            app.dao.log(CheckLog(at = 1, title = "Лента", result = "+3", failed = false))
            app.library.offerUpdate(other.id, file("o.fb2", fb2("Лёд и пламя костра", "Лесная", 4) { c, p, s -> if (c == 2 && p == 3) "Совсем другой абзац." else s }), "o.fb2")
        }
        val screens = listOf<Triple<String, String, @Composable () -> Unit>>(
            Triple("20-book", "История смотрителя") { BookScreen(b.id) },
            Triple("21-series", "Свет маяка") { SeriesScreen("Северные маяки") },
            Triple("22-diff", "Изменено глав: 1") { DiffScreen(other.id) },
            Triple("23-notes", "сверить дату") { NotesScreen() },
            Triple("24-rules", "Снегг") { RulesScreen() },
            Triple("25-duplicates", "Лёд и пламя костра") { DuplicatesScreen() },
            Triple("26-checks", "Лента") { ChecksScreen() },
            Triple("27-year", "Время чтения") { YearScreen() },
        )
        var screen by mutableStateOf<@Composable () -> Unit>({})
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { AnRuneTheme(AppSettings()) { Surface { screen() } } } }
            for ((name, text, content) in screens) {
                rule.runOnUiThread { screen = { key(name) { content() } } }
                try { await(text) } catch (e: Throwable) { throw AssertionError("$name: нет «$text»", e) }
                shot(name)
                if (name == "22-diff") {
                    rule.onNodeWithText("Глава 2").performClick()
                    await("+ Совсем другой абзац.")
                    shot("22-diff-text")
                }
            }
        }
    }

    /** Все панели чтения открываются над страницей. */
    @Test fun readerPanelsOpen() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { scenario ->
            for ((name, button, text) in listOf(
                Triple("30-style", "Оформление", "Кегль"), Triple("31-search", "Поиск", "Поиск по книге"), Triple("32-speech", "Чтение вслух", "Слушать отсюда"),
                Triple("33-author", "Авторский режим", "Авторских листов"), Triple("34-auto", "Автопрокрутка", "Скорость"),
            )) {
                await("Абзац 3.6.")
                rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
                rule.mainClock.advanceTimeBy(1000)
                awaitButton(button)
                rule.onNodeWithContentDescription(button).performClick()
                try { await(text) } catch (e: Throwable) { throw AssertionError("$name: нет «$text»", e) }
                shot(name)
                if (name == "31-search") {
                    rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("парус")
                    await("Глава 1 ·")
                    shot("31-search-found")
                }
                scenario.recreate()
            }
        }
    }

    /** Открыть, пролистать, закрыть, открыть заново — та же страница. */
    @Test fun readingResumesAtSamePage() {
        val b = shelf()
        settings { it.copy(turn = TurnStyle.NONE) }
        val open = MainActivity.bookIntent(app, b.id)
        ActivityScenario.launch<MainActivity>(open).use {
            await("Абзац 3.6."); shot("07-reader")
            repeat(3) { rule.onRoot().performTouchInput { down(Offset(width * 0.9f, height * 0.85f)); up() }; rule.waitForIdle() }
            rule.waitUntil(10_000) { !shown("Абзац 3.6.") }
        }
        rule.waitUntil(10_000) { current(b).progress > b.progress }
        val at = current(b)
        ActivityScenario.launch<MainActivity>(open).use {
            val start = at.excerpt.take(25)
            await(start)
            rule.waitForIdle()
            assertEquals(at.anchor, current(b).anchor, "открытие само по себе не сдвигает позицию")
            it.recreate()
            await(start)
            rule.onRoot().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            awaitButton("Оглавление")
            shot("08-reader-menu")
            rule.onNodeWithContentDescription("Оглавление").performClick(); await("Глава 6"); shot("09-contents")
        }
    }

    @Test fun selectionBecomesNote() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            rule.onAllNodesWithText("Абзац 3.7.", substring = true).onFirst().performTouchInput { longClick(center) }
            awaitButton("Выделить 2"); shot("10-selection")
            rule.onNodeWithContentDescription("Выделить 2").performClick()
            rule.waitUntil(10_000) { runBlocking { app.dao.allNotes().isNotEmpty() } }
            val n = runBlocking { app.dao.allNotes().single() }
            assertEquals(NoteKind.HIGHLIGHT, n.kind)
            val text = app.files.chapter(app.files.content(b.id), n.chapter).blocks[n.block].text
            assertEquals(n.quote, text.substring(n.start, n.end))
        }
    }

    @Test fun nightThemeAndHighlights() {
        val b = shelf()
        settings { it.copy(night = true) }
        val c = app.files.chapter(app.files.content(b.id), 2).blocks[7].text
        runBlocking { app.dao.save(Note("n", b.id, NoteKind.HIGHLIGHT, 1, 2, 7, 0, c.indexOf('.', 12) + 1, c.take(20), "мысль", 1)) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await("Абзац 3.7."); shot("11-night") }
    }

    @Test fun scrollModeKeepsPlace() {
        val b = shelf()
        settings { it.copy(mode = ReadMode.SCROLL) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            rule.waitForIdle()
            Thread.sleep(700); rule.waitForIdle()
            assertEquals(b.anchor.let { a -> a.chapter to a.block }, current(b).let { it.chapter to it.block })
            shot("12-scroll")
        }
    }

    @Test @Config(qualifiers = "ru-w1100dp-h700dp-land-mdpi") fun tabletShowsTwoPages() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await("Абзац 3.6."); shot("13-tablet") }
        ActivityScenario.launch(MainActivity::class.java).use { await(b.title); shot("14-tablet-home") }
    }

    @Test @Config(qualifiers = "en-w393dp-h873dp-xhdpi") fun englishInterface() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use { await("Library"); await("Settings"); shot("15-english") }
    }

    @Test fun missingBookShowsMessage() {
        val b = shelf()
        app.files.content(b.id).deleteRecursively()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await("Книга не открылась") }
    }

    @Test fun librarySearchFilters() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Библиотека")
            rule.onNodeWithText("Библиотека").performClick(); await("Город под дождём")
            rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("дожд")
            rule.waitUntil(10_000) { !shown("Лёд и пламя") }
            rule.onAllNodes(hasText("Город под дождём")).onFirst().assertExists()
        }
    }

    @Test fun continueShortcutOpensLastBook() {
        shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.continueIntent(app)).use { await("Абзац 3.6.") }
    }
}
