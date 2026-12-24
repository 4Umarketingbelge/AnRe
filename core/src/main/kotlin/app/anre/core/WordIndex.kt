package app.anre.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Указатель слов одной книги: в каких главах встречается слово в любой форме. Лежит рядом с текстом книги и меняется вместе с ним,
 * поэтому устареть не может. Поиск читает из файла две короткие части, а не всю книгу.
 *
 *     int  метка с номером версии
 *     int  число глав
 *     int  × 257  где начинается каждая из 256 корзин; корзина — старший байт отпечатка
 *     …    записи: int отпечаток, число глав, номера глав разностями
 */
object WordIndex {
    const val FILE = "words.idx"
    private const val MAGIC = 0x414E5701
    private const val BUCKETS = 256
    private const val HEAD = 8 + (BUCKETS + 1) * 4

    /** FNV-1a. Совпадение отпечатков двух слов не страшно: найденную главу всё равно перечитывают. */
    fun hash(stem: String): Int {
        var h = -0x7ee3623b
        for (c in stem) { h = (h xor (c.code and 0xFF)) * 0x01000193; h = (h xor (c.code ushr 8)) * 0x01000193 }
        return h
    }

    class Builder {
        private val stems = HashMap<String, Int>()
        private val where = HashMap<Int, IntList>()
        private var chapters = 0

        /** Добавляет следующую главу и возвращает число слов в ней. */
        fun add(texts: Sequence<String>): Int {
            var n = 0
            for (t in texts) for (w in words(t)) {
                n++
                val word = t.substring(w.start, w.end)
                val h = stems.getOrPut(word) { hash(Stemmer.stem(word)) }
                val l = where.getOrPut(h) { IntList() }
                if (l.size == 0 || l.last() != chapters) l.add(chapters)
            }
            chapters++
            return n
        }

        fun bytes(): ByteArray {
            val sorted = where.keys.sortedWith { a, b -> Integer.compareUnsigned(a, b) }
            val data = ByteArrayOutputStream(where.size * 8)
            val starts = IntArray(BUCKETS + 1)
            var bucket = 0
            for (h in sorted) {
                while (bucket <= h ushr 24) starts[bucket++] = data.size()
                for (s in 24 downTo 0 step 8) data.write(h ushr s)
                val l = where.getValue(h)
                varint(data, l.size)
                var before = 0
                for (i in 0 until l.size) { varint(data, l[i] - before); before = l[i] }
            }
            while (bucket <= BUCKETS) starts[bucket++] = data.size()
            val out = ByteBuffer.allocate(HEAD + data.size()).putInt(MAGIC).putInt(chapters)
            starts.forEach(out::putInt)
            return out.put(data.toByteArray()).array()
        }

        private fun varint(o: ByteArrayOutputStream, n: Int) { var x = n; while (x >= 0x80) { o.write(x or 0x80); x = x ushr 7 }; o.write(x) }
    }

    /** Главы, где есть все слова сразу; null — указателя нет или он повреждён, и книгу нужно перечитать. */
    fun find(file: File, hashes: Collection<Int>): List<Int>? {
        if (!file.exists()) return null
        return try {
            RandomAccessFile(file, "r").use { f ->
                val head = ByteArray(HEAD)
                f.readFully(head)
                val h = ByteBuffer.wrap(head)
                if (h.getInt(0) != MAGIC) return null
                val chapters = h.getInt(4)
                var found: Set<Int>? = null
                for (x in hashes.toSet()) {
                    val b = x ushr 24
                    val from = h.getInt(8 + b * 4)
                    val size = h.getInt(12 + b * 4) - from
                    if (from < 0 || size < 0 || HEAD.toLong() + from + size > f.length()) return null
                    val part = ByteArray(size)
                    f.seek(HEAD.toLong() + from)
                    f.readFully(part)
                    val here = lookup(part, x, chapters)
                    found = found?.intersect(here) ?: here
                    if (found.isEmpty()) return emptyList()
                }
                found?.sorted() ?: List(chapters) { it }
            }
        } catch (e: IOException) { null } catch (e: IndexOutOfBoundsException) { null }
    }

    private fun lookup(part: ByteArray, want: Int, chapters: Int): Set<Int> {
        val s = DataInputStream(part.inputStream())
        fun varint(): Int { var x = 0; var shift = 0; while (true) { val b = s.readUnsignedByte(); x = x or ((b and 0x7F) shl shift); if (b < 0x80) return x; shift += 7 } }
        while (s.available() > 0) {
            val h = s.readInt()
            val n = varint()
            if (h == want) { var c = 0; return HashSet<Int>().also { o -> repeat(n) { c += varint(); if (c < chapters) o += c } } }
            repeat(n) { varint() }
        }
        return emptySet()
    }

    private class IntList {
        private var a = IntArray(2)
        var size = 0; private set
        fun add(x: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = x }
        fun last() = a[size - 1]
        operator fun get(i: Int) = a[i]
    }
}
