package app.anre

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.core.DataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import app.anre.core.BookException
import app.anre.data.AnreDb
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookFiles
import app.anre.data.BookKind
import app.anre.data.BookStatus
import app.anre.data.Library
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.Session
import app.anre.data.Sync
import app.anre.data.SettingsSerializer
import app.anre.data.SyncMerge
import app.anre.data.SyncPlace
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Телефон и планшет обмениваются через один файл в облаке. */
class SyncTest : UiTest() {
    private val cloud = File(app.cacheDir, "cloud").apply { mkdirs() }
    private val shared = File(cloud, "AnRe-sync.anre")
    private var clock = 1_000_000L

    @Before fun start() { FolderProvider.start(cloud); shared.writeBytes(ByteArray(0)) }
    private val uri get() = android.provider.DocumentsContract.buildDocumentUriUsingTree(FolderProvider.tree, "root/AnRe-sync.anre")

    /** Отдельное устройство: своя база, свои файлы, свои настройки. */
    private inner class Device(name: String) {
        val dir = File(app.cacheDir, "device-$name").apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(app as Context, AnreDb::class.java).allowMainThreadQueries().build()
        val dao = db.dao()
        val settings = DataStoreFactory.create(SettingsSerializer) { File(dir, "settings.json") }
        val library = Library(app, dao, BookFiles(dir, dir))
        val sync = Sync(app, library, settings, dir)

        suspend fun put(title: String, hash: String, opened: Long? = null, chapter: Int = 0, status: BookStatus = BookStatus.NEW, author: String = "Автор", mark: String = "", url: String = ""): Book {
            val b = Book(UUID.randomUUID().toString(), title, author, format = "FB2", hash = hash, mark = mark, sourceUrl = url, chapters = 20, addedAt = 10, openedAt = opened, chapter = chapter, progress = chapter / 12f, status = status)
            dao.insert(b)
            return b
        }
        suspend fun book(title: String = "Маяк") = dao.allBooks().single { it.title == title }
        suspend fun read(chapter: Int, title: String = "Маяк") { clock += 1000; val b = book(title); dao.setPosition(b.id, chapter, 0, 0, "", "Глава", chapter / 12f, clock) }
        suspend fun note(id: String, text: String, title: String = "Маяк") = dao.save(Note(id, book(title).id, NoteKind.HIGHLIGHT, 0, 1, 1, 0, 3, "цитата", text, clock))
        suspend fun connect() { settings.updateData { it.copy(syncFile = uri.toString()) }; go() }
        suspend fun go() { clock += 1000; assertTrue(sync.run { clock }, settings.data.first().syncProblem) }
        suspend fun problem() = settings.data.first().syncProblem
    }

    private val phone by lazy { Device("phone") }
    private val tablet by lazy { Device("tablet") }

    @Test fun placeStatusNotesAndWordsTravel() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3, BookStatus.READING); tablet.put("Маяк", "h1")
        phone.note("n1", "мысль")
        phone.dao.insertSessions(listOf(Session("s1", phone.book().id, 400, 60_000, 200)))
        phone.connect(); tablet.connect()
        tablet.book().let { assertEquals(3 to BookStatus.READING, it.chapter to it.status) }
        assertEquals(tablet.book().id, tablet.dao.allNotes().single().bookId)
        assertEquals(tablet.book().id, tablet.dao.allSessions().single().bookId)

        tablet.read(7); tablet.note("n1", "другая мысль"); tablet.note("n2", "ещё")
        tablet.dao.update(tablet.book().copy(rating = 5, favorite = true))
        tablet.go(); phone.go()
        phone.book().let { assertEquals(listOf(7, 5, true), listOf(it.chapter, it.rating, it.favorite)) }
        assertEquals(listOf("другая мысль", "ещё"), phone.dao.allNotes().sortedBy { it.id }.map { it.comment })

        phone.dao.deleteNote("n1"); phone.go(); tablet.go(); phone.go()
        assertEquals(listOf("n2"), tablet.dao.allNotes().map { it.id })
        assertEquals(listOf("n2"), phone.dao.allNotes().map { it.id })
    }

    /** Файл, перенесённый в документы на телефоне, уходит туда и на планшете, а прежняя версия приложения решения не отменяет. */
    @Test fun documentShelfIsShared() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3); tablet.put("Маяк", "h1", 400, 1)
        phone.connect(); tablet.connect(); phone.go(); tablet.go()
        phone.dao.update(phone.book().copy(kind = BookKind.DOCUMENT)); phone.go(); tablet.go()
        assertEquals(BookKind.DOCUMENT, tablet.book().kind)
        // Оценка с устройства, где о документах ещё не знают.
        tablet.dao.update(tablet.book().copy(rating = 4, kind = BookKind.AUTO)); tablet.go(); phone.go()
        assertEquals(4 to BookKind.DOCUMENT, phone.book().let { it.rating to it.kind })
        tablet.dao.update(tablet.book().copy(kind = BookKind.BOOK)); tablet.go(); phone.go()
        assertEquals(BookKind.BOOK, phone.book().kind)
    }

    /** Ничего не изменилось — файл не переписывается, облако не тревожим. */
    @Test fun quietWhenNothingChanged() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3); phone.connect(); phone.go()
        val was = shared.readBytes(); shared.setLastModified(5000)
        phone.go()
        assertTrue(was.contentEquals(shared.readBytes()))
        assertEquals(5000, shared.lastModified())
    }

    @Test fun readingApartKeepsTheFartherPlaceAndGoingBackStillWorks() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3); tablet.put("Маяк", "h1", 400, 1)
        phone.connect(); tablet.connect(); phone.go()
        // Оба читали без связи; планшет позже, но отстал.
        phone.read(12); tablet.read(4)
        phone.go(); tablet.go(); phone.go()
        assertEquals(12, tablet.book().chapter); assertEquals(12, phone.book().chapter)
        // Вернуться назад нарочно можно: здесь читатель уже знал о главе 12.
        tablet.read(2); tablet.go(); phone.go()
        assertEquals(2, phone.book().chapter)
    }

    /** Один записал поверх другого: потерянное доходит следующим обменом. */
    @Test fun lostWriteComesBack() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3); tablet.put("Маяк", "h1"); phone.connect(); tablet.connect()
        val before = shared.readBytes()
        phone.note("n1", "с телефона"); phone.go()
        shared.writeBytes(before)
        tablet.note("n2", "с планшета"); tablet.go()
        phone.go(); tablet.go()
        for (d in listOf(phone, tablet)) assertEquals(listOf("n1", "n2"), d.dao.allNotes().map { it.id }.sorted())
    }

    @Test fun deletedBookStaysOnOtherDeviceAndReturnsWithItsPlace() = runBlocking<Unit> {
        val a = phone.put("Маяк", "h1", 500, 9, BookStatus.READING); phone.note("n1", "мысль"); tablet.put("Маяк", "h1")
        phone.connect(); tablet.connect()
        phone.dao.deleteBook(a.id); phone.dao.deleteNotesOf(a.id)
        phone.go(); tablet.go()
        assertEquals(9, tablet.book().chapter); assertEquals(1, tablet.dao.allNotes().size)
        phone.put("Маяк", "h1"); phone.go()
        assertEquals(9, phone.book().chapter); assertEquals("мысль", phone.dao.allNotes().single().comment)
        assertEquals(9, tablet.book().chapter)
    }

    @Test fun booksAreRecognisedByContentLinkOrName() = runBlocking<Unit> {
        phone.put("По отпечатку", "x", 500, 1, mark = "m1"); tablet.put("Переименована", "", mark = "m1")
        phone.put("Фанфик", "a", 500, 2, url = "https://site/1"); tablet.put("Фанфик!", "b", url = "https://site/1")
        phone.put("Ёлка", "c", 500, 3); tablet.put("елка", "d")
        phone.put("Двойник", "e", 500, 4); tablet.put("Двойник", "f"); tablet.put("Двойник", "g")
        phone.put("Чужая", "z", 500, 5)
        phone.connect(); tablet.connect()
        val t = tablet.dao.allBooks()
        assertEquals(1, t.single { it.title == "Переименована" }.chapter)
        assertEquals(2, t.single { it.title == "Фанфик!" }.chapter)
        assertEquals(3, t.single { it.title == "елка" }.chapter)
        assertTrue(t.filter { it.title == "Двойник" }.all { it.chapter == 0 }, "неясно, какой из двух — не трогаем")
        assertEquals(5, t.size, "книги сами не появляются")
    }

    @Test fun oldLibraryDoesNotOverrideFreshData() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 90_000, 15, BookStatus.FINISHED)
        tablet.put("Маяк", "h1", 100, 2, BookStatus.READING)
        phone.connect(); tablet.connect(); phone.go()
        for (d in listOf(phone, tablet)) assertEquals(15 to BookStatus.FINISHED, d.book().let { it.chapter to it.status })
    }

    @Test fun foreignCutAndMissingFiles() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3)
        shared.writeText("важный документ")
        assertFailsWith<BookException> { phone.sync.connect(uri) }
        assertEquals("", phone.settings.data.first().syncFile)
        phone.settings.updateData { it.copy(syncFile = uri.toString()) }
        assertFalse(phone.sync.run()); assertEquals("FOREIGN", phone.problem())
        assertEquals("важный документ", shared.readText())
        shared.writeBytes(ByteArray(0)); phone.go()
        // Запись оборвалась на середине: файл собирается заново из того, что помнят устройства.
        shared.writeBytes(shared.readBytes().copyOf(40)); phone.go()
        tablet.put("Маяк", "h1"); tablet.connect()
        assertEquals(3, tablet.book().chapter)
        shared.delete()
        assertFalse(phone.sync.run()); assertEquals("ACCESS", phone.problem())
        FolderProvider.full = true; shared.writeBytes(ByteArray(0))
        assertFalse(phone.sync.run()); assertEquals("FAILED", phone.problem())
        FolderProvider.full = false; phone.go(); assertEquals("", phone.problem())
    }

    /** Очищенная статистика не возвращается с другого устройства. */
    @Test fun clearedStatisticsStayCleared() = runBlocking<Unit> {
        phone.put("Маяк", "h1", 500, 3); tablet.put("Маяк", "h1")
        phone.dao.insertSessions(listOf(Session("s1", phone.book().id, 400, 60_000, 200)))
        phone.connect(); tablet.connect()
        tablet.dao.clearSessions(); tablet.go(); phone.go(); tablet.go()
        assertEquals(0, phone.dao.allSessions().size + tablet.dao.allSessions().size)
    }

    /** Случайные действия на трёх устройствах с потерянными записями: в конце у всех одно и то же. */
    @Test fun threeDevicesAlwaysAgree() = runBlocking<Unit> {
        val r = Random(7)
        val all = listOf(phone, tablet, Device("third"))
        for (d in all) { for (i in 1..4) d.put("К$i", "h$i"); d.connect() }
        repeat(250) { step ->
            val d = all[r.nextInt(3)]
            val t = "К${1 + r.nextInt(4)}"
            when (r.nextInt(8)) {
                0, 1 -> d.read(1 + r.nextInt(19), t)
                2 -> d.note("n$step", "текст $step", t)
                3 -> d.dao.allNotes().randomOrNull(r)?.let { d.dao.save(it.copy(comment = "правка $step")) }
                4 -> d.dao.allNotes().randomOrNull(r)?.let { d.dao.deleteNote(it.id) }
                5 -> d.library.setStatus(d.book(t).id, BookStatus.entries.random(r))
                6 -> d.go()
                else -> { val was = shared.readBytes(); d.go(); if (r.nextInt(4) == 0) shared.writeBytes(was) }
            }
        }
        repeat(2) { all.forEach { it.go() } }
        fun Device.view() = runBlocking {
            val names = dao.allBooks().associate { it.id to it.title }
            dao.allBooks().map { listOf(it.title, it.chapter, it.status, it.timesRead) }.sortedBy { it.toString() } to dao.allNotes().map { it.copy(bookId = names.getValue(it.bookId)) }.sortedBy { it.id }
        }
        assertTrue(phone.view().second.isNotEmpty())
        for (d in all) assertEquals(phone.view(), d.view())
    }

    @Test fun fartherIsSymmetric() {
        val r = Random(1)
        repeat(3000) {
            fun p() = SyncPlace(r.nextInt(5), 0, 0, progress = r.nextInt(5) / 5f, at = r.nextLong(1, 9), base = r.nextLong(0, 9))
            val a = p(); val b = p()
            assertEquals(SyncMerge.farther(a, b), SyncMerge.farther(b, a))
        }
    }

    @Test fun bigLibraryIsFast() = runBlocking<Unit> {
        for (d in listOf(phone, tablet)) for (i in 1..2000) d.dao.insert(Book(UUID.randomUUID().toString(), "Книга $i", "Автор ${i % 50}", format = "FB2", hash = "h$i", chapters = 9, addedAt = 1, openedAt = 5L, chapter = 1))
        for (i in 1..3000) phone.dao.save(Note("n$i", phone.dao.byHash("h${1 + i % 2000}")!!.id, NoteKind.HIGHLIGHT, 0, 1, 1, 0, 3, "цитата $i", "мысль", 1))
        val from = System.nanoTime()
        phone.connect(); tablet.connect()
        assertEquals(3000, tablet.dao.allNotes().size)
        assertTrue(System.nanoTime() - from < 20_000_000_000, "обмен занял ${(System.nanoTime() - from) / 1_000_000} мс")
        assertTrue(shared.length() < 1_000_000)
    }

    /** Открытую книгу не дёргаем, но о другом месте говорим. */
    @Test fun openBookMovesOnlyWithReader() = runBlocking<Unit> {
        val b = importBook(fb2("Маяк", chapters = 12, paragraphs = 40))
        tablet.dao.insert(app.dao.book(b.id)!!.copy(id = UUID.randomUUID().toString()))
        app.settings.updateData { it.copy(syncFile = uri.toString()) }
        clock = System.currentTimeMillis() + 60_000
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Глава 1")
            tablet.read(8, b.title); tablet.connect()
            assertTrue(app.sync.run())
            eventually("переход к месту с планшета") { current(b).chapter == 8 }
            // Место записано раньше, чем свёрстана глава: листать можно, только когда она на экране.
            await("Абзац 9.1.")
            tablet.read(10, b.title); tablet.go()
            it.onActivity { a -> a.onVolume?.invoke(false) }
            eventually("страница перевёрнута") { current(b).let { x -> x.block > 0 || x.offset > 0 } }
            assertTrue(app.sync.run())
            await("Другое место")
            shot("65-other-place")
            rule.onNodeWithText("Перейти").performClick()
            eventually("перешли") { current(b).chapter == 10 }
        }
    }
}
