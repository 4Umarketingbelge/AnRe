package app.anrune.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Прерывает чтение, как только поток превысил предел. Объявленным размерам верить нельзя. */
class LimitedInputStream(source: InputStream, private val limit: Long, private val onRead: (Int) -> Unit = {}) :
    FilterInputStream(source) {
    private var total = 0L

    private fun count(n: Int) {
        total += n
        if (total > limit) throw BookException(BookError.TOO_LARGE, "more than $limit bytes")
        onRead(n)
    }

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }
    override fun markSupported() = false
}

fun InputStream.readLimited(limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    LimitedInputStream(this, limit).copyTo(out)
    return out.toByteArray()
}

fun InputStream.copyLimited(out: OutputStream, limit: Long): Long = LimitedInputStream(this, limit).copyTo(out)

/** Архив с общим пределом распаковки [total] на всё время работы с ним. */
class SafeZip(file: File, private val total: Long = Limits.UNPACKED) : AutoCloseable {
    private val zip: ZipFile = open(file)
    private var unpacked = 0L
    val names: List<String>
    private val byLowerName: Map<String, ZipEntry>

    init {
        if (zip.size() > Limits.ZIP_ENTRIES) {
            zip.close()
            throw BookException(BookError.TOO_LARGE, "too many entries")
        }
        val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
        names = entries.map { it.name }
        byLowerName = entries.associateBy { it.name.lowercase() }
    }

    fun entry(name: String): ZipEntry? = zip.getEntry(name) ?: byLowerName[name.lowercase()]
    operator fun contains(name: String) = entry(name) != null

    fun open(name: String, limit: Long): InputStream? = entry(name)?.let { e ->
        LimitedInputStream(zip.getInputStream(e), limit) { n ->
            unpacked += n
            if (unpacked > total) throw BookException(BookError.TOO_LARGE, "unpacked size")
        }
    }

    fun bytes(name: String, limit: Long = Limits.TEXT): ByteArray? = open(name, limit)?.use { it.readBytes() }
    fun text(name: String): String? = bytes(name)?.let { TextDecoder.decode(it) }

    override fun close() = zip.close()

    private companion object {
        fun open(file: File): ZipFile = try {
            ZipFile(file)
        } catch (e: ZipException) {
            // Старые архиваторы пишут кириллические имена в CP866.
            try {
                ZipFile(file, charset("IBM866"))
            } catch (_: Exception) {
                throw BookException(BookError.DAMAGED, "broken zip", e)
            }
        } catch (e: IllegalArgumentException) {
            throw BookException(BookError.DAMAGED, "broken zip", e)
        }
    }
}
