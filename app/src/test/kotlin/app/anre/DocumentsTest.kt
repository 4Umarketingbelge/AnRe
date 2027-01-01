package app.anre

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import app.anre.data.AnreDb
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookKind
import app.anre.data.BookStatus
import app.anre.data.ImportResult
import app.anre.data.Session
import app.anre.data.ShelfBook
import app.anre.data.Shelf
import app.anre.reader.recentBooks
import app.anre.reader.savePosition
import app.anre.ui.HomeRows
import app.anre.ui.LibraryFilter
import app.anre.ui.RuneAward
import app.anre.ui.RuneCounts
import app.anre.ui.importMessage
import app.anre.ui.runeProgress
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.robolectric.annotation.Config

/** Полка «Документы»: что на неё попадает и куда документы не просачиваются. */
@Config(qualifiers = "ru-w411dp-h891dp-420dpi")
class DocumentsTest : UiTest() {
    private fun txt(words: Int = 300) = (1..words).joinToString(" ") { if (it % 40 == 0) "слово$it.\n\n" else "слово$it" }
    private fun book(format: String, words: Int = 500, change: (Book) -> Book = { it }) = change(Book("x", "Файл", format = format, hash = "h", words = words, addedAt = 1))

    @Test fun shortTextFilesAreDocumentsAndBooksAreNot() {
        for (f in listOf("TXT", "DOCX", "ODT", "RTF", "HTML", "MARKDOWN")) assertTrue(book(f).isDocument, f)
        for (f in listOf("FB2", "EPUB", "MOBI", "PDF", "DJVU", "CBZ")) assertFalse(book(f).isDocument, f)
        assertFalse(book("TXT", 60_000).isDocument, "роман в TXT")
        assertFalse(book("HTML") { it.copy(sourceUrl = "https://example.org/fic") }.isDocument, "фанфик с сайта")
        assertFalse(book("DOCX") { it.copy(fandom = "Гарри Поттер") }.isDocument)
        assertFalse(book("TXT") { it.copy(series = "Цикл") }.isDocument)
        assertTrue(book("DOCX") { it.copy(author = "Пользователь") }.isDocument, "автора в DOCX пишет сам Word")
        // Файл из папки ещё не разобран: судим по размеру.
        assertTrue(book("TXT", 0) { it.copy(sizeBytes = 9_000) }.isDocument)
        assertFalse(book("TXT", 0) { it.copy(sizeBytes = 2_000_000) }.isDocument)
        // Решение читателя важнее любых примет.
        assertFalse(book("TXT") { it.copy(kind = BookKind.BOOK) }.isDocument)
        assertTrue(book("EPUB", 90_000) { it.copy(kind = BookKind.DOCUMENT) }.isDocument)
    }

    @Test fun statisticsCountOnlyBooksAndFollowTheMove() {
        val b = importBook()
        val d = importBook(txt(), "Заметки.txt")
        assertTrue(d.isDocument)
        runBlocking {
            app.dao.insertSessions(listOf(Session("1", b.id, 1000, 60_000, 200), Session("2", d.id, 2000, 90_000, 300)))
            app.library.setStatus(d.id, BookStatus.FINISHED)
        }
        var seen: List<Session>? = null
        app.scope.launch { app.sessions.collect { seen = it } }
        fun finished() = runeProgress(runBlocking { app.dao.allBooks() }, seen!!, RuneCounts()).getValue(RuneAward.FEHU)
        fun move(to: BookKind) = runBlocking { app.library.edit(d.id) { it.copy(kind = to) } }
        eventually("считается только книга") { seen?.map { it.id } == listOf("1") }
        assertEquals(0, finished())

        // Файл оказался книгой: прочитанное раньше время возвращается.
        move(BookKind.BOOK)
        eventually("время вернулось") { seen!!.map { it.id }.toSet() == setOf("1", "2") }
        assertEquals(1, finished())

        // Удалённый документ не всплывает в статистике как «удалённая книга».
        move(BookKind.DOCUMENT)
        runBlocking { app.library.delete(d.id) }
        assertEquals(listOf("1"), runBlocking { app.dao.allSessions() }.map { it.id })
    }

    @Test fun documentsStayInRecentButNotAmongBooks() = runBlocking<Unit> {
        val b = importBook()
        val d = importBook(txt(), "Заметки.txt")
        app.savePosition(b, 1, 0, 0, null)
        Thread.sleep(5)
        app.savePosition(d, 0, 1, 0, null)
        val all = app.dao.books().first()
        assertEquals(listOf(d.id, b.id), recentBooks(all, AppSettings(), 5).map { it.id })
        assertEquals(listOf(b.id), HomeRows.of(all, emptyList(), emptyList()).added.map { it.id })

        fun find(f: LibraryFilter, text: String = "", links: Set<Pair<String, String>> = emptySet()) = all.filter { f.matches(it, text, links, 0) }.map { it.id }.toSet()
        assertEquals(setOf(b.id), find(LibraryFilter()))
        assertEquals(setOf(d.id), find(LibraryFilter(documents = true)))
        assertEquals(setOf(d.id), find(LibraryFilter(), "замет"), "поиск находит и документы")
        assertEquals(setOf(d.id), find(LibraryFilter(shelf = "s"), links = setOf("s" to d.id)), "своя полка показывает всё, что на неё поставили")
        assertEquals("В «Документы» добавлено: 1", importMessage(russian(), listOf(ImportResult.Added(d))))
    }
    private fun russian(): Context = app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("ru")) })

    @Test fun choiceSurvivesBackup() = runBlocking<Unit> {
        val d = importBook(txt(), "Рассказ.txt")
        app.library.edit(d.id) { it.copy(kind = BookKind.BOOK) }
        app.dao.save(Shelf("s", "Моя")); app.dao.link(ShelfBook("s", d.id))
        val zip = ByteArrayOutputStream().also { app.backup.export(it, true) }.toByteArray()
        app.library.delete(d.id)
        app.backup.restore(ByteArrayInputStream(zip), false)
        assertEquals(BookKind.BOOK, app.dao.allBooks().single().kind)
    }

    /** Библиотека установленной сейчас версии открывается без потерь. */
    @Test fun secondVersionOfTheBaseGetsTheShelf() = runBlocking<Unit> {
        val schema = Json.parseToJsonElement(File("schemas/app.anre.data.AnreDb/2.json").readText()).jsonObject.getValue("database").jsonObject
        val path = app.getDatabasePath("v2.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            for (e in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = e.getValue("tableName").jsonPrimitive.content
                fun run(sql: String) = db.execSQL(sql.replace("\${TABLE_NAME}", table))
                run(e.getValue("createSql").jsonPrimitive.content)
                e["indices"]?.jsonArray?.forEach { run(it.jsonObject.getValue("createSql").jsonPrimitive.content) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = 2
            val columns = db.rawQuery("SELECT * FROM books LIMIT 0", null).use { it.columnNames.toList() }
            for ((id, format) in listOf("a" to "FB2", "b" to "TXT")) {
                val v = columns.map { c -> when (c) { "id" -> "'$id'"; "format" -> "'$format'"; "status" -> "'READING'"; "progress" -> "0.4"; "ready" -> "1"; "words" -> "900"
                    "seriesIndex", "openedAt", "finishedAt", "checkedAt", "updatedAt", "firstNewChapter" -> "NULL"; "addedAt", "chapters", "chapter" -> "3"
                    "sizeBytes", "chars", "timesRead", "favorite", "rating", "block", "offset", "subscribed", "newChapters", "pending", "cover", "modified" -> "0"; else -> "''" } }
                db.execSQL("INSERT INTO books (${columns.joinToString { "`$it`" }}) VALUES (${v.joinToString()})")
            }
        }
        val db = AnreDb.open(app, "v2.db")
        val books = db.dao().allBooks().associateBy { it.id }
        assertEquals(listOf(BookKind.AUTO, BookKind.AUTO), books.values.map { it.kind })
        assertEquals(listOf(false, true), listOf(books.getValue("a").isDocument, books.getValue("b").isDocument))
        assertEquals(0.4f to 3, books.getValue("b").let { it.progress to it.chapter })
        db.close()
    }

    @Test fun shelfAndSwitchOnTheScreen() {
        runBlocking { importBook(); importBook(fb2("Письма с мыса", chapters = 2), "4.fb2"); importBook(txt(), "Заметки к поездке.txt"); importBook(txt(500), "Договор.txt") }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Свет маяка")
            rule.onNodeWithText("Книги").performClick()
            await("Документы")
            rule.waitUntil(10_000) { shown("Найдено: 2") }
            assertFalse(shown("Договор"))
            shot("documents-books")
            rule.onNodeWithText("Документы").performClick()
            await("Договор")
            assertFalse(shown("Свет маяка"))
            shot("documents-shelf")
            rule.onAllNodesWithText("Договор").onFirst().performClick()
            await("Стоит на полке «Документы»")
            shot("documents-card")
            rule.onNodeWithText("Документ").performClick()
            eventually("файл стал книгой") { runBlocking { app.dao.allBooks() }.single { it.title == "Договор" }.kind == BookKind.BOOK }
        }
    }
}
