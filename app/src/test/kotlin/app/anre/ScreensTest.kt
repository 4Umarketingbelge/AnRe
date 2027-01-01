package app.anre

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import app.anre.data.AppSettings
import app.anre.data.CheckLog
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.PageTheme
import app.anre.data.ReadMode
import app.anre.data.Rule as DisplayRule
import app.anre.data.RuleKind
import app.anre.data.TurnStyle
import app.anre.ui.AnreTheme
import app.anre.ui.BookScreen
import app.anre.ui.ChecksScreen
import app.anre.ui.DiffScreen
import app.anre.ui.DuplicatesScreen
import app.anre.ui.FandomsScreen
import app.anre.ui.NotesScreen
import app.anre.ui.RulesScreen
import app.anre.ui.OPTIONS
import app.anre.ui.SeriesScreen
import app.anre.ui.SettingsPart
import app.anre.ui.SettingsPartScreen
import app.anre.ui.YearScreen
import app.anre.ui.findOptions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Проходит основные экраны так, как это делает читатель. */
class ScreensTest : UiTest() {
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
            rule.onNodeWithText("Книги").performClick(); await("Город под дождём"); shot("03-library")
            rule.onNodeWithText("Сеть").performClick(); await("Разрешить доступ в сеть"); shot("04-sources")
            rule.onNodeWithText("Итоги").performClick(); await("Календарь"); shot("05-stats")
            rule.onNodeWithText("Опции").performClick(); await("Оформление"); shot("06-settings")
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
        runBlocking { app.dao.update(current(b).copy(fandom = "Гарри Поттер", pairing = "Гарри/Драко")) }
        val screens = listOf<Triple<String, String, @Composable () -> Unit>>(
            Triple("20-book", "История смотрителя") { BookScreen(b.id) },
            Triple("21-series", "Свет маяка") { SeriesScreen("Северные маяки") },
            Triple("22-diff", "Изменено глав: 1") { DiffScreen(other.id) },
            Triple("23-notes", "сверить дату") { NotesScreen() },
            Triple("24-rules", "Снегг") { RulesScreen() },
            Triple("25-duplicates", "Лёд и пламя костра") { DuplicatesScreen() },
            Triple("26-checks", "Лента") { ChecksScreen() },
            Triple("27-year", "Время чтения") { YearScreen() },
            Triple("28-fandoms", "Гарри Поттер") { FandomsScreen() },
        )
        var screen by mutableStateOf<@Composable () -> Unit>({})
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { AnreTheme(AppSettings()) { Surface { screen() } } } }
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
                Triple("33-more", "Ещё", "Авторский режим"), Triple("34-auto", "Автопрокрутка", "Скорость"),
            )) {
                await("Абзац 3.6.")
                rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
                rule.mainClock.advanceTimeBy(1000)
                awaitButton(button); if (name == "30-style") shot("29-buttons")
                rule.onNodeWithContentDescription(button).performClick()
                try { await(text) } catch (e: Throwable) { throw AssertionError("$name: нет «$text»", e) }
                shot(name)
                if (name == "31-search") {
                    rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("парус")
                    await("Глава 1 ·")
                    shot("31-search-found")
                }
                if (name == "33-more") { rule.onNodeWithText("Авторский режим").performScrollTo().performClick(); await("Авторских листов"); shot("33-author") }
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

    @Test fun nightSkyTheme() = pickTheme("Ночное небо", "sky", 0xFF0B1433, 0xFFEDB25E, "56-night-sky")

    @Test fun scrollTheme() = pickTheme("Свиток", "scroll", 0xFFF3E1AE, 0xFF17130C, "57-scroll")

    /** Тема выбирается прямо в книге, и страница сразу меняет цвет. */
    private fun pickTheme(label: String, id: String, paper: Long, ink: Long, name: String) {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            awaitButton("Оформление")
            rule.onNodeWithContentDescription("Оформление").performClick()
            await("Кегль")
            // performScrollTo здесь зацикливается: ряд тем крутится вбок внутри панели, которая крутится вниз.
            rule.onNode(hasText(label) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            eventually("тема не сменилась") { runBlocking { app.settings.data.first().theme } == id }
            fun Bitmap.count(c: Long) = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.count { it == c.toInt() }
            eventually("буквы не перекрасились") { picture().count(ink) > 500 }
            rule.onNode(hasText("День") and hasClickAction()).performTouchInput { down(center); repeat(8) { moveBy(Offset(-width * 0.5f, 0f)) }; up() }
            rule.waitForIdle()
            shot("$name-panel")
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(5_000) { rule.onAllNodesWithText("Кегль").fetchSemanticsNodes().isEmpty() }
            shot(name)
            val page = picture()
            // На фактурной бумаге отдельные точки чуть другие, поэтому берём самый частый цвет поля.
            val margin = (0 until page.height).groupingBy { page.getPixel(4, it) }.eachCount().maxBy { it.value }.key
            assertEquals(paper.toInt(), margin, "поле страницы")
        }
    }

    /** «Свиток» и перенесённая из Moon+ тема становятся первыми, и порядок остаётся после перезапуска. */
    @Test fun favouriteThemesGoFirst() {
        val b = shelf()
        settings { it.copy(customThemes = listOf(PageTheme("moon", 0xFF102030, 0xFFE0D0B0, 0xFFE0D0B0, name = "Moon+")), theme = "moon") }
        fun order() = runBlocking { app.settings.data.first().themes.map { it.id } }
        fun press(label: String, row: Int) = rule.onAllNodesWithContentDescription(label)[row].performSemanticsAction(SemanticsActions.OnClick)
        fun openStyle() {
            await("Абзац 3.6.")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            awaitButton("Оформление")
            rule.onNodeWithContentDescription("Оформление").performClick()
            await("Кегль")
        }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            openStyle()
            rule.onNodeWithText("Порядок").performSemanticsAction(SemanticsActions.OnClick)
            await("Порядок цветов"); shot("58-theme-order")
            // Нажимаем по номеру строки, поэтому ждём, пока новый порядок дойдёт до экрана. Последняя надпись — в верхнем окне.
            fun row(name: String) = rule.onAllNodesWithText(name).fetchSemanticsNodes().last().positionInRoot.y
            press("В начало", order().indexOf("moon")); eventually("Moon+ не первая") { order().first() == "moon" && row("Moon+") < row("Бумага") }
            press("В начало", order().indexOf("scroll")); eventually("«Свиток» не первый") { order().take(3) == listOf("scroll", "moon", "paper") && row("Свиток") < row("Moon+") }
            press("Ниже", 0); eventually("ниже не сдвинулся") { order().take(2) == listOf("moon", "scroll") && row("Moon+") < row("Свиток") }
            press("Выше", 1); eventually("выше не сдвинулся") { order().take(2) == listOf("scroll", "moon") && row("Свиток") < row("Moon+") }
            shot("58-theme-order-done")
        }
        assertEquals("moon", runBlocking { app.settings.data.first().theme }, "перестановка не меняет выбранную тему")
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            openStyle()
            fun x(name: String) = rule.onNode(hasText(name) and hasClickAction()).fetchSemanticsNode().positionInRoot.x
            assertTrue(x("Свиток") < x("Moon+") && x("Moon+") < x("Бумага"), "ряд тем в книге идёт в новом порядке")
            shot("58-theme-order-panel")
            rule.onNodeWithText("Порядок").performSemanticsAction(SemanticsActions.OnClick); await("Сбросить")
            rule.onNodeWithText("Сбросить").performSemanticsAction(SemanticsActions.OnClick)
            eventually("порядок не сбросился") { order() == PageTheme.BUILT_IN.map { it.id } + "moon" }
        }
    }

    @Test fun newThemesDoNotPushFavourites() {
        val s = AppSettings(themeOrder = listOf("scroll", "gone", "day"))
        assertEquals(listOf("scroll", "day", "paper"), s.themes.take(3).map { it.id })
        assertEquals(PageTheme.BUILT_IN.size, s.themes.size)
        assertEquals("paper", s.pageTheme("gone").id)
        assertEquals(s, s.moveTheme("gone", 0))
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
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Books"); await("Options"); shot("15-english")
            rule.onNodeWithText("Options").performClick()
            seek("Developer: Andrei Pilinoha"); shot("16-developer")
        }
    }

    /** Поиск находит настройку по обиходному слову, а раздел открывается прокрученным к ней. */
    @Test fun searchFindsAnOption() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции")
            rule.onNodeWithText("Опции").performClick(); await("Найти настройку")
            rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("цель книги"); await("Приватность и статистика"); shot("18-options-search")
            rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("ффф"); await("Ничего не найдено")
            rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("строка сост"); await("Чтение")
            rule.onAllNodesWithText("Чтение", useUnmergedTree = true).onFirst().performClick(); rule.waitForIdle()
            rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); shot("19-option-found")
        }
    }

    /** Каждая строка указателя действительно есть в своём разделе. */
    @Test fun everyOptionIsWhereSearchPoints() {
        var part by mutableStateOf(SettingsPart.LOOK)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { AnreTheme(AppSettings()) { Surface { key(part) { SettingsPartScreen(part) } } } } }
            for (p in SettingsPart.entries) {
                rule.runOnUiThread { part = p }
                await(app.getString(p.title)); shot("40-part-${p.name.lowercase()}")
                for (o in OPTIONS.filter { it.part == p }) o.target?.let { t ->
                    val name = app.getString(t)
                    assertTrue(rule.onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "$p: нет строки «$name»")
                }
            }
        }
        fun find(q: String) = findOptions(q) { app.getString(it) }.map { it.title }
        assertTrue(R.string.font in find("шрифты")); assertEquals(R.string.auto_backup, find("автоматическая копия").first()); assertTrue(find(" ").isEmpty())
    }

    /** Копию предлагаем один раз, и отказ запоминается. */
    @Test fun homeOffersBackupOnce() {
        val b = shelf()
        importBook(fb2("Пятая книга", chapters = 2), "5.fb2")
        runBlocking { app.library.edit(b.id) { it.copy(openedAt = 1) } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Сохранить библиотеку от потери?"); shot("17-backup-offer")
            rule.onNodeWithText("Не нужно").performClick()
            rule.waitUntil(10_000) { !shown("Сохранить библиотеку от потери?") }
        }
        eventually("отказ записан") { runBlocking { app.settings.data.first().backupAsked } }
    }

    @Test fun donateRowOpensAuthorPage() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции")
            rule.onNodeWithText("Опции").performClick()
            seek("Поблагодарить автора"); shot("16-donate")
            rule.onNodeWithText("Поблагодарить автора").performClick()
            rule.waitForIdle()
            val i = shadowOf(app).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, i.action)
            assertEquals("https://boosty.to/pilangard/donate", i.dataString)
        }
    }

    @Test fun missingBookShowsMessage() {
        val b = shelf()
        app.files.content(b.id).deleteRecursively()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await("Книга не открылась") }
    }

    @Test fun librarySearchFilters() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книги")
            rule.onNodeWithText("Книги").performClick(); await("Город под дождём")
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
