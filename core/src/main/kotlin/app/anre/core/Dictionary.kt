package app.anre.core

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.util.PriorityQueue
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

data class DictionaryInfo(val name: String, val about: String = "", val entries: Int = 0)
data class DictionaryEntry(val word: String, val text: String)

/** Слово без ударений и различия в «ё», чтобы «маяк» нашёл статью «мая́к». */
fun dictionaryKey(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in java.text.Normalizer.normalize(s.trim(), java.text.Normalizer.Form.NFD)) when (c) {
        '\u0301', '\u0300', '\u0341', '\u00AD' -> {}
        // «й» и «ё» после разложения — буква и значок: значок у «и» возвращаем, у «е» отбрасываем.
        '\u0306' -> if (sb.isNotEmpty() && sb.last() == 'и') sb[sb.lastIndex] = 'й' else if (sb.isNotEmpty() && sb.last() == 'у') sb[sb.lastIndex] = 'ў'
        '\u0308' -> if (sb.isNotEmpty() && sb.last() == 'і') sb[sb.lastIndex] = 'ї'
        '’', 'ʼ' -> sb.append('\'')
        else -> if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) sb.append(c.lowercaseChar())
    }
    return sb.toString()
}

/**
 * Словарь на устройстве. Статьи лежат по алфавиту сжатыми блоками, в памяти — только первые слова блоков,
 * поэтому и миллион статей не мешает телефону.
 */
class Dictionary private constructor(private val channel: FileChannel, private val base: Long, val info: DictionaryInfo, private val firsts: Array<String>, private val offsets: IntArray) : AutoCloseable {
    private class Item(val key: String, val word: String, val text: String)
    private val cache = object : LinkedHashMap<Int, List<Item>>(16, 0.75f, true) { override fun removeEldestEntry(e: Map.Entry<Int, List<Item>>) = size > 12 }

    private fun block(i: Int): List<Item> = synchronized(cache) { cache[i] } ?: run {
        val d = DataInputStream(InflaterInputStream(ByteArrayInputStream(read(channel, base + offsets[i], offsets[i + 1] - offsets[i]))).buffered())
        val items = List(d.readInt()) { val k = d.readUTF(); val w = d.readUTF(); Item(k, w.ifEmpty { k }, readText(d)) }
        synchronized(cache) { cache[i] = items }
        items
    }

    /** Статьи, чей ключ начинается с [prefix], по алфавиту. */
    private fun from(prefix: String, limit: Int): Sequence<Item> = sequence {
        var i = firsts.binarySearch(prefix).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
        // Одинаковые слова могли попасть и в конец предыдущего блока.
        while (i > 0 && firsts[i] >= prefix) i--
        var left = limit
        while (i < firsts.size && left-- > 0) {
            for (x in block(i)) { if (x.key < prefix) continue; if (!x.key.startsWith(prefix)) return@sequence; yield(x) }
            i++
        }
    }

    private fun exact(key: String): List<Item> = from(key, 4).takeWhile { it.key == key }.toList()

    fun find(raw: String): List<DictionaryEntry> {
        val key = dictionaryKey(raw.trim { !it.isLetterOrDigit() })
        if (key.isEmpty() || key.length > 80 || firsts.isEmpty()) return emptyList()
        val out = LinkedHashMap<Pair<String, String>, DictionaryEntry>()
        fun put(x: Item, hops: Int) {
            if (x.text.startsWith(ALIAS)) { if (hops > 0) exact(x.text.substring(1)).forEach { put(it, hops - 1) }; return }
            out.getOrPut(x.word to x.text) { DictionaryEntry(x.word, x.text) }
            // «деепричастие от идти» само по себе не объяснение: добавляем статью, на которую ссылается.
            if (hops > 0) REFERENCE.find(x.text)?.let { m -> exact(dictionaryKey(m.groupValues[1])).forEach { put(it, 0) } }
        }
        exact(key).forEach { put(it, 2) }
        if (out.isEmpty()) for (k in english(key)) { exact(k).forEach { put(it, 1) }; if (out.isNotEmpty()) break }
        if (' ' !in key) {
            val stem = Stemmer.stem(key)
            if (stem.length >= 2) from(stem, if (stem.length < 3) 2 else 12).filter { it.key != key && ' ' !in it.key && Stemmer.stem(it.key) == stem }
                .sortedWith(compareBy({ rank(key, it.key) }, { it.key.length })).take(if (out.isEmpty()) 4 else 2).toList().forEach { put(it, if (out.isEmpty()) 2 else 1) }
        }
        return out.values.take(8)
    }

    override fun close() = channel.close()

    companion object {
        internal const val ALIAS = '\u0001'
        internal const val MAGIC = 0x41445831
        private val REFERENCE = Regex("""(?<!\p{L})(?:от|к|что|гл\.|существительн\p{L}+|прил\.)\s+([\p{L}\u0301-]+)\s*(?:\d|[;.(]|$)""")

        internal fun read(c: FileChannel, at: Long, n: Int): ByteArray {
            if (n < 0 || n > 64 * 1024 * 1024) throw BookException(BookError.DAMAGED)
            val b = ByteBuffer.allocate(n)
            while (b.hasRemaining()) if (c.read(b, at + b.position()) < 0) throw BookException(BookError.DAMAGED)
            return b.array()
        }

        internal fun writeText(d: DataOutputStream, s: String) { val b = s.toByteArray(); d.writeInt(b.size); d.write(b) }
        internal fun readText(d: DataInputStream): String { val n = d.readInt(); if (n < 0 || n > 16 * 1024 * 1024) throw BookException(BookError.DAMAGED); return ByteArray(n).also(d::readFully).decodeToString() }

        private val NOUNISH = listOf("ами", "ями", "ах", "ях", "ов", "ев", "ом", "ам", "ям", "у", "ы", "а", "я", "е", "и", "ью")
        private val VERBISH = listOf("л", "ла", "ло", "ли", "лся", "лась", "лись", "лось", "ет", "ёт", "ит", "ут", "ют", "ат", "ят", "ешь", "ишь", "ете", "ите", "ется", "ится", "утся", "ются", "в", "вши")

        /** «Глазами» — скорее от «глаз», чем от «глазить»: по окончанию видно, существительное это или глагол. */
        internal fun rank(form: String, word: String): Int {
            val verb = word.endsWith("ть") || word.endsWith("ться") || word.endsWith("ти") || word.endsWith("чь")
            val noun = NOUNISH.filter { form.endsWith(it) }.maxOfOrNull { it.length } ?: 0
            val act = VERBISH.filter { form.endsWith(it) }.maxOfOrNull { it.length } ?: 0
            return if (noun == act) 1 else if ((act > noun) == verb) 0 else 2
        }

        /** Начальные формы английского слова: making — make, running — run, cities — city. */
        internal fun english(w: String): List<String> {
            if (w.length < 4 || w.any { it !in 'a'..'z' && it != '\'' }) return emptyList()
            val out = ArrayList<String>()
            fun base(s: String) { if (s.length < 2) return; out += s; out += s + "e"; if (s.length > 2 && s[s.lastIndex] == s[s.lastIndex - 1]) out += s.dropLast(1) }
            when {
                w.endsWith("'s") -> { out += w.dropLast(2); out += english(w.dropLast(2)) }
                w.endsWith("ies") || w.endsWith("ied") || w.endsWith("ier") -> { out += w.dropLast(3) + "y"; out += w.dropLast(1) }
                w.endsWith("iest") || w.endsWith("ily") -> out += w.dropLast(if (w.endsWith("ily")) 3 else 4) + "y"
                w.endsWith("ing") -> base(w.dropLast(3))
                w.endsWith("ed") || w.endsWith("er") -> base(w.dropLast(2))
                w.endsWith("est") -> base(w.dropLast(3))
                w.endsWith("es") -> { out += w.dropLast(1); out += w.dropLast(2) }
                w.endsWith("s") -> out += w.dropLast(1)
                w.endsWith("ly") -> out += w.dropLast(2)
            }
            return out
        }

        fun open(f: File): Dictionary = RandomAccessFile(f, "r").channel.let { c -> try { open(c, 0, c.size()) } catch (e: Exception) { c.close(); throw e } }

        /** Словарь внутри другого файла: так читаются словари, вложенные в приложение. */
        fun open(c: FileChannel, base: Long, size: Long): Dictionary = try {
            if (size < 16) throw BookException(BookError.DAMAGED)
            val tail = DataInputStream(ByteArrayInputStream(read(c, base + size - 12, 12)))
            val at = tail.readLong()
            if (tail.readInt() != MAGIC || at !in 0..size - 12) throw BookException(BookError.DAMAGED)
            val d = DataInputStream(InflaterInputStream(ByteArrayInputStream(read(c, base + at, (size - 12 - at).toInt()))).buffered())
            val info = DictionaryInfo(d.readUTF(), readText(d), d.readInt())
            val n = d.readInt()
            if (n < 0 || n > 4_000_000) throw BookException(BookError.DAMAGED)
            val offsets = IntArray(n + 1)
            val firsts = Array(n) { offsets[it] = d.readInt(); d.readUTF() }
            offsets[n] = at.toInt()
            Dictionary(c, base, info, firsts, offsets)
        } catch (e: BookException) { throw e } catch (e: java.io.IOException) { throw BookException(BookError.DAMAGED, cause = e) }
    }
}

/** Собирает [Dictionary] из статей в любом порядке. Сортирует через файлы, поэтому памяти хватает и на большие словари. */
class DictionaryBuilder(private val dir: File) {
    private class Item(val key: String, val word: String, val text: String)
    private val items = ArrayList<Item>()
    private var weight = 0
    private val runs = ArrayList<File>()
    var count = 0; private set

    fun add(word: String, text: String) {
        val w = word.trim().take(200)
        val t = text.trim()
        if (w.isEmpty() || t.isEmpty()) return
        count++
        put(Item(dictionaryKey(w), w, t.take(60_000)))
    }

    /** Форма слова, по которой нужно открыть статью [word]. */
    fun alias(form: String, word: String) {
        val a = dictionaryKey(form)
        val b = dictionaryKey(word)
        if (a.isNotEmpty() && a.length <= 200 && a != b) put(Item(a, "", Dictionary.ALIAS + b.take(200)))
    }

    private fun put(i: Item) {
        if (i.key.isEmpty()) return
        items += i
        weight += i.key.length + i.word.length + i.text.length + 60
        if (weight > 6_000_000) flush()
    }

    private fun flush() {
        if (items.isEmpty()) return
        items.sortBy { it.key }
        val f = File(dir, "run${runs.size}")
        DataOutputStream(DeflaterOutputStream(f.outputStream(), Deflater(1)).buffered()).use { d ->
            for (i in items) { d.writeBoolean(true); d.writeUTF(i.key); d.writeUTF(i.word); Dictionary.writeText(d, i.text) }
            d.writeBoolean(false)
        }
        runs += f
        items.clear()
        weight = 0
    }

    fun finish(out: File, name: String, about: String = "") {
        flush()
        class Head(val run: Int, val d: DataInputStream) { var item: Item? = null; fun next(): Boolean { item = if (d.readBoolean()) Item(d.readUTF(), d.readUTF(), Dictionary.readText(d)) else null; return item != null } }
        val heads = runs.mapIndexed { i, f -> Head(i, DataInputStream(InflaterInputStream(f.inputStream().buffered()).buffered())) }
        try {
            val queue = PriorityQueue<Head>(compareBy<Head> { it.item!!.key }.thenBy { it.run })
            heads.forEach { if (it.next()) queue += it }
            RandomAccessFile(out, "rw").use { file ->
                file.setLength(0)
                val firsts = ArrayList<Pair<String, Int>>()
                val block = ArrayList<Item>()
                var size = 0
                fun write() {
                    if (block.isEmpty()) return
                    if (file.filePointer > Int.MAX_VALUE - 64L * 1024 * 1024) throw BookException(BookError.TOO_LARGE)
                    firsts += block.first().key to file.filePointer.toInt()
                    file.write(deflate { d -> d.writeInt(block.size); for (i in block) { d.writeUTF(i.key); d.writeUTF(if (i.word == i.key) "" else i.word); Dictionary.writeText(d, i.text) } })
                    block.clear(); size = 0
                }
                var last: Item? = null
                while (true) {
                    val h = queue.poll() ?: break
                    val i = h.item!!
                    if (last == null || last.key != i.key || last.text != i.text) {
                        block += i; size += i.key.length + i.text.length + 8
                        if (size > 24_000) write()
                    }
                    last = i
                    if (h.next()) queue += h
                }
                write()
                val at = file.filePointer
                file.write(deflate { d -> d.writeUTF(name.take(200)); Dictionary.writeText(d, about); d.writeInt(count); d.writeInt(firsts.size); for ((k, o) in firsts) { d.writeInt(o); d.writeUTF(k) } })
                file.writeLong(at)
                file.writeInt(Dictionary.MAGIC)
            }
        } finally {
            heads.forEach { it.d.close() }
            runs.forEach { it.delete() }
            runs.clear()
        }
    }

    private fun deflate(write: (DataOutputStream) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val z = Deflater(9)
        DataOutputStream(DeflaterOutputStream(out, z).buffered()).use(write)
        z.end()
        return out.toByteArray()
    }
}

/** Читает чужие словари: StarDict, Lingvo DSL, dictd и простой текст «слово — Tab — толкование». */
object DictionaryImport {
    /** Обычный текст из статьи с разметкой HTML. */
    fun plain(html: String): String {
        if ('<' !in html && '&' !in html) return html.replace(Regex("\n{3,}"), "\n\n").trim()
        val t = html.replace(Regex("(?i)<br\\s*/?>|</?(p|div|tr|ul|ol|dl|dd|dt|blockquote|h[1-6])\\b[^>]*>"), "\n").replace(Regex("(?i)<li\\b[^>]*>"), "\n• ").replace(Regex("<[^>]{0,2000}>"), "")
        return org.jsoup.parser.Parser.unescapeEntities(t, false).replace('\u00A0', ' ').lines().map { it.trimEnd() }.filter { it.isNotBlank() }.joinToString("\n").trim()
    }

    /** Находит словарь среди файлов и складывает его статьи. Возвращает название. */
    fun read(files: List<File>, into: DictionaryBuilder): String {
        fun with(vararg ends: String) = files.firstOrNull { f -> ends.any { f.name.lowercase().endsWith(it) } }
        try {
            with(".ifo")?.let { ifo ->
                val base = ifo.name.dropLast(4)
                fun part(vararg ends: String) = files.firstOrNull { f -> ends.any { f.name.equals(base + it, true) } } ?: with(*ends)
                return stardict(ifo, part(".idx", ".idx.gz") ?: throw BookException(BookError.MISSING), part(".dict", ".dict.dz") ?: throw BookException(BookError.MISSING), part(".syn", ".syn.dz", ".syn.gz"), into)
            }
            with(".dsl", ".dsl.dz")?.let { return dsl(it, into) }
            with(".index")?.let { i -> return dictd(i, with(".dict", ".dict.dz") ?: throw BookException(BookError.MISSING), into) }
            with(".tsv", ".tab", ".txt")?.let { return tab(it, into) }
        } catch (e: EOFException) { throw BookException(BookError.DAMAGED, cause = e) } catch (e: java.util.zip.ZipException) { throw BookException(BookError.DAMAGED, cause = e) }
        throw BookException(BookError.UNSUPPORTED)
    }

    private fun open(f: File): InputStream {
        val s = BufferedInputStream(f.inputStream(), 1 shl 16)
        s.mark(4); val a = s.read(); val b = s.read(); s.reset()
        return if (a == 0x1f && b == 0x8b) GZIPInputStream(s, 1 shl 16).buffered(1 shl 16) else s
    }

    /** Статьи читаются вразнобой, поэтому сжатый файл сначала распаковываем рядом. */
    private fun <T> random(f: File, use: (RandomAccessFile) -> T): T {
        val temp = File(f.path + ".raw")
        try {
            open(f).use { i -> temp.outputStream().use { o -> val b = ByteArray(1 shl 16); var n = 0L; while (true) { val r = i.read(b); if (r < 0) break; n += r; if (n > MAX) throw BookException(BookError.TOO_LARGE); o.write(b, 0, r) } } }
            return RandomAccessFile(temp, "r").use(use)
        } finally { temp.delete() }
    }
    private const val MAX = 1500L * 1024 * 1024

    private fun stardict(ifo: File, idx: File, dict: File, syn: File?, into: DictionaryBuilder): String {
        val info = ifo.readText().lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.take(it).trim() to l.drop(it + 1).trim() } }.toMap()
        val types = info["sametypesequence"].orEmpty()
        val wide = info["idxoffsetbits"] == "64"
        val words = open(idx).use { it.readAtMost(200 * 1024 * 1024) }
        val at = ArrayList<Int>()
        random(dict) { d ->
            var p = 0
            val size = d.length()
            while (p < words.size) {
                var z = p
                while (z < words.size && words[z] != 0.toByte()) z++
                val need = if (wide) 12 else 8
                if (z + 1 + need > words.size) break
                val b = ByteBuffer.wrap(words, z + 1, need)
                val offset = if (wide) b.long else b.int.toLong() and 0xffffffffL
                val length = b.int
                at += p
                if (offset >= 0 && length in 1..4 * 1024 * 1024 && offset + length <= size) {
                    d.seek(offset)
                    val data = ByteArray(length).also(d::readFully)
                    into.add(words.decodeToString(p, z), plain(fields(data, types)))
                }
                p = z + 1 + need
            }
        }
        // Формы слов. Обычные находит и так морфология, поэтому берём лишь те, где меняется основа: «шёл» — «идти».
        if (syn != null) open(syn).use { s ->
            val d = DataInputStream(s)
            val w = ByteArrayOutputStream()
            var n = 0
            while (n < 1_500_000) {
                val c = d.read()
                if (c < 0) break
                if (c != 0) { if (w.size() < 1000) w.write(c); continue }
                val i = d.readInt()
                val form = w.toString("UTF-8"); w.reset()
                val from = at.getOrNull(i) ?: continue
                var z = from; while (words[z] != 0.toByte()) z++
                val word = words.decodeToString(from, z)
                if (Stemmer.stem(dictionaryKey(form)) != Stemmer.stem(dictionaryKey(word))) { into.alias(form, word); n++ }
            }
        }
        return info["bookname"].orEmpty().ifBlank { ifo.name.dropLast(4) }
    }

    /** Поля статьи StarDict: буква задаёт вид; строчные кончаются нулём, прописные хранят длину. */
    private fun fields(b: ByteArray, types: String): String {
        val out = StringBuilder()
        var p = 0
        var n = 0
        while (p < b.size) {
            val type = if (types.isNotEmpty()) types.getOrNull(n) ?: break else b[p++].toInt().toChar()
            val last = types.isNotEmpty() && n == types.lastIndex
            n++
            val end: Int
            val next: Int
            if (type.isUpperCase()) {
                if (last) { end = b.size; next = end }
                else { if (p + 4 > b.size) break; val l = ByteBuffer.wrap(b, p, 4).int; p += 4; end = (p.toLong() + l.coerceAtLeast(0)).coerceAtMost(b.size.toLong()).toInt(); next = end }
            } else { var z = p; if (!last) while (z < b.size && b[z] != 0.toByte()) z++ else z = b.size; end = z; next = z + 1 }
            if (type in "mlgtxykwh") { if (out.isNotEmpty()) out.append('\n'); if (type in "ty") out.append('[').append(b.decodeToString(p, end)).append(']') else out.append(b.decodeToString(p, end)) }
            p = next
        }
        return out.toString()
    }

    private fun lines(f: File): Sequence<String> = sequence {
        val s = open(f)
        s.mark(4); val a = s.read(); val b = s.read(); val c = s.read(); s.reset()
        val cs: Charset = when { a == 0xFF && b == 0xFE -> Charsets.UTF_16LE; a == 0xFE && b == 0xFF -> Charsets.UTF_16BE; a == 0xEF && b == 0xBB && c == 0xBF -> Charsets.UTF_8; b == 0 && a > 0 -> Charsets.UTF_16LE; else -> guess(f) }
        s.reader(cs).buffered().use { r -> var first = true; while (true) { var l = r.readLine() ?: break; if (first) { l = l.removePrefix("\uFEFF"); first = false }; yield(l) } }
    }

    private fun guess(f: File): Charset = open(f).use { s ->
        val b = s.readAtMost(64 * 1024, strict = false)
        val d = Charsets.UTF_8.newDecoder()
        val r = d.decode(ByteBuffer.wrap(b), java.nio.CharBuffer.allocate(b.size + 1), false)
        if (r.isError) Charset.forName("windows-1251") else Charsets.UTF_8
    }

    private fun dsl(f: File, into: DictionaryBuilder): String {
        var name = f.name.substringBefore(".dsl")
        val heads = ArrayList<String>()
        val body = StringBuilder()
        fun flush() {
            val main = heads.firstOrNull()
            if (main != null && body.isNotBlank()) {
                into.add(main, body.toString().replace("~", main))
                heads.drop(1).forEach { into.alias(it, main) }
            }
            heads.clear(); body.clear()
        }
        for (l in lines(f)) {
            if (l.startsWith("#")) { if (l.startsWith("#NAME", true)) l.substringAfter('"', "").substringBeforeLast('"').takeIf { it.isNotBlank() }?.let { name = it }; continue }
            if (l.isBlank()) continue
            if (!l[0].isWhitespace()) {
                if (body.isNotEmpty()) flush()
                heads += l.replace(Regex("(?<!\\\\)\\{[^}]*\\}"), "").replace("\\", "").trim()
            } else if (heads.isNotEmpty()) {
                val t = l.trim().replace(Regex("\\{\\{.*?\\}\\}"), "").replace(Regex("(?i)(?<!\\\\)\\[s\\].*?\\[/s\\]"), "").replace(Regex("(?<!\\\\)\\[/?[^\\]]{1,40}\\]"), "").replace("<<", "").replace(">>", "").replace(Regex("\\\\(.)"), "$1").trim()
                if (t.isNotEmpty()) { if (body.isNotEmpty()) body.append('\n'); body.append(t) }
            }
        }
        flush()
        return name
    }

    private const val DIGITS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private fun number(s: String) = s.fold(0L) { n, c -> n * 64 + DIGITS.indexOf(c).also { if (it < 0) throw BookException(BookError.DAMAGED) } }

    private fun dictd(index: File, dict: File, into: DictionaryBuilder): String {
        var name = index.name.substringBeforeLast('.')
        random(dict) { d ->
            for (l in lines(index)) {
                val (w, o, n) = l.split('\t').takeIf { it.size >= 3 } ?: continue
                val at = number(o); val size = number(n)
                if (size !in 1..4L * 1024 * 1024 || at + size > d.length()) continue
                d.seek(at)
                val text = ByteArray(size.toInt()).also(d::readFully).decodeToString()
                if (w.startsWith("00-database") || w.startsWith("00database")) { if (w.endsWith("short")) name = text.lines().last { it.isNotBlank() }.trim().take(80); continue }
                // Первая строка статьи повторяет слово.
                val first = text.lineSequence().first().trim()
                into.add(w, if (first.equals(w, true)) text.substringAfter('\n', "").trimIndent() else text)
            }
        }
        return name
    }

    private fun tab(f: File, into: DictionaryBuilder): String {
        for (l in lines(f)) {
            val t = l.indexOf('\t')
            if (t <= 0 || l[0] == '#') continue
            val words = l.take(t).split('|')
            into.add(words[0], plain(l.substring(t + 1).replace("\\n", "\n").replace("\\t", " ")))
            words.drop(1).forEach { into.alias(it, words[0]) }
        }
        if (into.count == 0) throw BookException(BookError.UNSUPPORTED)
        return f.name.substringBeforeLast('.')
    }

    private fun InputStream.readAtMost(n: Int, strict: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val b = ByteArray(1 shl 16)
        while (out.size() < n) { val r = read(b, 0, minOf(b.size, n - out.size())); if (r < 0) return out.toByteArray(); out.write(b, 0, r) }
        if (strict && read() >= 0) throw BookException(BookError.TOO_LARGE)
        return out.toByteArray()
    }
}
