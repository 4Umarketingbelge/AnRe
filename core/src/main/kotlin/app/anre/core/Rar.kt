package app.anre.core

import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.RarException
import com.github.junrar.rarfile.FileHeader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Архив RAR любого поколения. Тома и архивы с паролем не поддерживаются. */
class RarFiles(file: File) : AutoCloseable {
    private val rar = guard { Archive(file, ArchiveOptions.builder().maxDictionarySize(MAX_DICTIONARY).build()) }
    private val files: List<FileHeader>
    val names: List<String>
    /** Файлы сжаты одним потоком: чтобы достать десятый, нужно распаковать девять перед ним. */
    val solid: Boolean
    private var next = 0

    init {
        try {
            val all = guard { rar.fileHeaders.filter { !it.isDirectory } }
            if (guard { rar.isEncrypted } || all.any { it.isEncrypted }) throw BookException(BookError.DRM, "password")
            if (all.size > Limits.ZIP_ENTRIES) throw BookException(BookError.TOO_LARGE)
            if (all.isEmpty()) throw BookException(BookError.DAMAGED, "empty rar")
            files = all.filter { !it.isSplitBefore && !it.isSplitAfter }
            names = files.map { it.fileName.replace('\\', '/') }
            solid = files.any { it.isSolid }
        } catch (e: Throwable) { close(); throw e }
    }

    /** Распаковывает файл по номеру в [names]. Сплошной архив отдаёт файлы только по порядку: [skipped] получает пропущенные. */
    fun read(index: Int, skipped: (Int, ByteArray) -> Unit = { _, _ -> }): ByteArray {
        if (solid) {
            if (index < next) throw BookException(BookError.DAMAGED, "solid order")
            while (next < index) { val i = next; val b = unpack(i, keep = BookParser.extension(names[i]) in BookParser.IMAGE_EXT); if (b != null) skipped(i, b) }
        }
        return unpack(index, keep = true)!!
    }

    private fun unpack(i: Int, keep: Boolean): ByteArray? {
        val h = files[i]
        val out = if (keep) ByteArrayOutputStream(h.fullUnpackSize.coerceIn(32, Limits.ASSET).toInt()) else null
        next = i + 1
        guard { rar.extractFile(h, Bounded(out)) }
        return out?.toByteArray()
    }

    override fun close() { runCatching { rar.close() } }

    private class Bounded(private val out: OutputStream?) : OutputStream() {
        private var n = 0L
        private fun count(k: Int) { n += k; if (n > (if (out != null) Limits.ASSET else Limits.UNPACKED)) throw BookException(BookError.TOO_LARGE) }
        override fun write(b: Int) { count(1); out?.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { count(len); out?.write(b, off, len) }
    }

    private fun <T> guard(block: () -> T): T = try { block() } catch (e: BookException) { throw e } catch (e: RarException) {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(9).toList()
        throw causes.filterIsInstance<BookException>().firstOrNull()
            ?: BookException(if (causes.any { it is com.github.junrar.exception.UnsupportedRarEncryptedException || it is com.github.junrar.exception.WrongPasswordException }) BookError.DRM else BookError.DAMAGED, e.javaClass.simpleName, e)
    } catch (e: IOException) { throw BookException(BookError.DAMAGED, "rar", e) } catch (e: RuntimeException) { throw BookException(BookError.DAMAGED, "rar", e) }

    private companion object { val MAX_DICTIONARY = (Runtime.getRuntime().maxMemory() / 3).coerceIn(32L shl 20, 256L shl 20) }
}
