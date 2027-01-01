package app.anre

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import androidx.work.testing.WorkManagerTestInitHelper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestApp : AnreApp() {
    override val withGifts = false
    var net: ((String) -> java.net.HttpURLConnection)? = null
    /** Настоящий WorkManager один на весь процесс: следит за условиями в своём потоке и роняет уже следующую проверку. */
    override fun onCreate() { WorkManagerTestInitHelper.initializeTestWorkManager(this); super.onCreate() }
    override fun connect(url: String) = net?.invoke(url) ?: super.connect(url)
}

/** Книги, вложенные в приложение. */
class GiftsTest : UiTest() {
    @Test fun giftsStandOnTheShelfOnce() {
        runBlocking { app.addGifts() }
        val books = runBlocking { app.dao.allBooks() }
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), books.sortedByDescending { it.addedAt }.map { it.seriesIndex }, "первая книга цикла стоит первой")
        assertEquals(setOf("Алан Пирс в Хогвартсе"), books.map { it.series }.toSet())
        assertTrue(books.all { it.cover > 0 && it.words > 50_000 && it.chapters > 1 }, books.joinToString { "${it.title}: ${it.words} слов, глав ${it.chapters}" })
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Завтрашний день"); shot("90-gifts")
            rule.onNodeWithText("Книги").performClick(); await("Точка Бифуркации"); shot("91-gifts-library")
        }
        // Удалённая книга не возвращается.
        runBlocking {
            app.library.delete(books.first().id); app.addGifts()
            assertEquals(3, app.dao.allBooks().size); assertTrue(app.settings.data.first().giftsAdded)
        }
    }

    @Test fun giftOpens() {
        runBlocking { app.addGifts() }
        val first = runBlocking { app.dao.allBooks() }.first { it.seriesIndex == 1.0 }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, first.id)).use { rule.waitUntil(20_000) { shown("%") }; shot("92-gift-open") }
    }
}
