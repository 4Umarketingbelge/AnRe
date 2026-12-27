package app.anre

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.IntentCompat
import androidx.test.core.app.ActivityScenario
import app.anre.core.Completion
import app.anre.core.MoonStyle
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.MoonPlan
import app.anre.data.Session
import app.anre.data.UpdateResult
import app.anre.reader.needsRecap
import app.anre.ui.AnreTheme
import app.anre.ui.LibraryFilter
import app.anre.ui.Mood
import app.anre.ui.MoonDialog
import app.anre.ui.RuneAward
import app.anre.ui.RuneCounts
import app.anre.ui.byFandom
import app.anre.ui.pickBook
import app.anre.ui.runeProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Фанфики и приятные дополнения: распознавание, фильтры, «кто это», напоминание, руны. */
class FicTest : UiTest() {
    private fun bk(
        id: String, title: String, author: String = "", fandom: String = "", pairing: String = "", completion: String = "", ageRating: String = "", tags: String = "",
        words: Int = 0, status: BookStatus = BookStatus.NEW, problem: String = "", rating: Int = 0, addedAt: Long = 1,
    ) = Book(id = id, title = title, author = author, format = "FB2", hash = id, addedAt = addedAt, fandom = fandom, pairing = pairing, completion = completion, ageRating = ageRating, tags = tags, words = words, status = status, problem = problem, rating = rating)

    private fun fic(title: String, about: String, chapters: Int = 2) = fb2(title, chapters = chapters).replace("История смотрителя, который ждал один корабль.", about)
    private val potter = "Фэндом: Роулинг Джоан «Гарри Поттер»; Пэйринг и персонажи: Гарри Поттер/Драко Малфой, Гермиона Грейнджер; Рейтинг: R; Статус: в процессе; Метки: AU, Ангст"

    @Test fun importFillsFicFields() {
        val b = importBook(fic("Письма", potter), "1.fb2")
        assertEquals(listOf("Гарри Поттер", "Гарри Поттер/Драко Малфой", "Гермиона Грейнджер", "R", "WIP", "AU, Ангст"), listOf(b.fandom, b.pairing, b.characters, b.ageRating, b.completion, b.tags))
        assertEquals("", importBook().fandom, "в обычной книге фандома нет")
    }

    @Test fun recognitionCanBeSwitchedOffAndKeepsOwnValues() = runBlocking {
        settings { it.copy(autoFandom = false) }
        val b = importBook(fic("Письма", potter), "1.fb2")
        assertEquals("", b.fandom)
        app.dao.update(b.copy(ageRating = "G"))
        assertEquals(1, app.library.recognizeAll())
        assertEquals("Гарри Поттер" to "G", current(b).let { it.fandom to it.ageRating })
        assertEquals(0, app.library.recognizeAll())
        assertNull(app.library.recognizing.value)
    }

    @Test fun finishedWorkChangesStatusOnUpdate() = runBlocking {
        val b = importBook(fic("Письма", potter, 2), "1.fb2")
        val next = file("n.fb2", fic("Письма", potter.replace("в процессе", "завершён"), 4))
        assertIs<UpdateResult.Appended>(app.library.offerUpdate(b.id, next, "n.fb2"))
        assertEquals(Completion.DONE.name, current(b).completion)
    }

    @Test fun filterCombinesFicFields() {
        val a = bk(id = "a", title = "A", fandom = "Наруто, Блич", pairing = "X/Y", completion = "DONE", ageRating = "T", tags = "Флафф")
        val b = bk(id = "b", title = "B", fandom = "Наруто", tags = "Ангст, Смерть", completion = "WIP")
        val c = bk(id = "c", title = "C")
        val all = listOf(a, b, c)
        fun ids(f: LibraryFilter) = all.filter { f.matches(it, "", emptySet(), 0) }.joinToString("") { it.id }
        assertEquals("ab", ids(LibraryFilter(fandom = "Наруто")))
        assertEquals("c", ids(LibraryFilter(fandom = "")))
        assertEquals("a", ids(LibraryFilter(pairing = "X/Y")))
        assertEquals("b", ids(LibraryFilter(completion = Completion.WIP)))
        assertEquals("ac", ids(LibraryFilter(without = setOf("Смерть"))))
        assertEquals("a", ids(LibraryFilter(age = "T")))
        assertEquals(listOf("Наруто" to 2, "Блич" to 1), byFandom(all).map { it.first to it.second.size })
    }

    @Test fun pickRespectsLengthAndStatus() {
        val books = listOf(
            bk(id = "short", title = "s", words = 10_000), bk(id = "long", title = "l", words = 400_000, completion = "WIP"),
            bk(id = "read", title = "r", words = 9_000, status = BookStatus.FINISHED), bk(id = "bad", title = "x", words = 9_000, problem = "DAMAGED"),
        )
        repeat(50) { i ->
            assertEquals("short", pickBook(books, Mood.EVENING, false, 200, null, Random(i))?.id)
            assertEquals("long", pickBook(books, Mood.LONG, false, 200, null, Random(i))?.id)
            assertEquals("short", pickBook(books, Mood.ANY, true, 200, null, Random(i))?.id)
            assertEquals("long", pickBook(books, Mood.ANY, false, 200, "short", Random(i))?.id)
        }
        assertNull(pickBook(books, Mood.WEEKEND, false, 200, null))
        assertNull(pickBook(emptyList(), Mood.ANY, false, 0, null))
    }

    @Test fun runesAreCountedFromHistory() {
        val day = TimeUnit.DAYS.toMillis(1)
        val sessions = (0 until 8L).map { Session("s$it", "a", 1_700_006_400_000 / day * day + it * day + TimeUnit.HOURS.toMillis(2), 700_000, 100) }
        val books = listOf(bk(id = "a", title = "A", status = BookStatus.FINISHED, words = 200_000, fandom = "Блич, Наруто", rating = 5))
        val got = runeProgress(books, sessions, RuneCounts(notes = 4), ZoneOffset.UTC)
        assertEquals(RuneAward.entries.toSet(), got.keys)
        assertEquals(listOf(1, 1, 2, 8, 8, 4, 0), listOf(RuneAward.FEHU, RuneAward.THURISAZ, RuneAward.ANSUZ, RuneAward.RAIDHO, RuneAward.KENAZ, RuneAward.GEBO, RuneAward.SOWILO).map { got.getValue(it) })
        assertTrue(runeProgress(emptyList(), emptyList(), RuneCounts()).values.all { it == 0 })
        assertTrue(RuneAward.entries.all { it.lines.size % 4 == 0 && it.lines.all { x -> x in 0..14 } })
    }

    @Test fun newRunesAreCountedFromHistory() {
        val hour = TimeUnit.HOURS.toMillis(1)
        val year = TimeUnit.DAYS.toMillis(365)
        // Три дочитанные книги одного цикла: две в одном году, третья через два года и уже второй раз.
        val books = (0..2).map {
            bk(id = "b$it", title = "Том $it", status = BookStatus.FINISHED)
                .copy(series = if (it == 1) " цикл" else "Цикл", genre = if (it == 0) "Фэнтези, Роман" else "фэнтези", favorite = it > 0, finishedAt = if (it == 2) 2 * year + hour else hour, timesRead = 1 + it / 2)
        } + bk(id = "new", title = "Не начата").copy(series = "Цикл", genre = "Ужасы")
        val away = TimeUnit.DAYS.toMillis(31)
        val sessions = listOf(
            Session("1", "b0", 0, 2 * hour, 400_000), Session("2", "b1", 3 * hour, 2 * hour, 700_000),
            Session("3", "b0", away, hour, 0), Session("4", "b1", TimeUnit.DAYS.toMillis(29), hour, 0),
        )
        val got = runeProgress(books, sessions, RuneCounts(words = 7, heard = 2, people = 9), ZoneOffset.UTC)
        val want = mapOf(
            RuneAward.NAUTHIZ to 1, RuneAward.JERA to 2, RuneAward.EIHWAZ to 1_100_000, RuneAward.PERTHRO to 2, RuneAward.ALGIZ to 2, RuneAward.TIWAZ to 3,
            RuneAward.BERKANO to 1, RuneAward.EHWAZ to 3, RuneAward.MANNAZ to 9, RuneAward.LAGUZ to 2, RuneAward.INGWAZ to 7, RuneAward.DAGAZ to 4,
        )
        assertEquals(want, got.filterKeys { it in want })
        assertEquals(24, RuneAward.entries.size)
    }

    @Test fun openedPeopleReturnFromBackup() = runBlocking {
        settings { it.copy(people = setOf("март")) }
        val out = java.io.ByteArrayOutputStream().also { app.backup.export(it, false) }.toByteArray()
        settings { it.copy(people = setOf("виктор")) }
        app.backup.restore(out.inputStream(), false)
        assertEquals(setOf("март", "виктор"), app.settings.data.first().people)
        app.backup.restore(out.inputStream(), true)
        assertEquals(setOf("март", "виктор"), app.settings.data.first().people)
    }

    @Test fun recapOnlyAfterBreak() {
        val now = TimeUnit.DAYS.toMillis(100)
        assertTrue(needsRecap(now - TimeUnit.DAYS.toMillis(4), 0.4f, now))
        assertTrue(!needsRecap(now - TimeUnit.DAYS.toMillis(1), 0.4f, now) && !needsRecap(null, 0.4f, now) && !needsRecap(0, 0f, now) && !needsRecap(0, 1f, now))
    }

    @Test fun recapOpensAfterBreakAndCloses() {
        val b = shelf()
        runBlocking { app.dao.update(current(b).copy(openedAt = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(9))) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Где мы остановились"); await("Абзац 3.4."); shot("40-recap")
            rule.onNodeWithText("Продолжить чтение").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(10_000) { !shown("Где мы остановились") }
            await("Абзац 3.6.")
        }
    }

    @Test fun castOpensWithoutSpoilers() {
        val text = fb2 { c, p, s -> if (c < 5) "$s Вечером Марта пришла к маяку." else "$s Здесь ждал Виктор, и Виктор молчал." }
        val b = importBook(text)
        runBlocking { app.dao.update(b.copy(chapter = 1, block = 6)) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 2.6.")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            awaitButton("Кто есть кто")
            rule.onNodeWithContentDescription("Кто есть кто").performClick()
            await("Впервые: Глава 1"); shot("41-cast")
            assertTrue(!shown("Виктор"))
            rule.onNodeWithText("Марта").performClick()
            rule.waitUntil(10_000) { !shown("Впервые") && shown("Глава 1") }; shot("42-mentions")
            assertTrue(!shown("Глава 3"))
            eventually("герой засчитан") { runBlocking { app.settings.data.first().people.size } == 1 }
        }
    }

    @Test fun whoIsThisOpensFromSelection() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            rule.onAllNodesWithText("Абзац 3.7.", substring = true).onFirst().performTouchInput { longClick(center) }
            awaitButton("Кто это?")
            rule.onNodeWithContentDescription("Кто это?").performClick()
            rule.waitUntil(10_000) { shown("Глава 1") || shown("не упоминается") }
        }
    }

    @Test fun homeOffersFandomsAndPick() {
        shelf()
        importBook(fic("Письма", potter), "p.fb2")
        importBook(fic("Нить", "Фандом: Ведьмак"), "w.fb2")
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Что почитать?")
            seek("Что почитать?")
            rule.onNodeWithText("Что почитать?").performClick()
            await("Другую"); shot("43-pick")
            rule.onNodeWithText("Другую").performClick()
            rule.onNodeWithText("Надолго").performClick(); await("ничего не подошло")
            it.recreate()
            await("Книги")
            rule.onNodeWithText("Книги").performClick(); await("Фандомы ›")
            rule.onNodeWithText("Фандомы ›").performSemanticsAction(SemanticsActions.OnClick); await("Полки по вселенным"); shot("44-fandoms")
            rule.onNodeWithText("Ведьмак").performClick()
            await("Найдено: 1"); await("Нить"); shot("45-filtered")
            rule.onNodeWithText("Ведьмак  ✕").performClick(); await("Найдено: 6")
        }
    }

    @Test fun addMenuAndMoonDialogOpen() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Добавить")
            rule.onNodeWithText("Добавить").performClick()
            await("папк"); shot("46-add")
        }
        var applied: Pair<Boolean, Boolean>? = null
        val plan = MoonPlan(MoonStyle(fontSize = 20f), emptyList(), listOf("Потерянная.epub"), 0)
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { AnreTheme(AppSettings()) { Surface { MoonDialog(plan, {}) { a, b -> applied = a to b } } } } }
            await("Потерянная.epub"); shot("47-moon")
            rule.onNodeWithText("Перенести").performClick()
            rule.waitUntil(5_000) { applied != null }
            assertEquals(true to false, applied)
        }
    }

    @Test fun optionsShowUpdateAndTransfer() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции")
            rule.onNodeWithText("Опции").performClick(); await("Оформление")
            for ((i, t) in listOf("Чтение" to "Напоминать сюжет после перерыва", "Книги и папки" to "Перенос из Moon+ Reader", "Обновление AnRe" to "Пробные версии").withIndex()) {
                // performScrollTo не останавливается, когда строка наполовину скрыта краем ленивого списка.
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(i * 4)
                rule.onNodeWithText(t.first).performClick()
                seek(t.second); shot("48-options-$i")
                rule.onNodeWithContentDescription("Назад").performClick(); await("Копия и обмен")
            }
        }
    }

    @Test fun sharedFileCanBeRead() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            rule.onAllNodesWithText("Абзац 3.7.", substring = true).onFirst().performTouchInput { longClick(center) }
            awaitButton("Карточка с цитатой")
            rule.onNodeWithContentDescription("Карточка с цитатой").performClick()
            var sent: Intent? = null
            rule.waitUntil(10_000) { shadowOf(app).nextStartedActivity?.let { i -> sent = i }; sent?.action == Intent.ACTION_CHOOSER }
            val send = IntentCompat.getParcelableExtra(sent!!, Intent.EXTRA_INTENT, Intent::class.java)!!
            val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)!!
            assertTrue(app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.size > 1000)
        }
    }

    @Test fun hugeLibraryOpensAndFilters() {
        runBlocking {
            app.dao.insertAll(List(2500) { i -> bk(id = "h$i", title = "Том $i", author = "Автор ${i % 90}", fandom = if (i % 3 == 0) "Наруто" else "Ведьмак", words = 1000 + i, tags = "м${i % 200}", addedAt = i.toLong()) })
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книги")
            rule.onNodeWithText("Книги").performClick(); await("Найдено: 2500"); shot("49-huge")
            rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Том 24")
            await("Найдено: 178")
            rule.onNodeWithText("Итоги").performClick(); await("Руны: 1 из 24"); shot("50-runes")
            seek("Одал"); reveal("Одал"); shot("50-runes-more")
            rule.onNodeWithText("Манназ").performClick(); await("0 из 25"); shot("50-rune")
        }
    }
}
