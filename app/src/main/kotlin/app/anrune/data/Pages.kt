package app.anrune.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.anrune.core.BookFormat
import app.anrune.core.BookParser
import app.anrune.core.Limits
import app.anrune.core.SafeZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Книга из готовых страниц: PDF или комикс. */
interface PageSource : AutoCloseable {
    val count: Int
    suspend fun render(page: Int, width: Int): Bitmap?
}

fun openPages(file: File, format: BookFormat, cache: File): PageSource =
    if (format == BookFormat.PDF) PdfPages(file) else ComicPages(file, cache)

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

    override fun close() {
        if (mutex.tryLock()) try { if (!closed) { closed = true; renderer.close() } } finally { mutex.unlock() }
        else Thread { kotlinx.coroutines.runBlocking { mutex.withLock { if (!closed) { closed = true; renderer.close() } } } }.start()
    }
}

private class ComicPages(file: File, private val cache: File) : PageSource {
    private val zip = SafeZip(file, Long.MAX_VALUE)
    private val names = zip.names
        .filter { BookParser.extension(it) in BookParser.IMAGE_EXT && !it.startsWith("__MACOSX") }
        .sortedWith(naturalOrder)
    private val mutex = Mutex()
    override val count = names.size

    override suspend fun render(page: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        val name = names.getOrNull(page) ?: return@withContext null
        val temp = File.createTempFile("page", ".img", cache)
        try {
            mutex.withLock { zip.bytes(name, Limits.ASSET) }?.let(temp::writeBytes)
            BookFiles.decode(temp, width)
        } finally {
            temp.delete()
        }
    }

    override fun close() = zip.close()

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
