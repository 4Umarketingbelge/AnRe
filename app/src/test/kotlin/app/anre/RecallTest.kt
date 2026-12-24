package app.anre

import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import app.anre.data.*
import app.anre.ui.LengthClass
import app.anre.ui.LibraryFilter
import app.anre.ui.filter
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config

/** Умные полки, карточки слов и цитата дня. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class RecallTest : UiTest() {
    private fun tap(text: String) = rule.onAllNodesWithText(text).onFirst().performClick()

    @Test fun smartShelfFillsItself() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книги"); tap("Книги")
            await("Город под дождём"); awaitButton("Порядок и фильтры"); rule.onNodeWithContentDescription("Порядок и фильтры").performClick()
            await("Умные полки"); shot("60-smart-empty")
            assertTrue(!shown("Сохранить умной полкой"))
            reveal("Короткие").performClick()
            await("Сохранить умной полкой")
            rule.onNodeWithText("Сохранить умной полкой").performScrollTo()
            shot("61-smart-ready")
        }
        // Окно с полем ввода в этой среде перерисовывается без конца, поэтому название даём мимо него.
        val rule0 = LibraryFilter(length = LengthClass.SHORT)
        runBlocking { app.dao.save(Shelf("s", "На вечер", AppJson.encodeToString(LibraryFilter.serializer(), rule0))) }
        assertEquals(rule0, runBlocking { app.dao.allShelves() }.single().filter)
        // Новая книга встаёт на полку сама, и полка видна на главной.
        importBook(fb2("Совсем новая", "Орлов", 2), "9.fb2")
        runBlocking { app.dao.insert(app.dao.allBooks().first().copy(id = "long", title = "Длинная сага", words = 400_000, hash = "long")) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книги"); seek("✦ На вечер"); rule.mainClock.advanceTimeBy(500); shot("62-smart-home")
            tap("Книги"); await("✦ На вечер"); await("Длинная сага"); rule.onNodeWithText("✦ На вечер").performScrollTo().performClick()
            rule.waitUntil(10_000) { !shown("Длинная сага") }
            await("Совсем новая"); shot("63-smart-shelf")
        }
    }

    @Test fun savedWordComesBackAsACard() {
        val b = importBook()
        val text = app.files.chapter(app.files.content(b.id), 2).blocks[7].text
        val at = text.indexOf("3.7")
        val old = System.currentTimeMillis() - 2 * 86_400_000L
        runBlocking {
            app.dao.save(Note("w1", b.id, NoteKind.WORD, 1, 2, 7, at, at + 3, "3.7", "три и семь", old))
            app.dao.save(Note("w2", b.id, NoteKind.WORD, 1, 2, 7, 0, 5, "чужое", "место съехало", old))
            app.dao.save(Note("w3", "нет", NoteKind.WORD, 1, 0, 0, 0, 5, "книга удалена", "", old))
            app.dao.save(Note("w4", b.id, NoteKind.WORD, 1, 2, 7, 0, 5, "свежее", "ещё рано", System.currentTimeMillis()))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Повторить сегодня: 3"); shot("64-words-home"); tap("Повторить сегодня: 3")
            await("Осталось карточек: 3")
            var shot = false
            repeat(3) {
                val phrase = rule.onAllNodesWithText("3.7").fetchSemanticsNodes().isNotEmpty()
                if (phrase) await("Абзац 3.7.")
                tap("Показать ответ"); await("Помню")
                if (phrase) { await("три и семь"); shot("65-word-card"); shot = true }
                // Одно слово забыли: оно придёт ещё раз в конце.
                val forgot = shown("книга удалена")
                tap(if (forgot) "Не помню" else "Помню")
                rule.waitForIdle()
            }
            assertTrue(shot, "карточка с фразой из книги")
            await("книга удалена"); tap("Показать ответ"); await("Помню"); tap("Помню")
            await("Вспомнили: 2 из 3")
            eventually("ступени записаны") {
                val n = runBlocking { app.dao.words().first() }.associateBy { it.id }
                n["w1"]!!.step == 2 && n["w2"]!!.step == 2 && n["w3"]!!.step == 1 && n["w4"]!!.step == 0
            }
            val due = runBlocking { app.dao.words().first() }.first { it.id == "w1" }.due - System.currentTimeMillis()
            assertEquals(3, Math.round(due / 86_400_000.0).toInt())
        }
    }

    @Test fun quoteAppearsAtHome() {
        val b = importBook()
        runBlocking { app.dao.save(Note("h", b.id, NoteKind.HIGHLIGHT, 1, 2, 7, 0, 30, "Снег шёл весь вечер, и дорога пропала", "", 1000)) }
        ActivityScenario.launch(MainActivity::class.java).use {
            // Полки считаются в фоне и, появившись позже, сдвинули бы карточку за край экрана.
            await("Новые на полке"); seek("Цитата дня"); seek("«Снег шёл весь вечер, и дорога пропала»")
            // Карточка нажимается, только когда нашлась книга.
            await(" · Свет маяка"); shot("66-quote")
            rule.onNodeWithText("«Снег шёл весь вечер, и дорога пропала»").performClick()
            await("Абзац 3.7.")
        }
    }
}
