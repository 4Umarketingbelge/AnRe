package app.anre

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.anre.core.Query
import app.anre.core.WordIndex
import app.anre.data.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Хранилище: переход на новую версию, указатель слов, копия. */
@RunWith(RobolectricTestRunner::class)
class BaseTest {
    private val app = testApp
    @After fun finish() = app.finish()

    /** База, какой её оставила прошлая версия приложения: по сохранённому описанию, а не по нынешнему коду. */
    private fun oldBase(context: Context, fill: (SQLiteDatabase) -> Unit) {
        val schema = Json.parseToJsonElement(File("schemas/app.anre.data.AnreDb/1.json").readText()).jsonObject.getValue("database").jsonObject
        val file = context.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (e in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = e.getValue("tableName").jsonPrimitive.content
                db.execSQL(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = 1
            fill(db)
        }
    }

    @Test fun libraryOfThePreviousVersionOpensUntouched() = runBlocking<Unit> {
        oldBase(app) { db ->
            val books = db.rawQuery("SELECT * FROM books LIMIT 0", null).use { it.columnNames.toList() }
            for (n in 1..50) {
                val v = books.map { c -> when (c) { "id" -> "'b$n'"; "title" -> "'Книга $n'"; "progress" -> "0.4"; "chapter" -> "7"; "rating" -> "5"; "status" -> "'READING'"; "format" -> "'FB2'"
                    "seriesIndex" -> "2.5"; "openedAt" -> "900$n"; "finishedAt", "checkedAt", "updatedAt", "firstNewChapter" -> "NULL"; "ready" -> "1"; else -> "0" } }
                db.execSQL("INSERT INTO books (${books.joinToString { "`$it`" }}) VALUES (${v.joinToString()})")
            }
            db.execSQL("INSERT INTO notes VALUES ('n1', 'b1', 'WORD', 1, 2, 3, 4, 8, 'маяк', 'маяк — башня с огнём', 1000, 0)")
            db.execSQL("INSERT INTO notes VALUES ('n2', 'b2', 'HIGHLIGHT', 2, 2, 3, 0, 9, 'длинная цитата из книги', 'мысль', 2000, 0)")
            db.execSQL("INSERT INTO shelves VALUES ('s', 'Зимнее')")
            db.execSQL("INSERT INTO shelf_books VALUES ('s', 'b3')")
            db.execSQL("INSERT INTO sessions VALUES ('x', 'b1', 500, 60000, 200)")
            db.execSQL("INSERT INTO feeds VALUES ('https://example.org/opds', 'Каталог', 1, 0, NULL)")
        }
        val db = AnreDb.open(app, "old.db")
        val dao = db.dao()
        assertEquals(50, dao.allBooks().size)
        dao.book("b7")!!.let { assertEquals(listOf("Книга 7", 7, 0.4f, 5, BookStatus.READING, 2.5), listOf(it.title, it.chapter, it.progress, it.rating, it.status, it.seriesIndex)) }
        assertEquals(Note("n1", "b1", NoteKind.WORD, 1, 2, 3, 4, 8, "маяк", "маяк — башня с огнём", 1000, false, 0, 0), dao.allNotes().first { it.id == "n1" })
        assertEquals(listOf(Shelf("s", "Зимнее", "")), dao.allShelves())
        assertEquals("b3", dao.allShelfBooks().single().bookId)
        assertEquals(60_000, dao.allSessions().single().durationMs)
        assertEquals("Каталог", dao.allFeeds().single().title)
        // Новое в этой же базе работает.
        dao.setTraining("n1", 2, 777); assertEquals(2 to 777L, dao.allNotes().first { it.id == "n1" }.let { it.step to it.due })
        dao.save(AudioItem("a", "Запись", parts = "[]", addedAt = 1, bookId = "b1")); assertEquals("a", dao.audioOf("b1")!!.id)
        db.close()
    }

    private suspend fun find(q: String, forms: Boolean = true) = app.library.searchContent(Query(q, forms), app.dao.allBooks()).toList()

    @Test fun searchGoesThroughTheIndex() = runBlocking<Unit> {
        val a = importBook(fb2("Первая", chapters = 8) { c, p, s -> if (c == 6 && p == 4) "Из тумана выплыла каравелла." else s }, "1.fb2")
        val b = importBook(fb2("Вторая", chapters = 3, number = 2), "2.fb2")
        assertTrue(app.files.wordIndex(app.files.content(a.id)).exists())
        find("каравеллы").single().let { assertEquals(a.id to 5, it.book.id to it.anchor.chapter); assertEquals("каравелла", it.snippet.substring(it.match.first, it.match.last + 1)) }
        assertEquals(emptyList(), find("каравелла чайник"), "оба слова должны стоять рядом")
        // Часть слова находится, только когда формы слов выключены.
        assertEquals(1, find("равелл", forms = false).size)
        assertEquals(1, find("каравелла", forms = false).size)
        assertTrue(find("маяк").map { it.book.id }.toSet() == setOf(a.id, b.id))

        // Книги прежней версии приложения указателя не имеют: он появляется сам, а поиск работает и до этого.
        for (x in listOf(a, b)) app.files.wordIndex(app.files.content(x.id)).delete()
        assertTrue(app.library.needsIndex())
        assertEquals(1, find("каравеллой").size)
        app.library.indexAll()
        assertTrue(!app.library.needsIndex())
        assertEquals(1, find("каравеллой").size)
        // Испорченный указатель не прячет находок.
        app.files.wordIndex(app.files.content(a.id)).writeBytes(ByteArray(50))
        assertEquals(1, find("каравеллой").size)
    }

    /** После новой редакции поиск видит новый текст. */
    @Test fun indexFollowsTheText() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 3))
        app.library.offerUpdate(b.id, file("new.fb2", fb2(chapters = 4) { c, p, s -> if (c == 4 && p == 2) "Появилась бригантина." else s }), "new.fb2")
        assertEquals(3, find("бригантина").single().anchor.chapter)
    }

    @Test fun backupKeepsNewThingsAndLeavesOutTheIndex() = runBlocking<Unit> {
        val b = importBook()
        app.dao.save(Note("w", b.id, NoteKind.WORD, 1, 0, 1, 0, 4, "слово", "толкование", 1000, step = 2, due = 5000))
        app.dao.save(Shelf("s", "Длинное", rule = """{"length":"LONG"}"""))
        app.dao.save(AudioItem("a", "Запись", parts = "[]", addedAt = 1, bookId = b.id, part = 1, positionMs = 5555))
        val zip = ByteArrayOutputStream().also { app.backup.export(it, true) }.toByteArray()
        java.util.zip.ZipInputStream(zip.inputStream()).use { z -> assertTrue(generateSequence { z.nextEntry }.none { it.name.endsWith(WordIndex.FILE) }) }
        app.library.delete(b.id); app.dao.deleteAudio("a"); app.dao.deleteShelf("s")
        app.backup.restore(ByteArrayInputStream(zip), false)
        assertEquals(2 to 5000L, app.dao.allNotes().single().let { it.step to it.due })
        assertEquals("""{"length":"LONG"}""", app.dao.allShelves().single().rule)
        assertEquals(5555, app.dao.allAudio().single().positionMs)
        assertTrue(find("маяк").isNotEmpty())
    }
}
