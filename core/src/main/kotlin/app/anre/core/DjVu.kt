package app.anre.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/** Картинка страницы: точки сверху вниз, 0xAARRGGBB. */
class Raster(val width: Int, val height: Int, val pixels: IntArray)

/**
 * DJVU: сканированная книга. Страница собирается из слоёв: фон (вейвлеты IW44 или JPEG), чёрная маска букв (JB2) и её цвет.
 * Рисуется сразу в нужном размере, поэтому скан в 600 точек на дюйм не требует памяти на всю страницу.
 */
class DjVu(file: File, private val jpeg: (ByteArray) -> Raster? = { null }) : AutoCloseable {
    private class Chunk(val id: String, val at: Long, val size: Int)

    private val raf = RandomAccessFile(file, "r")
    private val pages = ArrayList<Long>()
    private val parts = HashMap<String, Long>()
    /** Словарь букв обычно общий на десяток страниц: последний держим готовым. */
    private var shared: Pair<Long, Jb2.Dict>? = null
    val count: Int get() = pages.size

    init { try { guard { open() } } catch (e: Throwable) { raf.close(); throw e } }

    private fun open() {
        if (raf.length() < 16) throw bad("cut file")
        val head = read(0, 16)
        if (!head.has("AT&TFORM", 0)) throw bad("not djvu")
        when (String(head, 12, 4, Charsets.ISO_8859_1)) {
            "DJVU", "PM44", "BM44" -> pages += 4L
            "DJVM" -> {
                val dir = chunks(4).firstOrNull { it.id == "DIRM" } ?: throw bad("no directory")
                val b = read(dir.at, dir.size)
                if (b[0].toInt() and 0x80 == 0) throw BookException(BookError.UNSUPPORTED, "indirect djvu")
                val n = b.u16(1)
                val offsets = IntArray(n) { b.u32(3 + it * 4) }
                val s = Bzz.unpack(b, 3 + n * 4, b.size)
                val flags = IntArray(n) { s.getOrElse(n * 3 + it) { 0 }.toInt() and 0xFF }
                var p = n * 4
                fun name(): String { val e = (p until s.size).firstOrNull { s[it] == 0.toByte() } ?: s.size; return s.decodeToString(minOf(p, e), e).also { p = e + 1 } }
                for (i in 0 until n) {
                    val id = name()
                    if (flags[i] and 0x80 != 0) name()
                    if (flags[i] and 0x40 != 0) name()
                    val at = offsets[i].toLong() and 0xFFFFFFFFL
                    parts[id] = at
                    if (flags[i] and 0x3F == 1) pages += at
                }
            }
            else -> throw bad("unknown form")
        }
        if (pages.isEmpty()) throw BookException(BookError.EMPTY)
    }

    private fun read(at: Long, size: Int): ByteArray {
        if (at < 0 || size < 0 || at + size > raf.length()) throw bad("cut file")
        raf.seek(at)
        return ByteArray(size).also { raf.readFully(it) }
    }

    /** Части составного блока FORM, который начинается в [at]. */
    private fun chunks(at: Long): List<Chunk> {
        val h = read(at, 12)
        if (!h.has("FORM", 0)) throw bad("no form")
        val end = minOf(raf.length(), at + 8 + (h.u32(4).toLong() and 0xFFFFFFFFL))
        val out = ArrayList<Chunk>()
        var p = at + 12
        while (p + 8 <= end) {
            val c = read(p, 8)
            val size = c.u32(4)
            if (size < 0 || p + 8 + size > raf.length()) throw bad("cut chunk")
            out += Chunk(String(c, 0, 4, Charsets.ISO_8859_1), p + 8, size)
            p += 8L + size + (size and 1)
        }
        return out
    }

    /** Размер страницы в точках скана с учётом поворота. */
    fun size(page: Int): Pair<Int, Int> = guard {
        val info = chunks(pages[page]).firstOrNull { it.id == "INFO" }?.let { read(it.at, minOf(it.size, 10)) } ?: return@guard 1000 to 1400
        val turned = info.getOrElse(9) { 0 }.toInt() and 7 in setOf(5, 6)
        if (turned) info.u16(2) to info.u16(0) else info.u16(0) to info.u16(2)
    }

    /** Рисует страницу шириной не больше [width]: крупнее скана она не бывает. */
    fun render(page: Int, width: Int): Raster = guard {
        val all = ArrayList<Chunk>()
        fun collect(at: Long, depth: Int) { for (c in chunks(at)) { all += c; if (c.id == "INCL" && depth < 4) parts[read(c.at, c.size).decodeToString().trim('\u0000', '\n', ' ')]?.let { collect(it, depth + 1) } } }
        collect(pages[page], 0)
        fun first(id: String) = all.firstOrNull { it.id == id }?.let { read(it.at, it.size) }
        fun waves(vararg ids: String): Iw44? = all.filter { it.id in ids }.ifEmpty { null }?.let { l -> Iw44().also { x -> l.forEach { c -> x.add(read(c.at, c.size)) } } }

        val back = waves("BG44", "PM44", "BM44")
        val info = first("INFO")
        val w = info?.u16(0) ?: back?.width ?: 0
        val h = info?.u16(2) ?: back?.height ?: 0
        if (w == 0 || h == 0) throw bad("no size")
        val turn = when (info?.getOrNull(9)?.toInt()?.and(7)) { 6 -> 1; 2 -> 2; 5 -> 3; else -> 0 }
        val want = if (turn and 1 == 1) (width.toLong() * w / h).toInt() else width
        val tw = want.coerceIn(1, w)
        val th = (h.toLong() * tw / w).toInt().coerceIn(1, 4 * tw + 4000)

        val out = IntArray(tw * th) { -1 }
        if (back != null) paint(back.raster(tw), out, tw, th, w, h, back.width, back.height)
        else first("BGjp")?.let(jpeg)?.let { r -> paint(r, out, tw, th, w, h, r.width, r.height) }

        // Маска в кодировке факса почти не встречается: лучше сказать об этом, чем показать страницу без букв.
        if (all.any { it.id == "Smmr" }) throw BookException(BookError.UNSUPPORTED, "fax mask")
        first("Sjbz")?.let { data ->
            val dictAt = all.firstOrNull { it.id == "Djbz" }
            val image = Jb2(data).image {
                if (dictAt == null) throw bad("no shapes")
                shared?.takeIf { it.first == dictAt.at }?.second ?: Jb2(read(dictAt.at, dictAt.size)).dict().also { shared = dictAt.at to it }
            }
            val palette = first("FGbz")?.let { Palette(it) }
            val fore = if (palette == null) (waves("FG44")?.let { it.raster(it.width) } ?: first("FGjp")?.let(jpeg)) else null
            ink(image, palette, fore, out, tw, th, w, h)
        }
        turned(Raster(tw, th, out), turn)
    }

    private class Palette(b: ByteArray) {
        private val n = b.u16(1)
        val colors = IntArray(n) { i -> val p = 3 + i * 3; -0x1000000 or ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p].toInt() and 0xFF) }
        private val index: ByteArray? = if (b[0].toInt() and 0x80 != 0) Bzz.unpack(b, 3 + n * 3 + 3, b.size) else null
        fun of(blit: Int): Int = colors.getOrElse(if (index != null && blit * 2 + 1 < index.size) index.u16(blit * 2) else 0) { -0x1000000 }
    }

    /** Растягивает фон на страницу. Фон хранится в целое число раз мельче скана. */
    private fun paint(r: Raster, out: IntArray, tw: Int, th: Int, w: Int, h: Int, fullW: Int, fullH: Int) {
        val rx = reduction(w, fullW).toFloat() * fullW / r.width
        val ry = reduction(h, fullH).toFloat() * fullH / r.height
        val kx = w.toFloat() / tw / rx
        val ky = h.toFloat() / th / ry
        for (y in 0 until th) {
            val fy = ((y + 0.5f) * ky - 0.5f).coerceIn(0f, r.height - 1f)
            val y0 = fy.toInt(); val y1 = minOf(y0 + 1, r.height - 1); val v = ((fy - y0) * 256).toInt()
            for (x in 0 until tw) {
                val fx = ((x + 0.5f) * kx - 0.5f).coerceIn(0f, r.width - 1f)
                val x0 = fx.toInt(); val x1 = minOf(x0 + 1, r.width - 1); val u = ((fx - x0) * 256).toInt()
                val a = r.pixels[y0 * r.width + x0]; val b = r.pixels[y0 * r.width + x1]; val c = r.pixels[y1 * r.width + x0]; val d = r.pixels[y1 * r.width + x1]
                out[y * tw + x] = if (a == b && c == d && a == c) a else mix(mix(a, b, u), mix(c, d, u), v)
            }
        }
    }

    private fun reduction(full: Int, small: Int): Int = (1..16).firstOrNull { (full + it - 1) / it == small } ?: maxOf(1, Math.round(full.toFloat() / small))

    private fun mix(a: Int, b: Int, t: Int): Int {
        if (t == 0) return a
        val rb = ((a and 0xFF00FF) * (256 - t) + (b and 0xFF00FF) * t) ushr 8 and 0xFF00FF
        val g = ((a and 0xFF00) * (256 - t) + (b and 0xFF00) * t) ushr 8 and 0xFF00
        return -0x1000000 or rb or g
    }

    /** Буквы: считаем, какую часть каждой точки экрана закрыла краска. */
    private fun ink(m: Jb2.Image, palette: Palette?, fore: Raster?, out: IntArray, tw: Int, th: Int, w: Int, h: Int) {
        val cover = IntArray(tw * th)
        val color = if (palette != null) IntArray(tw * th) else null
        val mx = IntArray(w) { (it.toLong() * tw / w).toInt() }
        val my = IntArray(h) { (it.toLong() * th / h).toInt() }
        var work = 0L
        for ((i, b) in m.blits.withIndex()) {
            val s = b.shape
            work += s.bits.size
            if (work > 60L * w * h + 1_000_000) throw bad("too much ink")
            val c = palette?.of(i) ?: 0
            for (sy in 0 until s.h) {
                val y = h - 1 - (b.bottom + sy)
                if (y !in 0 until h) continue
                val row = my[y] * tw
                val from = sy * s.w
                for (sx in 0 until s.w) if (s.bits[from + sx].toInt() != 0) {
                    val x = b.left + sx
                    if (x in 0 until w) { val k = row + mx[x]; cover[k]++; if (color != null) color[k] = c }
                }
            }
        }
        val cx = IntArray(tw).also { a -> mx.forEach { a[it]++ } }
        val cy = IntArray(th).also { a -> my.forEach { a[it]++ } }
        for (y in 0 until th) for (x in 0 until tw) {
            val k = y * tw + x
            if (cover[k] == 0) continue
            val ink = when {
                color != null -> color[k]
                fore != null -> fore.pixels[(y.toLong() * fore.height / th).toInt() * fore.width + (x.toLong() * fore.width / tw).toInt()]
                else -> -0x1000000
            }
            out[k] = mix(out[k], ink, minOf(256, cover[k] * 256 / (cx[x] * cy[y])))
        }
    }

    private fun turned(r: Raster, turn: Int): Raster {
        if (turn == 0) return r
        val w = r.width; val h = r.height
        val p = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val c = r.pixels[y * w + x]
            when (turn) { 1 -> p[(w - 1 - x) * h + y] = c; 2 -> p[(h - 1 - y) * w + (w - 1 - x)] = c; else -> p[x * h + (h - 1 - y)] = c }
        }
        return if (turn == 2) Raster(w, h, p) else Raster(h, w, p)
    }

    override fun close() = raf.close()

    private fun <T> guard(block: () -> T): T = try { block() } catch (e: BookException) { throw e } catch (e: java.io.IOException) { throw BookException(BookError.DAMAGED, "djvu", e) }
        catch (e: RuntimeException) { throw BookException(BookError.DAMAGED, "djvu", e) }
        catch (e: OutOfMemoryError) { throw BookException(BookError.TOO_LARGE, "djvu", e) }
}

private fun bad(s: String) = BookException(BookError.DAMAGED, "djvu: $s")

/** Двоичный арифметический распаковщик ZP: им сжато всё содержимое DJVU. Состояние контекста — номер строки таблицы. */
internal class Zp(private val data: ByteArray, private var at: Int, private val end: Int) {
    private var a = 0
    private var code: Int
    private var fence = 0
    private var buffer = 0
    private var bits = 0
    private var spare = 25

    init { code = (byte() shl 8) or byte(); fill(); fence = minOf(code, 0x7FFF) }

    private fun byte(): Int = if (at < end) data[at++].toInt() and 0xFF else 0xFF
    private fun fill() {
        while (bits <= 24) {
            // За концом данных идут единицы, но бесконечно читать их незачем: файл испорчен.
            if (at >= end && --spare < 1) throw bad("no data")
            buffer = (buffer shl 8) or byte()
            bits += 8
        }
    }

    private fun shift(n: Int, z: Int) {
        bits -= n
        a = (z shl n) and 0xFFFF
        code = ((code shl n) and 0xFFFF) or ((buffer ushr bits) and ((1 shl n) - 1))
        if (bits < 16) fill()
        fence = minOf(code, 0x7FFF)
    }

    private fun split(z: Int, sure: Int): Int =
        if (z > code) { val r = 0x10000 - z; a += r; code += r; shift(Integer.numberOfLeadingZeros((a.inv() shl 16) or 0xFFFF), a); sure xor 1 }
        else { shift(1, z); sure }

    fun bit(ctx: ByteArray, i: Int): Int {
        val c = ctx[i].toInt() and 0xFF
        var z = a + P[c]
        if (z <= fence) { a = z; return c and 1 }
        val d = 0x6000 + ((z + a) shr 2)
        if (z > d) z = d
        if (z > code) ctx[i] = DOWN[c] else if (a >= M[c]) ctx[i] = UP[c]
        return split(z, c and 1)
    }

    /** Бит без контекста. */
    fun bit(): Int = split(0x8000 + (a shr 1), 0)
    fun waveBit(): Int = split(0x8000 + ((a + a + a) shr 3), 0)

    private companion object {
        /** Таблица вероятностей из описания формата: p, m, следующее состояние при угаданном и неугаданном бите. */
        const val TABLE = "8000000054918000000003048000000004036bbd10a505016bbd10a506025d451f2807035d451f28080451b92bd3090551b92bd30a06481336e30b07481336e30c083fd5408c0d093fd5408c0e0a38b148fd0f0b38b148fd100c" +
            "3275505d110d3275505d120e2cfd56d0130f2cfd56d0141028255c71151128255c71161223ab615b171323ab615b18141f8765a519151f8765a51a161bbb69621b171bbb69621c1818456ca21d1918456ca21e1a15236f741f1b" +
            "15236f74201c125371e6211d125371e6221e0fcf7404231f0fcf740424200d9575d625210d9575d626220b9d776827230b9d7768282409e378c2292509e378c22a26086179ea2b27086179ea2c2807117ae72d2907117ae72e2a" +
            "05f17bbe2f2b05f17bbe302c04f97c75312d04f97c75322e04257d0f332f04257d0f343003717d91353103717d91363202d97dfe373302d97dfe383402597e5a393502597e5a3a3601ed7ea63b3701ed7ea63c3801937ee63d39" +
            "01937ee63e3a01497f1a3f3b01497f1a403c010b7f45413d010b7f45423e00d57f6b433f00d57f6b444000a57f8d454100a57f8d4642007b7faa4743007b7faa484400577fc3494500577fc34a46003b7fd74b47003b7fd74c48" +
            "00237fe74d4900237fe74e4a00137ff24f4b00137ff2504c00077ffa514d00077ffa524e00017fff514f00017fff525056950000095524ee000056e28000000005060d30000058b0481a0000598f048100005a8a357900005b8d" +
            "017a00005c7024ef00005d87007b00005e68197800005f8500280000606410ca00006181000d000052620b5d0000637f003400004c48078a0000657d00a000004666050f0000677b01170000423c03580000697901ea00006a6e" +
            "023400006b7701440000426c017300006d75023400003c3600f500006f7303530000383000a10000457105c500007286011a0000413b03cf0000748401aa00003d3702850000768202860000393301ab0000788003d30000352f" +
            "011a00007a7e05c50000312900ba00007c3e08ad00002b25007a000048420ccc0000271f01eb00003c3613020000211902e6000038321b8100001d83045e0000342e24ef0000171106900000302828650000170f09de00002a88" +
            "3987000089070dc8000026202c990000158b10ca00008cac3b5f00000f090b5d00008eaa569500000955078a000090a8800000008df8050f000092a624ee000093f70358000094a40d30000095c50234000096a204810000975f" +
            "0173000098a0017a000099ad00f500009a9e007b00009ba500a10000469c002800009da1011a0000423c000d0000519f01aa00003e38003400004b47028600003a3400a0000045a303d30000363001170000413b05c50000322a" +
            "01ea0000a7ab08ad00002c260144000041a90ccc00002820023400003b3513020000221a03530000372f1b8100001eae05c50000afc124ef0000181203cf0000b1bf2b740000b2de02850000b3bd201d0000b4da01ab0000b5bb" +
            "17150000b6d8011a0000b7b90fb70000b8d600ba0000453d0a670000bad401eb00003b3506e70000bcd202e60000373104960000bed0045e0000332d030d0000c0ce069000002f2702060000c2cc09de000029c301550000c4ca" +
            "0dc80000251f00e10000c6c82b740000c7f3009400004840201d0000c9ef018800003e3817150000cbed025200003a340fb70000cdeb0383000036300a670000cfe905470000322c06e70000d1e707e200002e2604960000d3e5" +
            "0bc000002822030d0000d5e311780000241c02060000d7e119da00001e1601550000d9df24ef00001a1000e10000dbdd320e000014dc00940000473f432a00000e08018800003d37447d00000ee00252000039335ece00000802" +
            "03830000352f80000000e45705470000312b481a0000e6f607e200002d2535790000e8f40bc00000272124ef0000eaee11780000231b197800008aec19da00001d1528650000181024ef0000190f39870000f008320e000013f1" +
            "2c99000016f2432a00000d073b5f0000100a447d00000df5569500000a025ece0000070180000000f45380000000f9fa569500000a02481a0000598f481a0000e6f6"
        private fun hex(at: Int, n: Int) = if (at + n <= TABLE.length) TABLE.substring(at, at + n).toInt(16) else 0
        val P = IntArray(256) { hex(it * 12, 4) }
        val M = IntArray(256) { hex(it * 12 + 4, 4) }
        val UP = ByteArray(256) { hex(it * 12 + 8, 2).toByte() }
        val DOWN = ByteArray(256) { hex(it * 12 + 10, 2).toByte() }
    }
}

/** Сжатие BZZ: перестановка Барроуза — Уилера поверх ZP. */
internal object Bzz {
    private const val BLOCK = 4 * 1024 * 1024

    fun unpack(data: ByteArray, from: Int, to: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val zp = Zp(data, from, to)
        val ctx = ByteArray(300)
        while (true) { val b = block(zp, ctx) ?: return out.toByteArray(); out.write(b, 0, b.size); if (out.size() > 64 * 1024 * 1024) throw bad("too long") }
    }

    private fun raw(zp: Zp, bits: Int): Int { var n = 0; repeat(bits) { n = (n shl 1) or zp.bit() }; return n }

    private fun block(zp: Zp, ctx: ByteArray): ByteArray? {
        val size = raw(zp, 24)
        if (size == 0) return null
        if (size > BLOCK) throw bad("block size")
        var speed = 0
        if (zp.bit() == 1) { speed++; if (zp.bit() == 1) speed++ }
        val data = ByteArray(size)
        val order = ByteArray(256) { it.toByte() }
        val freq = LongArray(4)
        var add = 4L
        var rank = 3
        var marker = -1
        for (i in 0 until size) {
            val c = minOf(2, rank)
            rank = when {
                zp.bit(ctx, c) == 1 -> 0
                zp.bit(ctx, 3 + c) == 1 -> 1
                else -> {
                    var at = 6
                    var bits = 1
                    var r = 256
                    while (bits <= 7) {
                        if (zp.bit(ctx, at) == 1) {
                            var n = 1
                            repeat(bits) { n = (n shl 1) or zp.bit(ctx, at + n) }
                            r = n
                            break
                        }
                        at += 1 shl bits
                        bits++
                    }
                    r
                }
            }
            if (rank == 256) { marker = i; continue }
            data[i] = order[rank]
            add += add shr speed
            if (add > 0x10000000) { add = add shr 24; for (k in 0 until 4) freq[k] = freq[k] shr 24 }
            var f = add
            if (rank < 4) f += freq[rank]
            var k = rank
            while (k >= 4) { order[k] = order[k - 1]; k-- }
            while (k > 0 && f >= freq[k - 1]) { order[k] = order[k - 1]; freq[k] = freq[k - 1]; k-- }
            order[k] = data[i]
            freq[k] = f
        }
        if (marker < 1) throw bad("no marker")
        val count = IntArray(256)
        val place = IntArray(size)
        for (i in 0 until size) if (i != marker) { val c = data[i].toInt() and 0xFF; place[i] = (c shl 24) or count[c]++ }
        var last = 1
        for (i in 0 until 256) { val n = count[i]; count[i] = last; last += n }
        val out = ByteArray(size - 1)
        var i = 0
        for (n in size - 2 downTo 0) { val p = place[i]; val c = p ushr 24; out[n] = c.toByte(); i = count[c] + (p and 0xFFFFFF); if (i >= size) throw bad("block") }
        if (i != marker) throw bad("block")
        return out
    }
}

/** Маска букв JB2: каждая буква хранится один раз, а на странице — только её место. */
internal class Jb2(data: ByteArray) {
    /** Точки снизу вверх, по байту на точку. */
    class Shape(val w: Int, val h: Int) {
        val bits = ByteArray(w * h)
        var left = 0; var right = -1; var bottom = 0; var top = -1

        fun measure() {
            left = w; right = -1; bottom = h; top = -1
            for (y in 0 until h) for (x in 0 until w) if (bits[y * w + x].toInt() != 0) { if (x < left) left = x; if (x > right) right = x; if (y < bottom) bottom = y; if (y > top) top = y }
            if (right < 0) { left = 0; bottom = 0 }
        }

        /** Строка со сдвигом; за краями буквы пусто. */
        fun row(y: Int, shift: Int, to: ByteArray) {
            to.fill(0)
            if (y !in 0 until h) return
            val a = maxOf(0, -shift - PAD)
            val b = minOf(to.size, w - shift + PAD)
            val from = maxOf(0, PAD - shift)
            if (b > from && a >= 0) System.arraycopy(bits, y * w + from - PAD + shift, to, from, b - from)
        }
    }

    class Blit(val left: Int, val bottom: Int, val shape: Shape)
    class Dict(val shapes: List<Shape>)
    class Image(val w: Int, val h: Int, val blits: List<Blit>)

    private val zp = Zp(data, 0, data.size)
    private val direct = ByteArray(1024)
    private val cross = ByteArray(2048)
    private val flag = ByteArray(2)

    // Числа записаны деревом двоичных решений; у каждого узла свой контекст.
    private var state = ByteArray(4096)
    private var left = IntArray(4096)
    private var right = IntArray(4096)
    private var cells = 1
    private val roots = IntArray(16)
    private var pixels = 0L

    private fun number(low0: Int, high0: Int, kind: Int): Int {
        var low = low0; var high = high0
        var negative = false
        var cutoff = 0
        var phase = 1
        var range = -1
        var from = -1
        var side = 0
        while (range != 1) {
            var c = if (from < 0) roots[kind] else if (side == 1) right[from] else left[from]
            if (c == 0) {
                if (cells == state.size) { val n = cells * 2; if (n > 1 shl 22) throw bad("contexts"); state = state.copyOf(n); left = left.copyOf(n); right = right.copyOf(n) }
                c = cells++
                state[c] = 0; left[c] = 0; right[c] = 0
                if (from < 0) roots[kind] = c else if (side == 1) right[from] = c else left[from] = c
            }
            val yes = low >= cutoff || (high >= cutoff && zp.bit(state, c) == 1)
            from = c
            side = if (yes) 1 else 0
            when (phase) {
                1 -> { negative = !yes; if (negative) { val t = -low - 1; low = -high - 1; high = t }; phase = 2; cutoff = 1 }
                2 -> if (yes) { cutoff += cutoff + 1; if (cutoff > 1 shl 28) throw bad("number") } else { phase = 3; range = (cutoff + 1) / 2; if (range == 1) cutoff = 0 else cutoff -= range / 2 }
                else -> { range /= 2; if (range != 1) { if (yes) cutoff += range / 2 else cutoff -= range / 2 } else if (!yes) cutoff-- }
            }
        }
        return if (negative) -cutoff - 1 else cutoff
    }

    private fun size(w: Int, h: Int): Shape {
        if (w !in 0..0xFFFF || h !in 0..0xFFFF) throw bad("shape size")
        pixels += w.toLong() * h
        if (pixels > 64L * 1024 * 1024) throw BookException(BookError.TOO_LARGE, "djvu shapes")
        return Shape(w, h)
    }

    private fun plain(): Shape {
        val s = size(number(0, BIG, ABS_W), number(0, BIG, ABS_H))
        val w = s.w
        var up2 = ByteArray(w + 2 * PAD); var up1 = ByteArray(w + 2 * PAD); var up0 = ByteArray(w + 2 * PAD)
        for (y in s.h - 1 downTo 0) {
            var c = (up2[PAD - 1].toInt() shl 9) or (up2[PAD].toInt() shl 8) or (up2[PAD + 1].toInt() shl 7) or
                (up1[PAD - 2].toInt() shl 6) or (up1[PAD - 1].toInt() shl 5) or (up1[PAD].toInt() shl 4) or (up1[PAD + 1].toInt() shl 3) or (up1[PAD + 2].toInt() shl 2)
            for (x in 0 until w) {
                val b = zp.bit(direct, c)
                up0[PAD + x] = b.toByte()
                c = ((c shl 1) and 0x37A) or (up1[PAD + x + 3].toInt() shl 2) or (up2[PAD + x + 2].toInt() shl 7) or b
            }
            System.arraycopy(up0, PAD, s.bits, y * w, w)
            val t = up2; up2 = up1; up1 = up0; up0 = t; up0.fill(0)
        }
        s.measure()
        return s
    }

    /** Буква, похожая на уже известную: записаны только отличия. */
    private fun refined(like: Shape): Shape {
        val s = size(like.right - like.left + 1 + number(-BIG - 1, BIG, REL_W), like.top - like.bottom + 1 + number(-BIG - 1, BIG, REL_H))
        val w = s.w
        val dx = (w / 2 - w + 1) - ((like.right - like.left + 1) / 2 - like.right)
        val dy = (s.h / 2 - s.h + 1) - ((like.top - like.bottom + 1) / 2 - like.top)
        var up1 = ByteArray(w + 2 * PAD); var up0 = ByteArray(w + 2 * PAD)
        var x1 = ByteArray(w + 2 * PAD); var x0 = ByteArray(w + 2 * PAD); var xd = ByteArray(w + 2 * PAD)
        like.row(s.h - 1 + dy + 1, dx, x1); like.row(s.h - 1 + dy, dx, x0); like.row(s.h - 1 + dy - 1, dx, xd)
        for (y in s.h - 1 downTo 0) {
            for (x in PAD until w + PAD) {
                val c = (up1[x - 1].toInt() shl 10) or (up1[x].toInt() shl 9) or (up1[x + 1].toInt() shl 8) or (up0[x - 1].toInt() shl 7) or (x1[x].toInt() shl 6) or
                    (x0[x - 1].toInt() shl 5) or (x0[x].toInt() shl 4) or (x0[x + 1].toInt() shl 3) or (xd[x - 1].toInt() shl 2) or (xd[x].toInt() shl 1) or xd[x + 1].toInt()
                up0[x] = zp.bit(cross, c).toByte()
            }
            System.arraycopy(up0, PAD, s.bits, y * w, w)
            var t = up1; up1 = up0; up0 = t; up0.fill(0)
            t = x1; x1 = x0; x0 = xd; xd = t
            like.row(y - 1 + dy - 1, dx, xd)
        }
        s.measure()
        return s
    }

    fun dict(): Dict = Dict(run(null).first)
    fun image(shared: () -> Dict): Image = run(shared).second ?: throw bad("no page")

    private fun run(shared: (() -> Dict)?): Pair<List<Shape>, Image?> {
        val library = ArrayList<Shape>()
        val blits = ArrayList<Blit>()
        var started = false
        var w = 0; var h = 0
        var lastLeft = 0; var lastRight = 0; var lastBottom = 0; var rowLeft = 0; var rowBottom = 0
        val short = IntArray(3)
        var turn = 0

        fun put(shape: Shape, width: Int, height: Int, ox: Int, oy: Int) {
            if (!started) throw bad("order")
            val l: Int; val b: Int
            if (zp.bit(flag, 0) == 1) {
                l = rowLeft + number(-BIG - 1, BIG, X_LAST)
                val top = rowBottom + number(-BIG - 1, BIG, Y_LAST)
                b = top - height + 1
                rowLeft = l; rowBottom = b; lastBottom = b
                short.fill(b)
            } else {
                l = lastRight + number(-BIG - 1, BIG, X_NOW)
                b = lastBottom + number(-BIG - 1, BIG, Y_NOW)
                turn = (turn + 1) % 3
                short[turn] = b
                // Строка держится на средней из трёх последних букв: хвостатая «у» её не собьёт.
                lastBottom = maxOf(minOf(short[0], short[1]), minOf(maxOf(short[0], short[1]), short[2]))
            }
            lastLeft = l; lastRight = l + width - 1
            blits += Blit(l - 1 - ox, b - 1 - oy, shape)
            if (blits.size > 1_000_000) throw bad("too many marks")
        }
        fun known(): Shape { if (library.isEmpty()) throw bad("no shapes"); return library[number(0, library.size - 1, MATCH)] }

        while (true) {
            val type = number(0, 11, RECORD)
            if (shared == null && type in setOf(1, 3, 4, 6, 7, 8)) throw bad("mark in dictionary")
            when (type) {
                0 -> {
                    w = number(0, BIG, PAGE); h = number(0, BIG, PAGE)
                    if (shared != null && (w == 0 || h == 0)) throw bad("page size")
                    lastLeft = 1 + w; rowLeft = 0; rowBottom = h; lastRight = 0; lastBottom = h
                    short.fill(h); turn = 0
                    started = true
                    zp.bit(flag, 1)
                }
                1 -> { val s = plain(); library += s; put(s, s.w, s.h, 0, 0) }
                2 -> library += plain()
                3 -> { val s = plain(); put(s, s.w, s.h, 0, 0) }
                4 -> { val s = refined(known()); library += s; put(s, s.w, s.h, 0, 0) }
                5 -> library += refined(known())
                6 -> { val s = refined(known()); put(s, s.w, s.h, 0, 0) }
                7 -> { val s = known(); put(s, s.right - s.left + 1, s.top - s.bottom + 1, s.left, s.bottom) }
                8 -> { val s = plain(); val l = number(1, w, ABS_X); val top = number(1, h, ABS_Y); blits += Blit(l - 1, top - s.h, s) }
                9 -> if (!started) {
                    val n = number(0, BIG, INHERITED)
                    if (n > 0) { val d = shared?.invoke() ?: throw bad("nested dictionary"); if (d.shapes.size != n) throw bad("wrong dictionary"); library += d.shapes }
                } else { cells = 1; roots.fill(0) }
                10 -> { val n = number(0, BIG, COMMENT); repeat(n) { number(0, 255, COMMENT_BYTE) } }
                else -> { if (!started) throw bad("no start"); return library to if (shared == null) null else Image(w, h, blits) }
            }
        }
    }

    private companion object {
        const val PAD = 4
        const val BIG = 262142
        const val RECORD = 0; const val MATCH = 1; const val ABS_W = 2; const val ABS_H = 3; const val REL_W = 4; const val REL_H = 5; const val PAGE = 6; const val INHERITED = 7
        const val X_LAST = 8; const val Y_LAST = 9; const val X_NOW = 10; const val Y_NOW = 11; const val ABS_X = 12; const val ABS_Y = 13; const val COMMENT = 14; const val COMMENT_BYTE = 15
    }
}

/** Вейвлетная картинка IW44: приходит порциями, каждая уточняет предыдущие. */
internal class Iw44 {
    var width = 0; private set
    var height = 0; private set
    private var delay = -1
    private var half = false
    private var serial = 0
    private var slices = 0
    private var y: Plane? = null
    private var cb: Plane? = null
    private var cr: Plane? = null

    fun add(b: ByteArray) {
        if ((b[0].toInt() and 0xFF) != serial) throw bad("wave order")
        var p = 2
        val total = slices + (b[1].toInt() and 0xFF)
        if (serial == 0) {
            val major = b[2].toInt() and 0xFF
            val minor = b[3].toInt() and 0xFF
            if (major and 0x7F != 1 || minor > 2) throw BookException(BookError.UNSUPPORTED, "wave version")
            width = b.u16(4); height = b.u16(6); p = 8
            if (width == 0 || height == 0) throw bad("wave size")
            if (width.toLong() * height > 100_000_000) throw BookException(BookError.TOO_LARGE, "wave size")
            delay = 0
            if (minor >= 2) { val d = b[p++].toInt() and 0xFF; delay = d and 0x7F; half = d and 0x80 == 0 }
            if (major and 0x80 != 0) delay = -1
            y = Plane(width, height)
            if (delay >= 0) { cb = Plane(width, height); cr = Plane(width, height) }
        }
        val zp = Zp(b, p, b.size)
        var more = true
        while (more && slices < total) {
            more = y!!.slice(zp)
            if (cb != null && delay <= slices) { more = cb!!.slice(zp) or more; more = cr!!.slice(zp) or more }
            slices++
        }
        serial++
    }

    /** Картинка не мельче [want] точек в ширину, если такая есть. */
    fun raster(want: Int): Raster {
        var s = 1
        while (s < 16 && width / (s * 2) >= want) s *= 2
        val w = (width + s - 1) / s
        val h = (height + s - 1) / s
        val out = IntArray(w * h)
        val a = y!!.build(s, false)
        val color = cb != null
        val b = if (color) cb!!.build(s, half) else a
        val c = if (color) cr!!.build(s, half) else a
        val row = y!!.stride(s)
        for (i in 0 until h) for (j in 0 until w) {
            val k = i * row + j
            val v = level(a[k])
            val rgb = if (color) {
                val u = level(b[k]); val r = level(c[k])
                val t2 = r + (r shr 1)
                val t3 = v + 128 - (u shr 2)
                ((v + 128 + t2).coerceIn(0, 255) shl 16) or ((t3 - (t2 shr 1)).coerceIn(0, 255) shl 8) or (t3 + (u shl 1)).coerceIn(0, 255)
            } else (127 - v) * 0x10101
            out[(h - 1 - i) * w + j] = -0x1000000 or rgb
        }
        return Raster(w, h, out)
    }

    private fun level(x: Short) = ((x + 32) shr 6).coerceIn(-128, 127)

    private class Plane(private val w: Int, private val h: Int) {
        private val bw = (w + 31) / 32
        private val bh = (h + 31) / 32
        /** 64 группы по 16 коэффициентов на каждый квадрат 32×32; пустые не хранятся. */
        private val groups = arrayOfNulls<ShortArray>(bw * bh * 64)
        private val low = IntArray(16) { if (it < 4) QUANT[it] else QUANT[4 + (it - 4) / 4] }
        private val high = IntArray(10) { if (it == 0) 0 else QUANT[6 + it] }
        private var band = 0
        private var done = false
        private val start = ByteArray(32)
        private val bucket = ByteArray(80)
        private val single = ByteArray(2)
        private val coef = IntArray(256)
        private val group = IntArray(16)

        fun slice(zp: Zp): Boolean {
            if (done) return false
            val empty = if (band == 0) {
                var none = true
                for (i in 0 until 16) { coef[i] = if (low[i] in 1..0x7FFF) { none = false; UNKNOWN } else ZERO }
                none
            } else high[band] !in 1..0x7FFF
            if (!empty) for (b in 0 until bw * bh) buckets(zp, b * 64)
            high[band] = high[band] shr 1
            if (band == 0) for (i in 0 until 16) low[i] = low[i] shr 1
            if (++band == 10) { band = 0; if (high[9] == 0) { done = true; return false } }
            return true
        }

        private fun buckets(zp: Zp, block: Int) {
            val first = FIRST[band]
            val n = COUNT[band]
            var all = 0
            for (g in 0 until n) {
                val c = groups[block + first + g]
                var s = 0
                for (i in 0 until 16) {
                    val k = g * 16 + i
                    val t = if (band == 0 && coef[k] == ZERO) ZERO else if (c != null && c[i].toInt() != 0) ACTIVE else UNKNOWN
                    coef[k] = t; s = s or t
                }
                group[g] = s; all = all or s
            }
            if (n < 16 || all and ACTIVE != 0) all = all or NEW else if (all and UNKNOWN != 0 && zp.bit(single, 1) == 1) all = all or NEW
            if (all and NEW != 0) {
                for (g in 0 until n) if (group[g] and UNKNOWN != 0) {
                    var c = 0
                    if (band > 0) {
                        val k = (first + g) shl 2
                        val up = groups[block + (k shr 4)]
                        if (up != null) { val i = k and 15; if (up[i].toInt() != 0) c++; if (up[i + 1].toInt() != 0) c++; if (up[i + 2].toInt() != 0) c++; if (c < 3 && up[i + 3].toInt() != 0) c++ }
                    }
                    if (all and ACTIVE != 0) c = c or 4
                    if (zp.bit(bucket, band * 8 + c) == 1) group[g] = group[g] or NEW
                }
                for (g in 0 until n) if (group[g] and NEW != 0) {
                    val c = groups[block + first + g] ?: ShortArray(16).also { groups[block + first + g] = it }
                    var left = 0
                    for (i in 0 until 16) if (coef[g * 16 + i] and UNKNOWN != 0) left++
                    for (i in 0 until 16) if (coef[g * 16 + i] and UNKNOWN != 0) {
                        val q = if (band == 0) low[i] else high[band]
                        if (zp.bit(start, minOf(left, 7) or (if (group[g] and ACTIVE != 0) 8 else 0)) == 1) {
                            val v = q + (q shr 1) - (q shr 3)
                            c[i] = (if (zp.waveBit() == 1) -v else v).toShort()
                            left = 0
                        } else if (left > 0) left--
                    }
                }
            }
            if (all and ACTIVE != 0) for (g in 0 until n) if (group[g] and ACTIVE != 0) {
                val c = groups[block + first + g]!!
                for (i in 0 until 16) if (coef[g * 16 + i] and ACTIVE != 0) {
                    val q = if (band == 0) low[i] else high[band]
                    var v = Math.abs(c[i].toInt())
                    val up = if (v <= 3 * q) { v += q shr 2; zp.bit(single, 0) } else zp.waveBit()
                    v = if (up == 1) v + (q shr 1) else v - q + (q shr 1)
                    c[i] = (if (c[i] > 0) v else -v).toShort()
                }
            }
        }

        fun stride(s: Int) = bw * (32 / s)

        /** Обратное преобразование сразу в [s] раз мельче. [rough] — цвет хранится с половинной точностью. */
        fun build(s: Int, rough: Boolean): ShortArray {
            val box = 32 / s
            val row = bw * box
            val out = ShortArray(row * bh * box)
            for (b in 0 until bw * bh) {
                val base = b / bw * box * row + b % bw * box
                for (g in 0 until 64) {
                    val c = groups[b * 64 + g] ?: continue
                    for (i in 0 until 16) {
                        if (c[i].toInt() == 0) continue
                        val z = ZIGZAG[g * 16 + i]
                        val py = z shr 5; val px = z and 31
                        if (py % s == 0 && px % s == 0) out[base + py / s * row + px / s] = c[i]
                    }
                }
            }
            val iw = (w + s - 1) / s
            val ih = (h + s - 1) / s
            var step = box / 2
            while (step >= 1) {
                if (rough && step * s == 1) {
                    for (y in 0 until ih step 2) for (x in 0 until iw step 2) {
                        val v = out[y * row + x]
                        out[y * row + x + 1] = v; out[(y + 1) * row + x] = v; out[(y + 1) * row + x + 1] = v
                    }
                    break
                }
                columns(out, iw, ih, row, step)
                for (y in 0 until ih step step) line(out, y * row, step, (iw - 1) / step + 1)
                step /= 2
            }
            return out
        }

        /** Сначала чётные отсчёты освобождаются от подмешанных соседей, потом по ним восстанавливаются нечётные. */
        private fun line(d: ShortArray, at: Int, step: Int, n: Int) {
            for (k in 0 until n step 2) {
                val p = at + k * step
                val a = (if (k >= 1) d[p - step].toInt() else 0) + (if (k + 1 < n) d[p + step].toInt() else 0)
                val b = (if (k >= 3) d[p - 3 * step].toInt() else 0) + (if (k + 3 < n) d[p + 3 * step].toInt() else 0)
                d[p] = (d[p] - ((9 * a - b + 16) shr 5)).toShort()
            }
            for (k in 1 until n step 2) {
                val p = at + k * step
                val a = d[p - step] + (if (k + 1 < n) d[p + step] else d[p - step])
                d[p] = (d[p] + if (k >= 3 && k + 3 < n) (9 * a - d[p - 3 * step] - d[p + 3 * step] + 8) shr 4 else (a + 1) shr 1).toShort()
            }
        }

        /** То же по столбцам, но строка за строкой: так данные читаются подряд. */
        private fun columns(d: ShortArray, w: Int, h: Int, row: Int, step: Int) {
            val n = (h - 1) / step + 1
            val s = step * row
            for (k in 0 until n step 2) {
                val at = k * s
                for (p in at until at + w step step) {
                    val a = (if (k >= 1) d[p - s].toInt() else 0) + (if (k + 1 < n) d[p + s].toInt() else 0)
                    val b = (if (k >= 3) d[p - 3 * s].toInt() else 0) + (if (k + 3 < n) d[p + 3 * s].toInt() else 0)
                    d[p] = (d[p] - ((9 * a - b + 16) shr 5)).toShort()
                }
            }
            for (k in 1 until n step 2) {
                val at = k * s
                val inside = k >= 3 && k + 3 < n
                for (p in at until at + w step step) {
                    val a = d[p - s] + (if (k + 1 < n) d[p + s] else d[p - s])
                    d[p] = (d[p] + if (inside) (9 * a - d[p - 3 * s] - d[p + 3 * s] + 8) shr 4 else (a + 1) shr 1).toShort()
                }
            }
        }
    }

    private companion object {
        const val ZERO = 1; const val ACTIVE = 2; const val NEW = 4; const val UNKNOWN = 8
        val QUANT = intArrayOf(0x4000, 0x8000, 0x8000, 0x10000, 0x10000, 0x10000, 0x20000, 0x20000, 0x20000, 0x40000, 0x40000, 0x40000, 0x80000, 0x40000, 0x40000, 0x80000)
        val FIRST = intArrayOf(0, 1, 2, 3, 4, 8, 12, 16, 32, 48)
        val COUNT = intArrayOf(1, 1, 1, 1, 4, 4, 4, 16, 16, 16)
        /** Порядок коэффициентов: чётные биты номера дают столбец, нечётные — строку, старшие вперёд. */
        val ZIGZAG = IntArray(1024) { n -> var z = 0; for (i in 0 until 5) { if (n shr (2 * i) and 1 == 1) z = z or (16 shr i); if (n shr (2 * i + 1) and 1 == 1) z = z or (512 shr i) }; z }
    }
}
