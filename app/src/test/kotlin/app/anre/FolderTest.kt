package app.anre

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Base64
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import app.anre.core.Anchor
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.MoonStyle
import app.anre.data.AnreDb
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.MoonImport
import app.anre.data.ReadMode
import app.anre.reader.ReaderModel
import app.anre.work.PrepareWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import android.os.Bundle

/** Папка с файлами, какой её видит приложение через системное окно выбора. */
class FolderProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(p!!).also { c ->
        val id = DocumentsContract.getDocumentId(uri)
        if (id in broken) throw IllegalStateException("поставщик сломан")
        val dir = File(root, id.removePrefix("root").trimStart('/'))
        for (f in dir.listFiles().orEmpty().sortedBy { it.name }) c.addRow(p.map { col ->
            when (col) {
                Document.COLUMN_DOCUMENT_ID -> "$id/${f.name}"
                Document.COLUMN_DISPLAY_NAME -> f.name
                Document.COLUMN_MIME_TYPE -> if (f.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
                Document.COLUMN_SIZE -> f.length()
                else -> f.lastModified()
            }
        })
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        opened++
        val f = File(root, DocumentsContract.getDocumentId(uri).removePrefix("root/"))
        if (!f.exists()) throw FileNotFoundException(f.path)
        return if (full && 'w' in mode) ParcelFileDescriptor.open(File("/dev/full"), ParcelFileDescriptor.MODE_WRITE_ONLY)
        else ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri): String? = null
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        @Suppress("DEPRECATION") val uri = extras?.getParcelable<Uri>("uri") ?: return null
        val id = DocumentsContract.getDocumentId(uri)
        if (id in broken) throw IllegalStateException("поставщик сломан")
        return when (method) {
            "android:createDocument" -> {
                val name = extras.getString("_display_name")!!
                File(root, "$id/$name".removePrefix("root/")).apply { if (extras.getString("mime_type") == DocumentsContract.Document.MIME_TYPE_DIR) mkdirs() else { parentFile!!.mkdirs(); createNewFile() } }
                Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(tree, "$id/$name")) }
            }
            "android:deleteDocument" -> { File(root, id.removePrefix("root/")).delete(); Bundle() }
            else -> null
        }
    }
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        const val AUTHORITY = "test.folder"
        lateinit var root: File
        @Volatile var opened = 0
        var broken = emptySet<String>()
        /** Место на карте кончилось. */
        var full = false
        fun start(folder: File) {
            Robolectric.buildContentProvider(FolderProvider::class.java).create(ProviderInfo().apply { authority = AUTHORITY })
            root = folder; opened = 0; broken = emptySet(); full = false
        }
        val tree: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
    }
}

/** Добавление книг из папки, подготовка в фоне и перенос из Moon+. */
@RunWith(RobolectricTestRunner::class)
class FolderTest {
    private val app = testApp

    @After fun finish() = app.finish()
    private val dao = app.dao
    private val root = File(app.cacheDir, "sd").apply { mkdirs() }

    @Before fun start() {
        FolderProvider.start(root)
    }

    private fun put(path: String, bytes: ByteArray) = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun put(path: String, text: String) = put(path, text.encodeToByteArray())
    private fun zip(vararg e: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> e.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()
    private suspend fun scan() = app.library.scanFolders(listOf(FolderProvider.tree))!!
    private suspend fun prepareAll() { while (app.library.prepareNext()) Unit }
    private suspend fun one() = dao.allBooks().single()

    private val picture = ByteArrayOutputStream().also { o -> Bitmap.createBitmap(300, 440, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.JPEG, 80, o) }.toByteArray()
    private fun withCover(title: String, chapters: Int = 2) = fb2(title, chapters = chapters)
        .replace("<lang>", "<coverpage><image xmlns:l=\"http://www.w3.org/1999/xlink\" l:href=\"#c.jpg\"/></coverpage><lang>")
        .replace("</FictionBook>", "<binary id=\"c.jpg\" content-type=\"image/jpeg\">" + Base64.encodeToString(picture, Base64.NO_WRAP) + "</binary></FictionBook>")
    private fun epub(title: String) = zip(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="o/c.opf"/></rootfiles></container>""".toByteArray(),
        "o/c.opf" to """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>$title</dc:title><dc:creator>Пётр Орлов</dc:creator><meta name="cover" content="p"/></metadata><manifest><item id="p" href="c.jpg" media-type="image/jpeg"/><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>""".toByteArray(),
        "o/c.jpg" to picture, "o/a.xhtml" to "<html><body><h1>Глава</h1><p>Текст книги «$title».</p></body></html>".toByteArray(),
    )

    /** Большая библиотека: быстро, без падений и без повторов. */
    @Test fun twoThousandBooksAreAddedQuickly() = runBlocking<Unit> {
        val tail = "<!--" + "x".repeat(150_000) + "-->"
        for (i in 0 until 1700) put("Полка ${i % 40}/Автор ${i % 7}/книга $i.fb2", fb2("Книга $i", "Автор${i % 90}", 2, 4) + if (i % 5 == 0) tail else "")
        for (i in 0 until 200) put("epub/$i.epub", epub("Электронная $i"))
        put("архивы/пять.zip", zip(*Array(5) { "в архиве $it.fb2" to fb2("Из архива $it", chapters = 1).toByteArray() }))
        // Копии под другими именами и в других папках, в том числе внутри архива.
        for (i in 0 until 60) File(root, "Полка ${i % 40}/Автор ${i % 7}/книга $i.fb2").copyTo(File(root, "копии/старое имя $i.fb2"))
        put("копии/упаковано.fb2.zip", zip("книга 3.fb2" to File(root, "Полка 3/Автор 3/книга 3.fb2").readBytes()))
        val r = Random(5)
        for (i in 0 until 30) put("мусор/битый $i.epub", byteArrayOf(0x50, 0x4b, 3, 4) + r.nextBytes(3000))
        for (i in 0 until 40) put("мусор/фото $i.jpg", r.nextBytes(500))

        val before = System.nanoTime()
        val s = scan()
        val first = (System.nanoTime() - before) / 1_000_000
        assertEquals(1905, s.added)
        assertEquals(61, s.duplicates)
        assertEquals(30, s.failedCount)
        assertEquals(0, s.lostFolders)
        assertEquals(1905, dao.allBooks().size)
        assertEquals("Электронная 7", dao.allBooks().first { it.fileName == "7.epub" }.title)

        FolderProvider.opened = 0
        val again = System.nanoTime()
        assertEquals(0, scan().added)
        val second = (System.nanoTime() - again) / 1_000_000
        println("Обход 2000 файлов: $first мс, повторный: $second мс, открыто файлов повторно: ${FolderProvider.opened}")
        assertTrue(FolderProvider.opened < 400, "знакомые файлы не читаются заново: ${FolderProvider.opened}")
        assertEquals(1905, dao.allBooks().size)
        assertTrue(first < 60_000, "слишком долго: $first мс")
    }

    /** Одинаковое название — ещё не дубликат: сравнивается содержимое. */
    @Test fun differentTextsWithSameTitleBothStay() = runBlocking<Unit> {
        val long = "x".repeat(200_000)
        put("a.fb2", fb2() + "<!--$long 1-->")
        put("b.fb2", fb2() + "<!--$long 2-->")
        put("c.fb2", fb2() + "<!--$long 1-->")
        val s = scan()
        assertEquals(2 to 1, s.added to s.duplicates)
        // Та же книга, выбранная файлом, тоже узнаётся, хотя первая ещё не скопирована.
        assertTrue(app.library.import(File(root, "a.fb2"), "другое имя.fb2").single() is app.anre.data.ImportResult.Duplicate)
        assertEquals(2, dao.allBooks().size)
    }

    @Test fun preparationKeepsOriginalAndCover() = runBlocking<Unit> {
        val fb = put("вложено/ещё глубже/с обложкой.fb2", withCover("Обложка"))
        val ep = put("книга.epub", epub("Море"))
        put("архив.zip", zip("внутри.fb2" to withCover("Внутри").toByteArray()))
        val bytes = fb.readBytes() to ep.readBytes()
        assertEquals(3, scan().added)
        assertTrue(dao.allBooks().none { it.ready })
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<PrepareWorker>(app).build().doWork())
        val books = dao.allBooks().associateBy { it.title }
        for (b in books.values) {
            assertTrue(b.ready && b.problem.isEmpty(), b.toString())
            assertTrue(b.cover > 0 && app.files.cover(b.id).length() > 0, "обложка «${b.title}»")
            assertTrue(b.words > 0 && b.chapters > 0)
        }
        assertContentEquals(bytes.first, app.files.source(books.getValue("Обложка").id)!!.readBytes())
        assertContentEquals(bytes.second, app.files.source(books.getValue("Море").id)!!.readBytes())
        assertContentEquals(bytes.first, fb.readBytes(), "файл читателя не изменён")
        assertEquals("вложено/ещё глубже", books.getValue("Обложка").folder)
        // Папку можно удалить: книги остаются.
        root.deleteRecursively()
        assertNotNull(ReaderModel.open(app, books.getValue("Внутри").id))
    }

    /** Книгу открывают раньше, чем до неё дошла фоновая работа, — одновременно с ней. */
    @Test fun openingAndBackgroundWorkDoNotCollide() = runBlocking<Unit> {
        repeat(12) { put("$it.fb2", withCover("Том $it")) }
        scan()
        val ids = dao.allBooks().map { it.id }
        (ids.map { id -> async(Dispatchers.Default) { assertNotNull(ReaderModel.open(app, id)) } } + async(Dispatchers.Default) { prepareAll() }).awaitAll()
        assertTrue(dao.allBooks().all { it.ready })
        assertEquals(12, app.files.root.list()!!.size, "временных папок не осталось")
    }

    @Test fun interruptedScanContinues() = runBlocking<Unit> {
        repeat(400) { put("${it % 20}/$it.fb2", fb2("Книга $it", chapters = 1, paragraphs = 2)) }
        val job = launch(Dispatchers.Default) { scan() }
        while (dao.allBooks().size < 60) delay(5)
        job.cancelAndJoin()
        val had = dao.allBooks().size
        assertTrue(app.library.scan.value?.running == false, "состояние не застряло")
        val s = scan()
        assertEquals(400, had + s.added)
        assertEquals(400, dao.allBooks().size)
    }

    /** Работу прерывают в самые разные мгновения: книга либо добавлена целиком, либо её нет совсем. */
    @Test fun stopAtAnyMoment() = runBlocking<Unit> {
        repeat(300) { put("$it.fb2", fb2("Книга $it", chapters = 1, paragraphs = 1)) }
        repeat(60) { n ->
            val job = launch(Dispatchers.Default) { scan() }
            delay(3L + n % 23)
            job.cancelAndJoin()
        }
        scan()
        assertEquals(300, dao.allBooks().size)
        assertEquals(300, dao.allBooks().distinctBy { it.fileName }.size)

        val before = dao.allBooks().map { it.id }.toSet()
        repeat(60) { n ->
            val f = File(app.cacheDir, "one$n.fb2").apply { writeText(fb2("Отдельная $n", chapters = 2)) }
            val job = launch(Dispatchers.Default) { app.library.import(f, f.name) }
            delay(1L + n % 17)
            job.cancelAndJoin()
        }
        val added = dao.allBooks().map { it.id }.toSet() - before
        val folders = app.files.root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.map { it.name }.toSet()
        assertEquals(added, folders - before, "папка без записи занимала бы место, запись без папки не открылась бы")
        added.forEach { app.files.index(app.files.content(it)) }
    }

    @Test fun movedAndMissingFiles() = runBlocking<Unit> {
        val f = put("старое/книга.fb2", fb2())
        scan()
        val id = one().id
        app.library.edit(id) { it.copy(favorite = true) }
        f.delete()
        assertEquals(BookError.MISSING, assertFailsWith<BookException> { app.library.prepare(id) }.error)
        assertEquals(BookError.MISSING.name, one().problem)
        prepareAll() // Недоступная книга не держит очередь.
        put("новое/переехала.fb2", fb2())
        assertEquals(0, scan().duplicates)
        val b = one()
        assertEquals(id, b.id)
        assertTrue(b.favorite && b.problem.isEmpty() && b.folder == "новое")
        assertTrue(app.library.prepare(id).ready)
    }

    @Test fun brokenBooksAndFoldersDoNotStopTheRest() = runBlocking<Unit> {
        put("плохая/тайна.fb2", fb2("Не видно"))
        put("пустая.fb2", "<FictionBook><description><title-info><book-title>Пусто</book-title></title-info></description><body></body></FictionBook>")
        put("хорошая.fb2", fb2("Хорошая"))
        FolderProvider.broken = setOf("root/плохая")
        val s = scan()
        assertEquals(1, s.lostFolders)
        prepareAll()
        assertTrue(dao.allBooks().single { it.title == "Хорошая" }.ready)
        val empty = dao.allBooks().single { it.title != "Хорошая" }
        assertEquals(BookError.EMPTY.name, empty.problem)
        assertEquals(null, dao.nextToPrepare(0))
    }

    @Test fun changedFileUpdatesBookInsteadOfDuplicating() = runBlocking<Unit> {
        val f = put("книга.fb2", fb2(chapters = 3))
        scan(); prepareAll()
        val old = one()
        f.writeText(fb2(chapters = 5)); f.setLastModified(f.lastModified() + 60_000)
        scan()
        assertEquals(old.id, one().id)
        assertEquals(5, one().chapters)
        FolderProvider.opened = 0
        scan()
        assertEquals(0, FolderProvider.opened)
    }

    @Test fun backupCarriesBooksThatAreNotPreparedYet() = runBlocking<Unit> {
        put("а.fb2", fb2("Первая")); put("б.fb2", fb2("Вторая"))
        scan()
        val first = dao.allBooks().first { it.title == "Первая" }
        app.library.transfer(first.id, 0.4f, true)
        val zip = File(app.cacheDir, "backup.zip")
        app.backup.export(Uri.fromFile(zip), true)
        root.deleteRecursively()
        dao.allBooks().forEach { app.library.delete(it.id) }
        val r = app.backup.restore(Uri.fromFile(zip), false)
        assertEquals(2 to 0, r.books to r.skipped)
        prepareAll()
        val b = dao.allBooks().first { it.title == "Первая" }
        assertTrue(b.ready && b.favorite)
        assertEquals(0.4f, b.progress)
        assertNotEquals(Anchor(), b.anchor, "место найдено в тексте")
    }

    @Test fun restoreDoesNotLoseNewerProgress() = runBlocking<Unit> {
        put("а.fb2", fb2("Первая"))
        scan()
        val id = one().id
        val zip = File(app.cacheDir, "backup.zip")
        app.backup.export(Uri.fromFile(zip), true)
        app.library.prepare(id)
        app.library.edit(id) { it.copy(openedAt = System.currentTimeMillis(), progress = 0.7f, chapter = 4, block = 3, status = BookStatus.READING) }
        app.backup.restore(Uri.fromFile(zip), true)
        val b = one()
        assertTrue(b.ready)
        assertEquals(Triple(0.7f, 4, 3), Triple(b.progress, b.chapter, b.block))
    }

    // --- Moon+ ---

    private fun moon(): File {
        val db = File(app.cacheDir, "moon.db").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(db, null).use { d ->
            d.execSQL("CREATE TABLE books (_id INTEGER, book TEXT, filename TEXT, author TEXT, favorite TEXT)")
            for ((t, f, fav) in listOf(Triple("Начатая", "/sdcard/Books/начатая.fb2", "1"), Triple("Готовая", "/sdcard/Books/готовая.fb2", ""), Triple("Здешняя", "/sdcard/Books/здешняя.fb2", ""), Triple("Чужая", "/sdcard/нет.fb2", "")))
                d.execSQL("INSERT INTO books VALUES (1, ?, ?, 'Анна Рунина', ?)", arrayOf(t, f, fav))
        }
        val positions = """<map><string name="/sdcard/Books/начатая.fb2">1700000000000*3@0#12:50.0%</string><string name="/sdcard/Books/готовая.fb2">17*9@0#0:100%</string><string name="/sdcard/Books/здешняя.fb2">17*1@0#0:10%</string></map>"""
        val prefs = """<map><float name="fontSize" value="22.0"/><int name="fontColor" value="-1"/><int name="backgroundColor" value="-16777216"/><boolean name="fontBold" value="false"/></map>"""
        return File(app.cacheDir, "copy.mrpro").apply { writeBytes(zip("com.flyersoft.moonreaderp/1.tag" to db.readBytes(), "com.flyersoft.moonreaderp/2.tag" to positions.toByteArray(), "com.flyersoft.moonreaderp/3.tag" to prefs.toByteArray())) }
    }

    @Test fun moonProgressMovesOnlyToUnreadBooks() = runBlocking<Unit> {
        for (t in listOf("Начатая", "Готовая", "Здешняя")) put("${t.lowercase()}.fb2", fb2(t))
        scan()
        fun List<Book>.of(t: String) = first { it.title == t }
        app.library.edit(dao.allBooks().of("Здешняя").id) { it.copy(openedAt = 5, progress = 0.8f, chapter = 5, status = BookStatus.READING) }
        val plan = app.moon.read(moon())
        assertEquals(3, plan.matches.size)
        assertEquals(listOf("Чужая"), plan.missing)
        assertEquals(2, app.moon.applyBooks(plan))
        assertEquals(0, app.moon.applyBooks(app.moon.read(moon())), "повторный перенос ничего не меняет")
        prepareAll()
        val all = dao.allBooks()
        all.of("Начатая").let { b ->
            assertEquals(BookStatus.READING, b.status); assertEquals(0.5f, b.progress); assertTrue(b.favorite)
            assertTrue(b.chapter in 2..3, "половина шести глав: ${b.anchor}")
            val m = assertNotNull(ReaderModel.open(app, b.id))
            assertEquals(b.anchor, m.position)
        }
        assertEquals(BookStatus.FINISHED, all.of("Готовая").status)
        assertEquals(0.8f to 5, all.of("Здешняя").let { it.progress to it.chapter })
        assertEquals(emptyList(), app.cacheDir.walk().filter { it.name.startsWith("moon") && it.name != "moon.db" && it.isFile }.toList())
    }

    @Test fun moonStyleKeepsPagesAndSafeValues() = runBlocking<Unit> {
        val s = MoonImport.apply(AppSettings(mode = ReadMode.SCROLL), app.moon.read(moon()).style)
        assertEquals(ReadMode.PAGES, s.mode)
        assertEquals(22f, s.type.size)
        assertEquals(400, s.type.weight)
        assertEquals(0xFF000000 to 0xFFFFFFFF, s.pageTheme(s.theme).let { it.paper to it.ink })
        assertEquals(AppSettings(), MoonImport.apply(AppSettings(), MoonStyle()))
        assertFailsWith<BookException> { app.moon.read(file("нет.mrpro", "не копия")) }
    }

    /** Обновление базы не теряет данные: открывается та же версия. */
    @Test fun databaseReopens() = runBlocking<Unit> {
        put("а.fb2", fb2("Первая")); scan()
        assertEquals("Первая", AnreDb.open(app).let { d -> d.dao().allBooks().single().title.also { d.close() } })
    }
}
