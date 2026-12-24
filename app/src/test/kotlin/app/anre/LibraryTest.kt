package app.anre

import android.graphics.Bitmap
import android.graphics.Color
import app.anre.core.BookError
import app.anre.core.Query
import app.anre.data.AnreDb
import app.anre.data.BookStatus
import app.anre.data.ImportResult
import app.anre.data.NetworkDisabled
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.Session
import app.anre.data.Shelf
import app.anre.data.ShelfBook
import app.anre.data.UpdateResult
import app.anre.reader.savePosition
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    private val app = testApp

    @After fun finish() = app.finish()
    private val dao = app.dao

    private fun note(book: String, chapter: Int, block: Int, quote: String, comment: String = "") =
        Note("n$chapter.$block", book, NoteKind.HIGHLIGHT, 1, chapter, block, 0, quote.length, quote, comment, 1000L + block)

    /** Место в главе: абзац по его началу. */
    private fun block(book: String, chapter: Int, start: String) =
        app.files.chapter(app.files.content(book), chapter).blocks.indexOfFirst { it.text.startsWith(start) }

    /** Книга импортируется без сети, а повторный файл не создаёт дубль. */
    @Test fun importsOfflineAndSkipsDuplicateFile() = runBlocking<Unit> {
        val b = importBook()
        assertEquals("Свет маяка", b.title)
        assertEquals("Анна Рунина", b.author)
        assertEquals("Северные маяки", b.series)
        assertEquals(6, b.chapters)
        assertTrue(app.files.source(b.id)!!.exists())
        val again = app.library.import(file("copy.fb2", fb2()), "copy.fb2").single()
        assertEquals(b.id, assertIs<ImportResult.Duplicate>(again).book.id)
        assertEquals(1, dao.allBooks().size)
    }

    /** Повреждённый файл не оставляет следов в библиотеке. */
    @Test fun damagedFileLeavesNoTrace() = runBlocking<Unit> {
        val broken = File(app.cacheDir, "x.epub").apply { writeBytes(byteArrayOf(0x50, 0x4b, 3, 4) + ByteArray(200) { it.toByte() }) }
        assertIs<ImportResult.Failed>(app.library.import(broken, "x.epub").single())
        val mobi = File(app.cacheDir, "x.mobi").apply { writeBytes(ByteArray(60) + "BOOKMOBI".encodeToByteArray() + ByteArray(100)) }
        assertEquals(BookError.DAMAGED, assertIs<ImportResult.Failed>(app.library.import(mobi, "x.mobi").single()).error)
        val doc = File(app.cacheDir, "x.doc").apply { writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(600)) }
        assertEquals(BookError.UNSUPPORTED, assertIs<ImportResult.Failed>(app.library.import(doc, "x.doc").single()).error)
        assertEquals(0, dao.allBooks().size)
        assertEquals(emptyList(), app.files.root.list()!!.toList())
    }

    /** Архив раскладывается на отдельные книги. */
    @Test fun archiveSplitsIntoBooks() = runBlocking<Unit> {
        val zip = File(app.cacheDir, "b.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            listOf("Один", "Два").forEach { z.putNextEntry(ZipEntry("dir/$it.fb2")); z.write(fb2(it, chapters = 1).encodeToByteArray()); z.closeEntry() }
        }
        assertEquals(2, app.library.import(zip, "b.zip").count { it is ImportResult.Added })
        assertEquals(setOf("Один", "Два"), dao.allBooks().map { it.title }.toSet())
    }

    /** Позиция переживает перезапуск. */
    @Test fun positionSurvivesRestart() = runBlocking<Unit> {
        val b = importBook()
        app.savePosition(b, 3, 7, 12, app.files.chapter(app.files.content(b.id), 3))
        // Вторая копия базы читает файл с диска, как после запуска приложения.
        val reopened = AnreDb.open(app).dao().book(b.id)!!
        assertEquals(listOf(3, 7, 12), listOf(reopened.chapter, reopened.block, reopened.offset))
        assertEquals("Глава 4", reopened.chapterTitle)
        assertTrue(reopened.progress in 0.5f..0.7f, "${reopened.progress}")
        assertTrue(reopened.excerpt.isNotEmpty())
    }

    /** Дописанные главы принимаются сразу, место сохраняется. */
    @Test fun appendedChaptersAreAcceptedAndPositionKept() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 3))
        app.savePosition(b, 1, 5, 0, null)
        val r = app.library.offerUpdate(b.id, file("n.fb2", fb2(chapters = 5)), "n.fb2")
        assertEquals(2, assertIs<UpdateResult.Appended>(r).count)
        val now = dao.book(b.id)!!
        assertEquals(5, now.chapters)
        assertEquals(3, now.firstNewChapter)
        assertEquals(1 to 5, now.chapter to now.block)
        assertEquals(UpdateResult.Same, app.library.offerUpdate(b.id, file("n.fb2", fb2(chapters = 5)), "n.fb2"))
    }

    /** Переписанная редакция ждёт решения, заметки переезжают вслед за текстом. */
    @Test fun rewrittenEditionWaitsAndNotesFollowText() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 3))
        val at = block(b.id, 1, "Абзац 2.10.")
        val gone = block(b.id, 1, "Абзац 2.4.")
        dao.saveNotes(listOf(note(b.id, 1, at, "Абзац 2.10.", "важно"), note(b.id, 1, gone, "Абзац 2.4.")))
        app.savePosition(b, 1, at, 0, app.files.chapter(app.files.content(b.id), 1))
        val edited = fb2(chapters = 3) { c, p, s -> if (c == 2 && p == 4) null else if (c == 2 && p == 2) "$s</p><p>Вставка один.</p><p>Вставка два.</p><p>Вставка три." else s }

        val r = app.library.offerUpdate(b.id, file("e.fb2", edited), "e.fb2")
        assertEquals(1, assertIs<UpdateResult.NeedsReview>(r).diff.changed.size)
        assertTrue(dao.book(b.id)!!.pending)
        assertEquals(at, block(b.id, 1, "Абзац 2.10."), "до согласия текст прежний")

        app.library.acceptPending(b.id)
        val moved = block(b.id, 1, "Абзац 2.10.")
        assertEquals(at + 2, moved)
        val notes = dao.notesList(b.id).associateBy { it.quote }
        assertEquals(moved, notes["Абзац 2.10."]!!.block)
        assertEquals("важно", notes["Абзац 2.10."]!!.comment)
        assertTrue(notes["Абзац 2.4."]!!.detached, "заметка к удалённому абзацу сохраняется с пометкой")
        dao.book(b.id)!!.let { assertEquals(moved, it.block); assertFalse(it.pending) }
        assertTrue(app.files.previous(b.id).exists())
    }

    /** Отказ от новой редакции ничего не меняет. */
    @Test fun rejectedEditionChangesNothing() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 2))
        app.library.offerUpdate(b.id, file("e.fb2", fb2(chapters = 2) { _, p, s -> if (p == 3) "Другое." else s }), "e.fb2")
        app.library.rejectPending(b.id)
        assertFalse(app.files.pending(b.id).exists())
        assertTrue(block(b.id, 0, "Абзац 1.3.") > 0)
    }

    /** Копия восстанавливает книги, заметки, позиции и полки на чистом устройстве. */
    @Test fun backupRestoresEverythingOnCleanDevice() = runBlocking<Unit> {
        val b = importBook()
        app.savePosition(b, 2, 4, 3, app.files.chapter(app.files.content(b.id), 2))
        dao.save(note(b.id, 2, 4, "цитата", "мысль"))
        dao.save(Shelf("s", "Зимнее")); dao.link(ShelfBook("s", b.id))
        dao.insertSessions(listOf(Session("x", b.id, 1000, 60_000, 200)))
        val before = dao.book(b.id)!!
        val out = ByteArrayOutputStream().also { app.backup.export(it, true) }.toByteArray()

        app.library.delete(b.id); dao.clearSessions(); dao.deleteShelf("s")
        assertTrue(dao.allNotes().isEmpty() && !app.files.dir(b.id).exists())

        val r = app.backup.restore(out.inputStream(), false)
        assertEquals(1, r.books); assertEquals(1, r.notes)
        assertEquals(before, dao.book(b.id))
        assertEquals("мысль", dao.notesList(b.id).single().comment)
        assertEquals(1, dao.allShelfBooks().size)
        assertEquals(1, dao.allSessions().size)
        assertTrue(app.files.chapters(app.files.content(b.id)).size == 6)

        val twice = app.backup.restore(out.inputStream(), false)
        assertEquals(0 to 0, twice.books to twice.notes)
        assertEquals(1, dao.allSessions().size)
    }

    /** Восстановление оставляет более позднюю позицию. */
    @Test fun restoreKeepsLaterPosition() = runBlocking<Unit> {
        val b = importBook()
        app.savePosition(b, 1, 0, 0, null)
        val old = ByteArrayOutputStream().also { app.backup.export(it, false) }.toByteArray()
        Thread.sleep(5)
        app.savePosition(b, 4, 0, 0, null)
        app.backup.restore(old.inputStream(), false)
        assertEquals(4, dao.book(b.id)!!.chapter)
    }

    /** Чужой архив с выходом из папки отвергается. */
    @Test fun archiveEscapingFolderIsRejected() = runBlocking<Unit> {
        val evil = ByteArrayOutputStream()
        ZipOutputStream(evil).use { it.putNextEntry(ZipEntry("books/../../../evil.txt")); it.write(1); it.closeEntry() }
        assertFailsWith<app.anre.core.BookException> { app.backup.restore(evil.toByteArray().inputStream(), false) }
        assertFalse(File(app.filesDir.parentFile, "evil.txt").exists())
        assertTrue(app.files.root.list()!!.isEmpty())
    }

    /** Объединение дублей сохраняет заметки обеих копий. */
    @Test fun mergeKeepsNotesOfBothCopies() = runBlocking<Unit> {
        val a = importBook(fb2(chapters = 2))
        val b = importBook(fb2(chapters = 2) { c, p, s -> if (c == 1 && p == 1) "Предисловие.</p><p>$s" else s }, "other.fb2")
        dao.save(note(b.id, 0, block(b.id, 0, "Абзац 1.5."), "Абзац 1.5."))
        assertEquals(1, app.library.duplicates().size)
        app.library.merge(a, b)
        assertNull(dao.book(b.id))
        val n = dao.notesList(a.id).single()
        assertEquals(block(a.id, 0, "Абзац 1.5."), n.block)
        assertFalse(n.detached)
    }

    /** Поиск по содержимому находит словоформу. */
    @Test fun contentSearchFindsWordForms() = runBlocking<Unit> {
        val b = importBook()
        val hits = app.library.searchContent(Query("маяк", wordForms = true), listOf(b)).toList()
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.first().snippet.contains("маяку"))
    }

    /** Отметка о прочтении считает перечитывания. */
    @Test fun finishingCountsRereads() = runBlocking<Unit> {
        val b = importBook()
        repeat(2) { app.library.setStatus(b.id, BookStatus.FINISHED); app.library.setStatus(b.id, BookStatus.REREADING) }
        assertEquals(2, dao.book(b.id)!!.timesRead)
        assertNotNull(dao.book(b.id)!!.finishedAt)
    }

    /** Без разрешения запросов в сеть нет. */
    @Test fun noRequestsWithoutPermission() = runBlocking<Unit> {
        assertFailsWith<NetworkDisabled> { app.sources.importUrl("https://example.org/book.fb2") }
    }

    /** Комикс импортируется постранично с обложкой. */
    @Test fun comicIsImportedByPages() = runBlocking<Unit> {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val cbz = File(app.cacheDir, "c.cbz")
        ZipOutputStream(cbz.outputStream()).use { z -> listOf("10.png", "2.png", "1.png").forEach { z.putNextEntry(ZipEntry(it)); z.write(png); z.closeEntry() } }
        val b = assertIs<ImportResult.Added>(app.library.import(cbz, "c.cbz").single()).book
        assertEquals(3, b.chapters)
        assertTrue(b.cover > 0 && app.files.cover(b.id).exists())
    }
}
