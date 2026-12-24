package app.anre

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Session
import app.anre.reader.savePosition
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Экраны для страницы в Google Play. На полке только книги, права на которые истекли.
 * Запуск: ./gradlew :app:testPlayDebugUnitTest --tests '*StoreShots' -Pscreenshots, затем python3 store/images.py
 */
class StoreShots : UiTest() {
    private class Shelf(val lang: String, val home: String, val books: String, val stats: String, val look: String, val calendar: String, val list: List<Triple<String, String, String>>)

    private val ru = Shelf(
        "ru", "Главная", "Книги", "Итоги", "Оформление", "Календарь",
        listOf(
            Triple("Дама с собачкой", "Антон", "Чехов"), Triple("Капитанская дочка", "Александр", "Пушкин"), Triple("Герой нашего времени", "Михаил", "Лермонтов"),
            Triple("Белые ночи", "Фёдор", "Достоевский"), Triple("Обломов", "Иван", "Гончаров"), Triple("Вий", "Николай", "Гоголь"),
            Triple("Ася", "Иван", "Тургенев"), Triple("Левша", "Николай", "Лесков"), Triple("Казаки", "Лев", "Толстой"),
        ),
    )
    private val en = Shelf(
        "en", "Home", "Books", "Summary", "Appearance", "Calendar",
        listOf(
            Triple("Alice in Wonderland", "Lewis", "Carroll"), Triple("Jane Eyre", "Charlotte", "Brontë"), Triple("Treasure Island", "Robert Louis", "Stevenson"),
            Triple("Persuasion", "Jane", "Austen"), Triple("Dracula", "Bram", "Stoker"), Triple("The Time Machine", "H. G.", "Wells"),
            Triple("Great Expectations", "Charles", "Dickens"), Triple("Walden", "Henry David", "Thoreau"), Triple("Middlemarch", "George", "Eliot"),
        ),
    )

    private fun text(s: Shelf) = javaClass.getResource("/store/${s.lang}.txt")!!.readText().trim().lines()

    private fun fill(s: Shelf): Book = runBlocking {
        app.settings.updateData { it.copy(backupAsked = true) }
        val lines = text(s)
        val chapter = if (s.lang == "ru") "Глава" else "Chapter"
        fun book(title: String, first: String, last: String) = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><genre>prose_classic</genre>""")
            append("<author><first-name>$first</first-name><last-name>$last</last-name></author><book-title>$title</book-title><lang>${s.lang}</lang></title-info></description><body>")
            for (c in 1..6) { append("<section><title><p>$chapter $c</p></title>"); lines.forEach { append("<p>").append(it.replace("&", "&amp;").replace("<", "&lt;")).append("</p>") }; append("</section>") }
            append("</body></FictionBook>")
        }
        // Последняя добавленная книга стоит на полке первой.
        val all = s.list.mapIndexed { i, (t, f, l) -> i to importBook(book(t, f, l) + "<!-- $i -->", "$i.fb2") }.toMap()
        app.library.setStatus(all.getValue(4).id, BookStatus.FINISHED)
        app.library.setStatus(all.getValue(5).id, BookStatus.FINISHED)
        app.library.setStatus(all.getValue(6).id, BookStatus.PLANNED)
        val b = all.getValue(0)
        val now = System.currentTimeMillis()
        app.dao.insertSessions((0..75).filter { it % 6 != 4 }.map { Session("s$it", b.id, now - TimeUnit.DAYS.toMillis(it.toLong()), (14 + it * 7 % 40) * 60_000L, 2600 + it * 7 % 40 * 190) })
        app.savePosition(b, 2, 0, 0, app.files.chapter(app.files.content(b.id), 2))
        current(b)
    }

    private fun tap(x: Float, y: Float) { rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * x, height * y)); up() }; rule.mainClock.advanceTimeBy(1000) }

    private fun sections(s: Shelf, prefix: String) {
        ActivityScenario.launch(MainActivity::class.java).use {
            await(if (s.lang == "ru") "Новые на полке" else "New on the shelf"); shot("$prefix-home")
            rule.onNodeWithText(s.books).performClick(); await(s.list[8].first); shot("$prefix-library")
            rule.onNodeWithText(s.stats).performClick(); await(s.calendar); await(if (s.lang == "ru") "слов/мин" else "words/min"); shot("$prefix-stats")
        }
    }

    private fun phone(s: Shelf) {
        val b = fill(s)
        val prefix = "store-${s.lang}"
        val start = text(s)[0].take(12)
        sections(s, prefix)
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { scenario ->
            await(start); shot("$prefix-reader")
            if (s.lang == "ru") {
                rule.onAllNodes(isRoot()).onFirst().performTouchInput { longClick(Offset(width * 0.5f, height * 0.235f)) }
                await("Запомнить"); shot("$prefix-word")
                scenario.recreate(); await(start)
            }
            tap(0.5f, 0.5f)
            awaitButton(s.look)
            rule.onNodeWithContentDescription(s.look).performClick()
            await(if (s.lang == "ru") "Кегль" else "Size")
            // Панель открыта на профилях: поднимаем её к цветам и шрифту.
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(width * 0.5f, height * 0.9f), Offset(width * 0.5f, height * 0.66f), 400) }
            rule.mainClock.advanceTimeBy(1000); shot("$prefix-style")
        }
        settings { it.copy(theme = "evening") }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await(start); shot("$prefix-night") }
    }

    private fun tablet(s: Shelf) {
        val b = fill(s)
        sections(s, "store-${s.lang}-tablet")
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use { await(text(s)[0].take(12)); shot("store-${s.lang}-tablet-reader") }
    }

    @Test @Config(qualifiers = "ru-w393dp-h713dp-xxhdpi") fun phoneInRussian() = phone(ru)
    @Test @Config(qualifiers = "en-w393dp-h713dp-xxhdpi") fun phoneInEnglish() = phone(en)
    @Test @Config(qualifiers = "ru-w1280dp-h720dp-land-hdpi") fun tabletInRussian() = tablet(ru)
    @Test @Config(qualifiers = "en-w1280dp-h720dp-land-hdpi") fun tabletInEnglish() = tablet(en)
}
