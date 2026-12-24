package app.anre.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Архив, из которого можно доставать отдельные файлы. */
interface ZipSource {
    val names: List<String>
    operator fun contains(name: String): Boolean
    fun open(name: String, limit: Long): InputStream?
    fun bytes(name: String, limit: Long = Limits.TEXT): ByteArray? = open(name, limit)?.use { it.readBytes() }
    fun text(name: String): String? = bytes(name)?.let { TextDecoder.decode(it) }
}

/**
 * Читает ZIP прямо из канала, не копируя файл: по оглавлению архива видно, где лежит нужная запись.
 * Нужен для быстрого обхода папок, где книга доступна только как дескриптор.
 */
class RandomZip(private val ch: SeekableByteChannel) : ZipSource {
    class Entry(val name: String, val method: Int, val packed: Long, val size: Long, val offset: Long, val encrypted: Boolean)

    val entries: List<Entry> = directory()
    private val byName = HashMap<String, Entry>().also { m -> entries.forEach { m[it.name] = it; m.putIfAbsent(it.name.lowercase(), it) } }
    override val names = entries.map { it.name }
    fun entry(name: String) = byName[name] ?: byName[name.lowercase()]
    override fun contains(name: String) = entry(name) != null

    private fun damaged(): Nothing = throw BookException(BookError.DAMAGED, "broken zip")

    private fun read(at: Long, n: Int): ByteBuffer {
        if (at < 0 || n < 0 || at + n > ch.size()) damaged()
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        ch.position(at)
        while (b.hasRemaining()) if (ch.read(b) < 0) damaged()
        b.flip()
        return b
    }

    private fun directory(): List<Entry> {
        val size = ch.size()
        val tail = minOf(size, 65_557L).toInt()
        if (tail < 22) damaged()
        val end = read(size - tail, tail)
        val at = (tail - 22 downTo 0).firstOrNull { end.getInt(it) == 0x06054b50 } ?: damaged()
        var count = (end.getShort(at + 10).toInt() and 0xFFFF).toLong()
        var length = end.getInt(at + 12).toLong() and 0xFFFFFFFFL
        var start = end.getInt(at + 16).toLong() and 0xFFFFFFFFL
        if ((count == 0xFFFFL || start == 0xFFFFFFFFL) && size - tail + at >= 20) {
            val loc = read(size - tail + at - 20, 20)
            if (loc.getInt(0) == 0x07064b50) {
                val z = read(loc.getLong(8), 56)
                if (z.getInt(0) != 0x06064b50) damaged()
                count = z.getLong(32); length = z.getLong(40); start = z.getLong(48)
            }
        }
        if (count > Limits.ZIP_ENTRIES || length > 64L * 1024 * 1024) throw BookException(BookError.TOO_LARGE, "too many entries")
        val d = read(start, length.toInt())
        val out = ArrayList<Entry>(count.toInt())
        while (d.remaining() >= 46 && d.getInt(d.position()) == 0x02014b50) {
            val p = d.position()
            fun u16(o: Int) = d.getShort(p + o).toInt() and 0xFFFF
            fun u32(o: Int) = d.getInt(p + o).toLong() and 0xFFFFFFFFL
            val nameLength = u16(28)
            val extra = u16(30)
            val next = p + 46 + nameLength + extra + u16(32)
            if (next > d.limit()) damaged()
            val raw = ByteArray(nameLength).also { d.position(p + 46); d.get(it) }
            var unpacked = u32(24)
            var packed = u32(20)
            var offset = u32(42)
            // Размеры больше 4 ГБ лежат в дополнительном поле ZIP64.
            var x = p + 46 + nameLength
            while (x + 4 <= p + 46 + nameLength + extra) {
                val id = d.getShort(x).toInt()
                val n = d.getShort(x + 2).toInt() and 0xFFFF
                if (id == 1) {
                    var v = x + 4
                    fun long(): Long { if (v + 8 > x + 4 + n) damaged(); return d.getLong(v).also { v += 8 } }
                    if (unpacked == 0xFFFFFFFFL) unpacked = long()
                    if (packed == 0xFFFFFFFFL) packed = long()
                    if (offset == 0xFFFFFFFFL) offset = long()
                }
                x += 4 + n
            }
            val flags = u16(8)
            val name = if (flags and 0x800 != 0 || TextDecoder.isUtf8(raw)) String(raw, Charsets.UTF_8) else String(raw, charset("IBM866"))
            if (!name.endsWith("/")) out += Entry(name, u16(10), packed, unpacked, offset, flags and 1 != 0)
            d.position(next)
        }
        return out
    }

    override fun open(name: String, limit: Long): InputStream? = entry(name)?.let { open(it, limit) }

    fun open(e: Entry, limit: Long): InputStream {
        if (e.encrypted) throw BookException(BookError.DRM, "encrypted zip")
        val head = read(e.offset, 30)
        if (head.getInt(0) != 0x04034b50) damaged()
        val data = e.offset + 30 + (head.getShort(26).toInt() and 0xFFFF) + (head.getShort(28).toInt() and 0xFFFF)
        val raw = Section(data, e.packed, padded = false)
        val s = when (e.method) {
            0 -> Section(data, e.packed, padded = true)
            8 -> object : InflaterInputStream(raw, Inflater(true), 32 * 1024) {
                // Инфлятор держит память вне кучи: без явного освобождения тысячи книг её исчерпают.
                override fun close() { super.close(); inf.end() }
            }
            else -> throw BookException(BookError.UNSUPPORTED, "zip method ${e.method}")
        }
        return LimitedInputStream(s, limit)
    }

    private inner class Section(private var at: Long, private var left: Long, private var padded: Boolean) : InputStream() {
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            // Инфлятору без заголовка zlib нужен один лишний байт в конце.
            if (left <= 0) { if (padded) return -1; padded = true; b[off] = 0; return 1 }
            ch.position(at)
            val n = ch.read(ByteBuffer.wrap(b, off, minOf(len.toLong(), left).toInt()))
            if (n <= 0) return -1
            at += n
            left -= n
            return n
        }
    }
}
