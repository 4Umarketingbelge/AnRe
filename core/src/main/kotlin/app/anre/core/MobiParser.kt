package app.anre.core

import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/** Книги Kindle: MOBI, AZW и AZW3. Файл читается по записям, рисунки в память целиком не попадают. */
internal class MobiParser(private val ch: SeekableByteChannel, private val sink: AssetSink = AssetSink { _, _ -> }) {
    private val starts: LongArray

    init {
        val head = read(0, 78)
        val n = head.u16(76)
        if (n == 0) throw BookException(BookError.DAMAGED, "no records")
        val list = read(78, n * 8)
        starts = LongArray(n + 1) { if (it < n) list.u32(it * 8).toLong() and 0xFFFFFFFFL else ch.size() }
    }

    private fun read(at: Long, size: Int): ByteArray {
        if (at < 0 || size < 0 || at + size > ch.size()) throw BookException(BookError.DAMAGED, "cut file")
        val b = ByteBuffer.allocate(size)
        ch.position(at)
        while (b.hasRemaining()) if (ch.read(b) < 0) throw BookException(BookError.DAMAGED, "cut file")
        return b.array()
    }

    private fun size(i: Int) = starts[i + 1] - starts[i]
    private fun record(i: Int): ByteArray {
        if (i !in 0 until starts.size - 1) throw BookException(BookError.DAMAGED, "no record $i")
        if (size(i) !in 0..Limits.ASSET) throw BookException(BookError.DAMAGED, "bad record $i")
        return read(starts[i], size(i).toInt())
    }

    /** Заголовок одной из двух книг, которые могут лежать в файле: старая (MOBI 6) и новая (KF8). */
    private inner class Head(val base: Int) {
        val r = record(base)
        val isMobi = r.has("MOBI", 16)
        private val length = if (isMobi) r.u32(20) else 0
        fun field(at: Int, none: Int = -1) = if (isMobi && at + 4 <= 16 + length && at + 4 <= r.size) r.u32(at) else none
        val version = field(36, 6)
        val compression = r.u16(0)
        val textRecords = r.u16(8)
        val encrypted = r.u16(12) != 0
        val utf8 = field(28, 1252) == 65001
        val firstImage = field(108)
        val exth = HashMap<Int, ArrayList<ByteArray>>()
        val name: ByteArray

        init {
            val at = field(84, 0)
            val len = field(88, 0)
            name = if (at > 0 && len > 0 && at + len <= r.size) r.copyOfRange(at, at + len) else ByteArray(0)
            val e = 16 + length
            if (isMobi && field(128, 0) and 0x40 != 0 && r.has("EXTH", e)) {
                var p = e + 12
                repeat(r.u32(e + 8).coerceIn(0, 10_000)) {
                    if (p + 8 > r.size) return@repeat
                    val size = r.u32(p + 4)
                    if (size < 8 || p + size > r.size) { p = r.size; return@repeat }
                    exth.getOrPut(r.u32(p)) { ArrayList() } += r.copyOfRange(p + 8, p + size)
                    p += size
                }
            }
        }

        fun number(type: Int) = exth[type]?.firstOrNull()?.takeIf { it.size == 4 }?.u32(0) ?: -1
        fun text(b: ByteArray) = if (utf8) b.decodeToString() else single(b)
        fun texts(type: Int) = exth[type].orEmpty().map { text(it).trim() }.filter { it.isNotEmpty() }
    }

    private fun single(b: ByteArray): String {
        // Русские книги помечали западной кодировкой: в них большинство букв — из верхней половины таблицы.
        val high = b.count { it.toInt() and 0xFF >= 0xC0 }
        val low = b.count { val c = it.toInt() and 0xDF; c in 65..90 }
        return String(b, charset(if (high > low / 2) "windows-1251" else "windows-1252"))
    }

    private val old = Head(0)
    private val split = old.number(121).takeIf { it in 1 until starts.size - 1 && old.version < 8 }
    private val main = split?.let { runCatching { Head(it) }.getOrNull()?.takeIf { h -> h.isMobi && h.version >= 8 } } ?: old

    fun meta(): BookMeta {
        if (main.encrypted || old.encrypted) throw BookException(BookError.DRM)
        val h = if (main.exth.isEmpty() && main.name.isEmpty()) old else main
        return BookMeta(
            title = h.texts(503).firstOrNull() ?: h.text(h.name).trim().ifEmpty { h.text(read(0, 32).takeWhile { it != 0.toByte() }.toByteArray()).replace('_', ' ') },
            author = h.texts(100).joinToString(", ") { a -> a.split(',').map { it.trim() }.let { if (it.size == 2) "${it[1]} ${it[0]}" else a } },
            genre = h.texts(105).joinToString(", "), language = h.texts(524).firstOrNull() ?: LANGS[h.field(92, 0) and 0xFF].orEmpty(),
            annotation = h.texts(103).firstOrNull()?.let { Jsoup.parse(it).text() }.orEmpty(),
        )
    }

    fun parse(): ParsedBook {
        val meta = meta()
        val raw = text(main)
        return if (main.version >= 8) kf8(meta, raw) else kf7(meta, raw)
    }

    // --- Рисунки ---

    /** Общий для обеих книг список: в сдвоенном файле рисунки лежат у старой, а нумерация сквозная. */
    private val images: List<Int> by lazy {
        val out = ArrayList<Int>()
        fun add(h: Head, end: Int) { if (h.firstImage >= 0) for (i in h.base + h.firstImage until end) out += i }
        if (main !== old) { add(old, split!!); add(main, starts.size - 1) } else add(main, starts.size - 1)
        out
    }
    private val saved = HashMap<Int, String?>()

    /** Кладёт рисунок в книгу. [n] начинается с единицы. */
    private fun image(n: Int): String? = saved.getOrPut(n) {
        val i = images.getOrNull(n - 1) ?: return@getOrPut null
        if (size(i) !in 12..Limits.ASSET) return@getOrPut null
        val head = read(starts[i], 12)
        val ext = when {
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> "jpg"
            head.has("GIF8", 0) -> "gif"
            head.has("PNG", 1) -> "png"
            head.has("BM", 0) -> "bmp"
            head.has("RIFF", 0) && head.has("WEBP", 8) -> "webp"
            else -> return@getOrPut null
        }
        "img/%05d.%s".format(n, ext).also { sink.put(it, ByteArrayInputStream(record(i))) }
    }

    private fun cover(): String? = listOf(main, old).map { it.number(201) }.firstOrNull { it >= 0 }?.let { image(it + 1) }

    // --- Текст ---

    private fun text(h: Head): ByteArray {
        val flags = h.r.takeIf { h.isMobi && h.field(20, 0) >= 228 && it.size >= 244 }?.u16(242) ?: 0
        val unpack: (ByteArray) -> ByteArray = when (h.compression) {
            1 -> { b -> b }
            2 -> ::palmDoc
            17480 -> Huffman(h).let { x -> { b -> x.unpack(b, 0) } }
            else -> throw BookException(BookError.UNSUPPORTED, "compression ${h.compression}")
        }
        val out = ByteArrayOutputStream()
        for (i in 1..h.textRecords) {
            var b = record(h.base + i)
            var f = flags shr 1
            // В хвосте записи бывают служебные данные; их длина записана в самом конце.
            while (f != 0) { if (f and 1 != 0) { val n = trailing(b); b = b.copyOf((b.size - n).coerceIn(0, b.size)) }; f = f shr 1 }
            if (flags and 1 != 0 && b.isNotEmpty()) b = b.copyOf((b.size - (b.last().toInt() and 3) - 1).coerceAtLeast(0))
            out.write(unpack(b))
            if (out.size() > 2 * Limits.TEXT) throw BookException(BookError.TOO_LARGE)
        }
        return out.toByteArray()
    }

    private fun trailing(b: ByteArray): Int {
        var n = 0
        for (i in maxOf(0, b.size - 4) until b.size) { val v = b[i].toInt() and 0xFF; if (v and 0x80 != 0) n = 0; n = (n shl 7) or (v and 0x7F) }
        return n
    }

    private fun palmDoc(b: ByteArray): ByteArray {
        val out = Buffer(b.size * 2)
        var i = 0
        while (i < b.size) {
            val c = b[i++].toInt() and 0xFF
            when {
                c in 1..8 -> { val n = minOf(c, b.size - i); out.add(b, i, n); i += n }
                c < 0x80 -> out.add(c.toByte())
                c >= 0xC0 -> { out.add(' '.code.toByte()); out.add((c xor 0x80).toByte()) }
                i < b.size -> {
                    val v = (c shl 8) or (b[i++].toInt() and 0xFF)
                    val back = (v shr 3) and 0x7FF
                    if (back == 0 || back > out.size) throw BookException(BookError.DAMAGED, "bad distance")
                    repeat((v and 7) + 3) { out.add(out.data[out.size - back]) }
                }
            }
        }
        return out.take()
    }

    private class Buffer(n: Int) {
        var data = ByteArray(n.coerceAtLeast(64))
        var size = 0
        private fun room(n: Int) { if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n)) }
        fun add(b: Byte) { room(1); data[size++] = b }
        fun add(b: ByteArray, at: Int = 0, n: Int = b.size) { room(n); b.copyInto(data, size, at, at + n); size += n }
        fun take() = data.copyOf(size)
    }

    /** Сжатие HUFF/CDIC: общий для книги словарь фраз, фразы сами сжаты тем же способом. */
    private inner class Huffman(h: Head) {
        private val lengths = IntArray(256)
        private val sure = BooleanArray(256)
        private val tops = LongArray(256)
        private val low = LongArray(33)
        private val high = LongArray(33)
        private val phrases = ArrayList<ByteArray?>()
        private val ready = ArrayList<Boolean>()

        init {
            val at = h.field(112)
            val count = h.field(116)
            if (at <= 0 || count < 2) throw BookException(BookError.DAMAGED, "no huffman table")
            val huff = record(h.base + at)
            if (!huff.has("HUFF", 0)) throw BookException(BookError.DAMAGED, "bad huffman table")
            val one = huff.u32(8)
            val two = huff.u32(12)
            for (i in 0 until 256) {
                val v = huff.u32(one + i * 4)
                lengths[i] = v and 0x1F
                sure[i] = v and 0x80 != 0
                if (lengths[i] == 0) throw BookException(BookError.DAMAGED, "bad huffman code")
                tops[i] = (((v ushr 8).toLong() + 1) shl (32 - lengths[i])) - 1
            }
            for (i in 1..32) {
                low[i] = (huff.u32(two + (i - 1) * 8).toLong() and 0xFFFFFFFFL) shl (32 - i)
                high[i] = (((huff.u32(two + (i - 1) * 8 + 4).toLong() and 0xFFFFFFFFL) + 1) shl (32 - i)) - 1
            }
            for (k in 1 until count) {
                val c = record(h.base + at + k)
                if (!c.has("CDIC", 0)) throw BookException(BookError.DAMAGED, "bad phrase table")
                val total = c.u32(8)
                val n = minOf(1 shl c.u32(12).coerceIn(0, 20), total - phrases.size)
                for (i in 0 until n) {
                    val o = 16 + c.u16(16 + i * 2)
                    val len = c.u16(o)
                    phrases += c.copyOfRange(o + 2, o + 2 + (len and 0x7FFF))
                    ready += len and 0x8000 != 0
                }
            }
        }

        fun unpack(b: ByteArray, depth: Int): ByteArray {
            if (depth > 32) throw BookException(BookError.DAMAGED, "phrase loop")
            val out = Buffer(b.size * 3)
            var bit = 0L
            val bits = b.size * 8L
            while (bit < bits) {
                var code = 0L
                val from = (bit shr 3).toInt()
                for (i in 0 until 5) code = (code shl 8) or (if (from + i < b.size) b[from + i].toLong() and 0xFF else 0)
                code = (code shr (8 - (bit and 7).toInt())) and 0xFFFFFFFFL
                val h = (code shr 24).toInt()
                var len = lengths[h]
                var top = tops[h]
                if (!sure[h]) { while (len < 32 && code < low[len]) len++; top = high[len] }
                bit += len
                if (bit > bits) break
                val r = ((top - code) shr (32 - len)).toInt()
                val phrase = phrases.getOrNull(r) ?: throw BookException(BookError.DAMAGED, "no phrase $r")
                if (ready[r]) out.add(phrase)
                else {
                    phrases[r] = null
                    val full = unpack(phrase, depth + 1)
                    phrases[r] = full; ready[r] = true
                    out.add(full)
                }
            }
            return out.take()
        }
    }

    // --- Указатели: оглавление и части KF8 ---

    private class Row(val name: String, val tags: Map<Int, List<Int>>) { fun tag(t: Int, i: Int = 0) = tags[t]?.getOrNull(i) }

    /** Таблица INDX и подписи к ней. */
    private fun table(h: Head, at: Int): Pair<List<Row>, (Int) -> String> {
        val none = emptyList<Row>() to { _: Int -> "" }
        if (at <= 0 || at == -1) return none
        val head = record(h.base + at)
        if (!head.has("INDX", 0)) return none
        val tagx = head.u32(4)
        if (!head.has("TAGX", tagx)) return none
        val control = head.u32(tagx + 8)
        val tags = (12 until head.u32(tagx + 4) step 4).map { i -> IntArray(4) { head[tagx + i + it].toInt() and 0xFF } }
        val parts = head.u32(24)
        val rows = ArrayList<Row>()
        for (k in 1..parts) {
            val r = record(h.base + at + k)
            val idxt = r.u32(20)
            val n = r.u32(24)
            val pos = IntArray(n + 1) { if (it < n) r.u16(idxt + 4 + it * 2) else idxt }
            for (j in 0 until n) {
                val len = r[pos[j]].toInt() and 0xFF
                rows += Row(String(r, pos[j] + 1, len, Charsets.ISO_8859_1), tags(control, tags, r, pos[j] + 1 + len, pos[j + 1]))
            }
        }
        val labels = head.u32(52).coerceIn(0, 1000)
        return rows to { o ->
            val page = o shr 16
            if (o < 0 || page >= labels) "" else {
                val r = record(h.base + at + parts + 1 + page)
                val cur = intArrayOf(o and 0xFFFF)
                val len = r.vwi(cur)
                h.text(r.copyOfRange(cur[0], minOf(r.size, cur[0] + len)))
            }
        }
    }

    private fun tags(control: Int, table: List<IntArray>, r: ByteArray, from: Int, to: Int): Map<Int, List<Int>> {
        var c = 0
        val cur = intArrayOf(from + control)
        class Want(val tag: Int, val count: Int, val bytes: Int, val per: Int)
        val want = ArrayList<Want>()
        for ((tag, per, mask, end) in table) {
            if (end == 1) { c++; continue }
            val v = r[from + c].toInt() and mask
            if (v == 0) continue
            if (v == mask) { if (Integer.bitCount(mask) > 1) want += Want(tag, 0, r.vwi(cur), per) else want += Want(tag, 1, 0, per) }
            else want += Want(tag, v shr Integer.numberOfTrailingZeros(mask), 0, per)
        }
        val out = HashMap<Int, List<Int>>()
        for (w in want) {
            val l = ArrayList<Int>()
            if (w.count > 0) repeat(w.count * w.per) { if (cur[0] < to) l += r.vwi(cur) }
            else { val stop = cur[0] + w.bytes; while (cur[0] < minOf(stop, to)) l += r.vwi(cur) }
            out[w.tag] = l
        }
        return out
    }

    private class Point(val at: Int, val title: String, val level: Int)

    /** Ставит в разметку метки: на них ведут ссылки и оглавление, заданные числом байт от начала. */
    private fun mark(raw: ByteArray, places: Collection<Int>, name: (Int) -> String): ByteArray {
        val body = raw.find("<body", 0).let { if (it < 0) 0 else raw.indexOf('>'.code.toByte(), it) + 1 }
        val out = Buffer(raw.size + places.size * 40)
        var done = 0
        for (p in places.filter { it in 0..raw.size }.map { it to safe(raw, maxOf(it, body)) }.sortedBy { it.second }) {
            out.add(raw, done, p.second - done)
            done = p.second
            out.add("<a id=\"${name(p.first)}\"></a>".encodeToByteArray())
        }
        out.add(raw, done, raw.size - done)
        return out.take()
    }

    /** Не внутри тега и не внутри буквы. */
    private fun safe(raw: ByteArray, at: Int): Int {
        var p = at.coerceIn(0, raw.size)
        if (p == raw.size) return p
        var i = p - 1
        while (i >= 0 && p - i < 4000) { if (raw[i] == '>'.code.toByte()) break; if (raw[i] == '<'.code.toByte()) return i; i-- }
        while (p < raw.size && raw[p].toInt() and 0xC0 == 0x80 && main.utf8) p++
        return p
    }

    // --- Старая разметка: один большой HTML ---

    private fun kf7(meta: BookMeta, raw: ByteArray): ParsedBook {
        val latin = String(raw, Charsets.ISO_8859_1)
        val links = FILEPOS.findAll(latin).mapNotNull { it.groupValues[1].toIntOrNull() }.toMutableSet()
        val (rows, label) = runCatching { table(main, main.field(244)) }.getOrDefault(emptyList<Row>() to { _: Int -> "" })
        val points = rows.mapNotNull { r -> r.tag(1)?.let { Point(it, r.tag(3)?.let(label).orEmpty(), r.tag(4) ?: 0) } }
        links += points.map { it.at }
        val marked = mark(raw, links) { "fp$it" }
        val html = (if (main.utf8) marked.decodeToString() else single(marked)).replace(FILEPOS) { "href=\"#fp${it.groupValues[1].toInt()}\"" }
            .replace(PAGEBREAK, "<hr class=\"pagebreak\"/>")
        val doc = Jsoup.parse(html)
        for (i in doc.select("img[recindex], img[hirecindex], img[lorecindex]")) {
            val n = i.attr("hirecindex").ifEmpty { i.attr("recindex") }.ifEmpty { i.attr("lorecindex") }.toIntOrNull()
            n?.let(::image)?.let { i.attr("src", it) } ?: i.remove()
        }
        // Своего указателя нет — читаем оглавление, свёрстанное в самой книге.
        val toc = points.ifEmpty {
            doc.selectFirst("guide reference[type=toc]")?.attr("href")?.drop(1)?.let { id -> doc.getElementById(id) }?.let { start ->
                val out = ArrayList<Point>()
                var e: org.jsoup.nodes.Element? = start
                var steps = 0
                while (e != null && steps++ < 5000) {
                    for (a in if (e === start) e.select("> a[href^=#fp]") else e.select("a[href^=#fp]")) a.attr("href").drop(3).toIntOrNull()?.let { out += Point(it, a.text(), 0) }
                    var next = e.nextElementSibling()
                    if (next == null && out.isEmpty()) next = e.parent()?.nextElementSibling()
                    if (next?.className() == "pagebreak") break
                    e = next
                }
                out
            }.orEmpty().filter { it.title.isNotBlank() }
        }
        val breaks = doc.select("hr.pagebreak")
        breaks.forEachIndexed { i, e -> e.replaceWith(org.jsoup.nodes.Element("a").attr("id", "pb$i")) }
        val conv = HtmlBlocks().convert(doc.body())
        val cuts = toc.mapNotNull { p -> conv.ids["fp${p.at}"]?.let { Triple(it, p.title, p.level) } }.distinctBy { it.first }.sortedBy { it.first }
        val chapters = when {
            cuts.isNotEmpty() -> BookParser.cut(conv.blocks, cuts)
            conv.headings.size > 1 -> BookParser.splitByHeadings(conv.blocks, conv.headings)
            else -> BookParser.cut(conv.blocks, breaks.indices.mapNotNull { conv.ids["pb$it"] }.distinct().filter { it < conv.blocks.size }.map { Triple(it, conv.blocks[it].text.takeIf { t -> t.length < 80 }.orEmpty(), 0) })
        }
        return ParsedBook(meta, chapters, notes(conv.blocks) { conv.ids[it.substringAfter('#')]?.let(conv.blocks::getOrNull) }, cover())
    }

    // --- Новая разметка: много файлов, собранных из каркасов и вставок ---

    private fun kf8(meta: BookMeta, raw: ByteArray): ParsedBook {
        val fdst = main.field(192)
        val end = if (fdst > 0) record(main.base + fdst).let { if (it.has("FDST", 0) && it.u32(8) > 0) it.u32(16) else raw.size } else raw.size
        val text = if (end in 1 until raw.size) raw.copyOf(end) else raw
        val skeletons = table(main, main.field(252)).first
        val fragments = table(main, main.field(248)).first
        val parts = ArrayList<ByteArray>()
        /** Для каждой вставки: в каком она файле и с какого байта. */
        val where = ArrayList<IntArray>()
        val inserts = fragments.map { it.name.trim().toIntOrNull() ?: 0 }
        var f = 0
        for (s in skeletons) {
            val at = s.tag(6) ?: throw BookException(BookError.DAMAGED, "bad skeleton")
            val len = s.tag(6, 1) ?: 0
            var from = at + len
            if (at < 0 || from > text.size) throw BookException(BookError.DAMAGED, "bad skeleton")
            var body = text.copyOfRange(at, from)
            repeat(s.tag(1) ?: 0) {
                val x = fragments.getOrNull(f) ?: throw BookException(BookError.DAMAGED, "no fragment")
                val size = x.tag(6, 1) ?: 0
                val put = (inserts[f] - at).coerceIn(0, body.size)
                if (from + size > text.size) throw BookException(BookError.DAMAGED, "bad fragment")
                val b = Buffer(body.size + size)
                b.add(body, 0, put); b.add(text, from, size); b.add(body, put, body.size - put)
                body = b.take()
                where += intArrayOf(parts.size, put)
                from += size; f++
            }
            parts += body
        }
        if (parts.isEmpty()) parts += text

        fun place(fid: Int, off: Int): Pair<Int, Int>? = where.getOrNull(fid)?.let { it[0] to it[1] + off }
        val (rows, label) = runCatching { table(main, main.field(244)) }.getOrDefault(emptyList<Row>() to { _: Int -> "" })
        class Entry(val part: Int, val at: Int, val title: String, val level: Int)
        val toc = rows.mapNotNull { r -> place(r.tag(6) ?: return@mapNotNull null, r.tag(6, 1) ?: 0)?.let { Entry(it.first, it.second, r.tag(3)?.let(label).orEmpty(), r.tag(4) ?: 0) } }
        val marks = Array(parts.size) { HashSet<Int>() }
        toc.forEach { marks[it.part] += it.at }
        fun target(m: MatchResult) = place(m.groupValues[1].toIntOrNull(32) ?: -1, m.groupValues[2].toIntOrNull(32) ?: 0)
        for (p in parts) POS.findAll(String(p, Charsets.ISO_8859_1)).forEach { m -> target(m)?.let { marks[it.first] += it.second } }

        val docs = parts.mapIndexed { i, p ->
            val html = mark(p, marks[i]) { "p$i-$it" }.let { if (main.utf8) it.decodeToString() else single(it) }
                .replace(POS) { m -> target(m)?.let { "#p${it.first}-${it.second}" } ?: "#" }
            val doc = Jsoup.parse(html)
            for (e in doc.select("img, image")) {
                val key = e.attributes().firstOrNull { "kindle:embed" in it.value }?.key
                val n = key?.let { EMBED.find(e.attr(it))?.groupValues?.get(1)?.toIntOrNull(32) }
                val file = n?.let(::image)
                if (file != null) { e.attr("src", file); if (key != "src") e.removeAttr(key) } else if (key != null) e.remove()
            }
            HtmlBlocks().convert(doc.body())
        }
        val chapters = ArrayList<Chapter>()
        docs.forEachIndexed { i, conv ->
            val cuts = toc.filter { it.part == i }.mapNotNull { t -> conv.ids["p$i-${t.at}"]?.let { Triple(it, t.title, t.level) } }.distinctBy { it.first }.sortedBy { it.first }
            when {
                cuts.isNotEmpty() -> chapters += BookParser.cut(conv.blocks, cuts)
                toc.isEmpty() -> chapters += BookParser.splitByHeadings(conv.blocks, conv.headings)
                // Продолжение главы: файл без записи в оглавлении.
                else -> chapters += Chapter(conv.headings.keys.firstOrNull()?.let { conv.blocks[it].text.squash() }.orEmpty(), 0, conv.blocks)
            }
        }
        val notes = notes(docs.flatMap { it.blocks }) { ref ->
            val id = ref.substringAfter('#')
            id.removePrefix("p").substringBefore('-').toIntOrNull()?.let(docs::getOrNull)?.let { d -> d.ids[id]?.let(d.blocks::getOrNull) }
        }
        return ParsedBook(meta, chapters, notes, cover())
    }

    private fun notes(blocks: List<Block>, find: (String) -> Block?): Map<String, String> =
        blocks.asSequence().flatMap { it.marks }.filter { it.kind == MarkKind.NOTE }.mapNotNull { it.ref }.distinct().mapNotNull { r -> find(r)?.let { r to it.text } }.toMap()

    private companion object {
        val FILEPOS = Regex("""filepos\s*=\s*["']?(\d{1,10})["']?""", RegexOption.IGNORE_CASE)
        val PAGEBREAK = Regex("""<mbp:pagebreak[^>]*>(\s*</mbp:pagebreak>)?""", RegexOption.IGNORE_CASE)
        val POS = Regex("""kindle:pos:fid:([0-9A-Va-v]{4}):off:([0-9A-Va-v]{10})""")
        val EMBED = Regex("""kindle:embed:([0-9A-Va-v]{4})""")
        val LANGS = mapOf(9 to "en", 25 to "ru", 34 to "uk", 35 to "be", 7 to "de", 12 to "fr", 10 to "es", 16 to "it", 21 to "pl")
    }
}

internal fun ByteArray.u16(at: Int): Int {
    if (at < 0 || at + 2 > size) throw BookException(BookError.DAMAGED, "cut record")
    return ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)
}
internal fun ByteArray.u32(at: Int): Int = (u16(at) shl 16) or u16(at + 2)
internal fun ByteArray.has(s: String, at: Int): Boolean = at >= 0 && at + s.length <= size && s.indices.all { this[at + it].toInt() == s[it].code }
/** Число переменной длины: по семь бит, последний байт помечен старшим. */
private fun ByteArray.vwi(cur: IntArray): Int {
    var v = 0
    while (cur[0] < size) { val b = this[cur[0]++].toInt(); v = (v shl 7) or (b and 0x7F); if (b and 0x80 != 0) break }
    return v
}
private fun ByteArray.indexOf(b: Byte, from: Int): Int { var i = from; while (i < size) { if (this[i] == b) return i; i++ }; return size - 1 }
private fun ByteArray.find(s: String, from: Int): Int { for (i in from..minOf(size - s.length, 100_000)) if (has(s, i)) return i; return -1 }
