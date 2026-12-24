package app.anre.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.anre.core.BookException
import app.anre.core.BookFormat
import app.anre.core.BookParser
import app.anre.core.DjVu
import app.anre.core.Limits
import app.anre.core.RarFiles
import app.anre.core.Raster
import app.anre.core.SafeZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Книга из готовых страниц: PDF, DJVU или комикс. */
interface PageSource : AutoCloseable {
    val count: Int
    suspend fun render(page: Int, width: Int): Bitmap?
}

fun openPages(file: File, format: BookFormat, cache: File): PageSource =
    when (format) {
        BookFormat.PDF -> PdfPages(file)
        BookFormat.DJVU -> DjVuPages(file)
        else -> ComicPages(file, format == BookFormat.CBR, cache)
    }

/** Закрывает книгу, не дожидаясь на главном потоке страницы, которая ещё рисуется. */
private fun finish(mutex: Mutex, close: () -> Unit) {
    if (mutex.tryLock()) try { close() } finally { mutex.unlock() }
    else Thread { runBlocking { mutex.withLock { close() } } }.start()
}

private class DjVuPages(file: File) : PageSource {
    private val book = DjVu(file) { b ->
        BitmapFactory.decodeByteArray(b, 0, b.size)?.let { p -> Raster(p.width, p.height, IntArray(p.width * p.height).also { p.getPixels(it, 0, p.width, 0, 0, p.width, p.height) }) }
    }
    private val mutex = Mutex()
    private var closed = false
    override val count = book.count

    override suspend fun render(page: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock { if (closed || page !in 0 until count) null else book.render(page, width) }
            ?.let { Bitmap.createBitmap(it.pixels, it.width, it.height, Bitmap.Config.ARGB_8888) }
    }

    override fun close() = finish(mutex) { if (!closed) { closed = true; book.close() } }
}

private class PdfPages(file: File) : PageSource {
    private val renderer: PdfRenderer
    private val mutex = Mutex()
    private var closed = false

    init {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    }

    override val count = renderer.pageCount

    // PdfRenderer допускает только одну открытую страницу.
    override suspend fun render(page: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || page !in 0 until count) return@withLock null
            renderer.openPage(page).use { p ->
                val h = (width.toLong() * p.height / p.width).toInt().coerceIn(1, width * 4)
                Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    override fun close() = finish(mutex) { if (!closed) { closed = true; renderer.close() } }
}

private class ComicPages(private val file: File, rar: Boolean, private val cache: File) : PageSource {
    private val zip = if (rar) null else SafeZip(file, Long.MAX_VALUE)
    private var rar = if (rar) RarFiles(file) else null
    private val stored = zip?.names?.toList() ?: this.rar!!.names
    private val names = stored
        .filter { BookParser.extension(it) in BookParser.IMAGE_EXT && !it.startsWith("__MACOSX") && !it.substringAfterLast('/').startsWith(".") }
        .sortedWith(naturalOrder)
    /** Сплошной RAR читается только подряд, поэтому пройденные страницы остаются здесь до закрытия книги. */
    private val passed = if (this.rar?.solid == true) File(cache, "import/pages-" + UUID.randomUUID()).apply { mkdirs() } else null
    private val mutex = Mutex()
    private var closed = false
    override val count = names.size

    override suspend fun render(page: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        val name = names.getOrNull(page) ?: return@withContext null
        val temp = File.createTempFile("page", ".img", File(cache, "import").apply { mkdirs() })
        try {
            mutex.withLock { if (closed) null else bytes(name) }?.let(temp::writeBytes)
            BookFiles.decode(temp, width)
        } finally {
            temp.delete()
        }
    }

    private fun bytes(name: String): ByteArray? {
        val r = rar ?: return zip!!.bytes(name, Limits.ASSET)
        val i = stored.indexOf(name)
        if (passed == null) return r.read(i)
        val kept = File(passed, "$i")
        if (kept.exists()) return kept.readBytes()
        fun keep(n: Int, b: ByteArray) { File(passed, "$n.part").also { it.writeBytes(b) }.renameTo(File(passed, "$n")) }
        return try { r.read(i, ::keep).also { keep(i, it) } } catch (e: BookException) {
            // Испорченная страница сбивает весь поток: начинаем архив заново, чтобы открылись хотя бы страницы до неё.
            runCatching { r.close() }
            rar = RarFiles(file)
            throw e
        }
    }

    override fun close() = finish(mutex) { if (!closed) { closed = true; zip?.close(); rar?.close(); passed?.deleteRecursively() } }

    private companion object {
        /** «page10» после «page9». */
        val naturalOrder = Comparator<String> { a, b ->
            val re = Regex("""\d+|\D+""")
            val x = re.findAll(a.lowercase()).map { it.value }.toList()
            val y = re.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val n = x[i].toBigIntegerOrNull()
                val m = y[i].toBigIntegerOrNull()
                val c = if (n != null && m != null) n.compareTo(m) else x[i].compareTo(y[i])
                if (c != 0) return@Comparator c
            }
            x.size - y.size
        }
    }
}
