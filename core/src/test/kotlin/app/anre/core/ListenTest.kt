package app.anre.core

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListenTest {
    private fun temp(bytes: ByteArray) = File.createTempFile("audio", ".bin").apply { deleteOnExit(); writeBytes(bytes) }
    private fun bytes(name: String) = javaClass.getResourceAsStream("/$name")!!.readBytes()
    private fun info(b: ByteArray) = RandomAccessFile(temp(b), "r").use { AudioFile.read(it.channel) }

    @Test fun readsM4bAndMp3() {
        for (name in listOf("book.m4b", "book.mp3")) {
            val i = info(bytes(name))
            assertEquals("Свет маяка", i.title, name)
            assertEquals("Рунина", i.author, name)
            assertEquals("Свет маяка", i.album, name)
            assertEquals(2, i.track, name)
            assertTrue(abs(i.durationMs - 24_000) < 250, "$name ${i.durationMs}")
            assertEquals(listOf(AudioChapter("Глава 1. Берег", 0), AudioChapter("Глава 2. Шторм", 8000), AudioChapter("Глава 3. Свет", 17000)), i.chapters, name)
            assertEquals(0xFF, i.cover!![0].toInt() and 0xFF, name)
            assertEquals(0xD8, i.cover!![1].toInt() and 0xFF, name)
        }
        val p = info(bytes("plain.mp3"))
        assertEquals("Глава 1" to "Лёд", p.title to p.album)
        assertTrue(abs(p.durationMs - 6000) < 400, "${p.durationMs}")
    }

    @Test fun oldRussianTagsAreReadable() {
        fun frame(id: String, s: String) = (byteArrayOf(0) + s.toByteArray(charset("windows-1251"))).let { id.toByteArray() + byteArrayOf(0, 0, 0, it.size.toByte(), 0, 0) + it }
        val body = frame("TIT2", "Глава первая") + frame("TPE1", "Рунина") + ByteArray(20)
        assertEquals("Глава первая", info("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, body.size.toByte()) + body).title)
    }

    /** Битый файл даёт пустые сведения, а не падение. */
    @Test fun damagedFilesAreHarmless() {
        val r = Random(3)
        for (name in listOf("book.m4b", "book.mp3", "plain.mp3")) {
            val good = bytes(name)
            repeat(250) { k ->
                val b = good.copyOf(if (k % 3 == 0) r.nextInt(good.size) else good.size)
                // Портим в основном заголовки: там все размеры и смещения.
                if (b.isNotEmpty()) repeat(1 + k % 9) { b[if (k % 2 == 0) r.nextInt(b.size) else b.size - 1 - r.nextInt(minOf(b.size, 3000))] = r.nextInt().toByte() }
                if (b.size > 200 && k % 5 == 0) repeat(4) { b[r.nextInt(200)] = r.nextInt().toByte() }
                info(b)
            }
        }
        info(ByteArray(0)); info(ByteArray(3)); info("ID3".toByteArray())
    }

    @Test fun naturalOrder() {
        assertEquals(listOf("1.mp3", "2.mp3", "Глава 9.mp3", "глава 10.mp3", "Глава 011.mp3"), listOf("глава 10.mp3", "Глава 011.mp3", "2.mp3", "Глава 9.mp3", "1.mp3").sortedWith(AudioFile.NATURAL))
    }

    @Test fun placeInTheTextAndInTheRecording() {
        val text = listOf("Обложка" to 40, "Глава 1" to 10_000, "Глава 2" to 20_000, "Глава 3" to 5_000)
        val audio = listOf("Глава 1" to 600_000, "Глава 2" to 1_300_000, "Глава 3" to 300_000)
        val m = AudioMatch(text, audio)
        assertEquals(600_000, m.toAudio(10_040))
        assertEquals(1_250_000, m.toAudio(20_040))
        assertEquals(20_040, m.toText(1_250_000))
        assertEquals(2_200_000, m.toAudio(35_040))
        // Туда и обратно — почти то же место.
        for (c in 0L..35_040L step 777) assertTrue(abs(m.toText(m.toAudio(c)) - c) < 60, "$c → ${m.toText(m.toAudio(c))}")
        // Запись без глав, одним куском: по общей доле.
        val one = AudioMatch(text, listOf("" to 1_000_000))
        assertTrue(abs(one.toAudio(17_520) - 500_000) < 30_000)
        // Читатель совместил места сам: в этом месте попадание точное.
        val f = AudioMatch(text, audio, listOf(20_040L to 1_400_000L))
        assertEquals(1_400_000, f.toAudio(20_040))
        assertEquals(20_040, f.toText(1_400_000))
        assertEquals(600_000, f.toAudio(10_040), "главы в стороне от поправки остаются на месте")
        assertEquals(0, AudioMatch(emptyList(), emptyList()).toAudio(5))
    }

    @Test fun soundsLoopWithoutASeam() {
        for (a in Ambience.entries) {
            val x = a.make(seconds = 8, rate = 16_000)
            assertEquals(8 * 16_000, x.size)
            fun power(from: Int, n: Int) = sqrt((0 until n).sumOf { val v = x[(from + it) % x.size].toDouble(); v * v } / n)
            val all = power(0, x.size)
            assertTrue(all in 600.0..6000.0, "$a громкость $all")
            // На стыке ни щелчка, ни провала.
            val step = (1 until x.size).maxOf { abs(x[it] - x[it - 1]) }
            assertTrue(abs(x[0] - x[x.size - 1]) <= step, "$a щелчок")
            assertTrue(power(x.size - 4000, 8000) > all * 0.25, "$a провал на стыке")
            assertContentEquals(x, a.make(seconds = 8, rate = 16_000))
        }
    }

    private fun get(url: String, method: String = "GET", body: ByteArray? = null, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.setFixedLengthStreamingMode(body.size); c.outputStream.use { it.write(body) } }
        return c.responseCode to (if (c.responseCode < 400) c.inputStream else c.errorStream).readBytes().decodeToString()
    }

    @Test fun serverAnswersOnlyThoseWhoKnowTheCode() {
        val got = HashMap<String, Int>()
        LanServer(0) { r ->
            when (r.path) {
                "/" -> LanReply.text("страница")
                "/upload" -> { val b = r.body.readBytes(); synchronized(got) { got[r.query.getValue("name")] = b.size }; LanReply.text("ok") }
                "/bad" -> throw BookException(BookError.DAMAGED)
                else -> LanReply.text("нет", code = 404)
            }
        }.use { s ->
            val at = "http://127.0.0.1:${s.port}"
            assertEquals(6, s.code.length)
            assertEquals(200 to "страница", get("$at/${s.code}"))
            assertEquals(404, get("$at/").first)
            assertEquals(404, get("$at/abc123/").first)
            val big = Random(1).let { r -> ByteArray(3_000_000).also(r::nextBytes) }
            // Несколько файлов сразу, с русскими именами и пробелами.
            (1..5).map { n -> Thread { get("$at/${s.code}/upload?name=" + java.net.URLEncoder.encode("Книга № $n + ещё.fb2", "UTF-8"), "POST", big) }.apply { start() } }.forEach { it.join() }
            assertEquals((1..5).associate { "Книга № $it + ещё.fb2" to 3_000_000 }, got.toMap())
            assertEquals(400 to "DAMAGED", get("$at/${s.code}/bad"))
            // Обрыв посередине файла до обработчика книгой не доходит.
            Socket("127.0.0.1", s.port).use { it.getOutputStream().write("POST /${s.code}/upload?name=cut HTTP/1.1\r\nContent-Length: 1000\r\n\r\nначало".toByteArray()) }
            Thread.sleep(150)
            assertNull(got["cut"])
        }
    }

    @Test fun serverStopsAnsweringAfterGuessing() {
        LanServer(0) { LanReply.text("страница") }.use { s ->
            val at = "http://127.0.0.1:${s.port}"
            // Чужой сайт в том же браузере: просьба отклоняется, но счёт попыток не растёт.
            Socket("127.0.0.1", s.port).use { k ->
                k.getOutputStream().write("GET /${s.code}/ HTTP/1.1\r\nHost: 127.0.0.1:${s.port}\r\nOrigin: https://example.org\r\n\r\n".toByteArray())
                assertTrue("404" in k.getInputStream().bufferedReader().readLine())
            }
            assertEquals(200, get("$at/${s.code}/").first)
            repeat(LanServer.MAX_WRONG) { assertEquals(404, get("$at/x$it").first) }
            assertEquals(404, get("$at/${s.code}/").first, "после перебора не помогает и верный код")
        }
    }

    @Test fun onlyHomeAddresses() {
        assertEquals("http://192.168.1.5:8321/abc234", LanServer.address(" HTTP://192.168.1.5:8321/ABC234/ "))
        assertEquals("http://10.0.0.7:8321/abc234", LanServer.address("10.0.0.7:8321/abc234"))
        for (bad in listOf("8.8.8.8:8321/abc234", "192.168.1.5", "192.168.1.5:8321", "example.org:8321/abc234", "192.168.1.500:8321/abc234", "", "192.168.1.5:99999/abc234")) assertNull(LanServer.address(bad), bad)
        assertTrue(LanServer.local(InetAddress.getByName("fd00::1")))
        assertTrue(!LanServer.local(InetAddress.getByName("8.8.8.8")))
    }

    // --- Указатель, циклы, слова, перевод ---

    @Test fun wordIndexFindsTheSameChaptersAsReading() {
        val r = Random(9)
        val stock = "маяк корабль берег шторм старый капитан ходить видеть лодка письмо огонь ветер скала море остров дверь ключ ночь утро голос".split(' ')
        val ends = listOf("", "а", "у", "ом", "ами", "ы")
        val chapters = List(300) { List(4) { List(12) { stock[r.nextInt(stock.size)] + ends[r.nextInt(ends.size)] }.joinToString(" ") } }
        val b = WordIndex.Builder()
        chapters.forEach { assertEquals(48, b.add(it.asSequence())) }
        val f = temp(b.bytes())
        repeat(80) {
            val q = Query(List(1 + r.nextInt(2)) { stock[r.nextInt(stock.size)] }.joinToString(" "), true)
            val real = chapters.indices.filter { c -> chapters[c].any { q.find(it).isNotEmpty() } }
            val got = assertNotNull(WordIndex.find(f, q.hashes))
            assertTrue(got.containsAll(real), "указатель не должен терять находки")
            if (q.hashes.size == 1) assertEquals(real, got)
        }
        assertEquals(emptyList(), WordIndex.find(f, Query("несуществующее", true).hashes))
        assertNull(WordIndex.find(File("нет такого"), listOf(1)))
        assertNull(WordIndex.find(temp(f.readBytes().copyOf(200)), listOf(1)))
        repeat(200) { val x = f.readBytes(); repeat(3) { x[8 + r.nextInt(1000)] = r.nextInt().toByte() }; WordIndex.find(temp(x), Query("маяк", true).hashes) }
    }

    @Test fun gapsInSeries() {
        assertEquals(listOf(3), Volumes.missing(listOf(1.0, 2.0, 4.0)))
        assertEquals(listOf(1, 2), Volumes.missing(listOf(3.0, null)))
        assertEquals(listOf(2), Volumes.missing(listOf(1.0, 2.5, 3.0)))
        assertEquals(emptyList(), Volumes.missing(listOf(1.0, 2.0, 0.5)))
        assertEquals(emptyList(), Volumes.missing(listOf(1998.0, 2004.0)), "годы — не номера томов")
        assertEquals(emptyList(), Volumes.missing(listOf(null, null)))
    }

    @Test fun recognizesTheMissingVolume() {
        fun e(title: String, author: String = "Рунина Анна", about: String = "") = FeedEntry(title, title, author, about, null, emptyList())
        fun s(x: FeedEntry) = Volumes.score(x, "Хроники маяка", "Анна Рунина", 3)
        val right = listOf(e("Шторм (Хроники маяка — 3)"), e("Хроники маяка 3. Шторм"), e("Шторм", about = "Серия: Хроники маяка #3"), e("Хроники маяка. Книга 3"))
        val wrong = listOf(e("Свет (Хроники маяка — 1)"), e("Хроники маяка 13. Другое"), e("Совсем другое"), e("Шторм", "Пётр Чужой"), e("Другая серия #3", "Пётр Чужой"))
        for (a in right) for (b in wrong) assertTrue(s(a) > s(b), "${a.title}=${s(a)} против ${b.title}=${s(b)}")
        assertTrue(right.all { s(it) >= 7 })
        assertTrue(s(e("Шторм", "Пётр Чужой")) < Volumes.ENOUGH)
    }

    @Test fun wordsComeBackAfterADayThreeAndAWeek() {
        val day = 86_400_000L
        assertTrue(!Training.due(0, 0, 0, day / 4))
        assertTrue(Training.due(0, 0, 0, day))
        val (s1, d1) = Training.answer(0, true, 0)
        assertEquals(2 to 3 * day, s1 to d1)
        val (s2, d2) = Training.answer(s1, true, d1)
        assertEquals(3 to 10 * day, s2 to d2)
        assertEquals(Training.DONE, Training.answer(s2, true, d2).first)
        assertTrue(!Training.due(Training.DONE, 0, 0, Long.MAX_VALUE))
        assertEquals(1, Training.answer(s2, false, 0).first)
        val t = "Первое предложение. Старый маяк стоял на скале. Третье."
        val at = t.indexOf("маяк")
        val (c, r) = Training.context(t, at, at + 4)!!
        assertEquals("Старый маяк стоял на скале.", c)
        assertEquals("маяк", c.substring(r.first, r.last + 1))
        val long = "слово ".repeat(200) + "маяк" + " слово".repeat(200)
        val (lc, lr) = Training.context(long, 1200, 1204)!!
        assertTrue(lc.length < 400)
        assertEquals("маяк", lc.substring(lr.first, lr.last + 1))
        assertNull(Training.context("мало", 2, 9))
    }

    @Test fun chapterNumbers() {
        val want = mapOf(
            "Глава 12" to 12, "12. Шторм" to 12, "XIV" to 14, "Глава IX. Берег" to 9, "Глава двенадцатая" to 12, "Глава двадцать третья" to 23, "Глава двадцатая" to 20, "Глава первая" to 1,
            "Chapter Twelve" to 12, "CHAPTER XX" to 20, "Chapter 7: The Storm" to 7, "Глава третья" to 3, "Часть вторая" to 2, "Глава 1" to 1,
        )
        for ((t, n) in want) assertEquals(n, ChapterNumber.of(t), t)
        for (t in listOf("Пролог", "Эпилог", "", "Шторм", "2001 год", "Мир")) assertNull(ChapterNumber.of(t), t)
    }

    @Test fun alignsTranslation() {
        val r = Random(4)
        val a = IntArray(400) { 20 + r.nextInt(600) }
        // Перевод длиннее на 15%, кое-где абзацы слиты, разбиты или пропущены.
        val b = ArrayList<Int>()
        val truth = HashMap<Int, Int>()
        var i = 0
        while (i < a.size) {
            fun len(x: Int) = (x * 1.15 * (0.9 + r.nextDouble() * 0.2)).toInt() + 1
            truth[i] = b.size
            when (r.nextInt(25)) {
                0 -> { b += len(a[i]) / 2; b += len(a[i]) / 2 }
                1 -> if (i + 1 < a.size) { b += len(a[i] + a[i + 1]); truth[i + 1] = b.size - 1; i++ } else b += len(a[i])
                2 -> { b += len(a[i]); b += 90 }
                else -> b += len(a[i])
            }
            i++
        }
        val got = Aligner.align(a, b.toIntArray())
        assertEquals(a.indices.toList(), got.flatMap { it.left.toList() })
        assertEquals(b.indices.toList(), got.flatMap { it.right.toList() })
        val right = a.indices.count { x -> truth.getValue(x) in got.first { x in it.left }.right }
        assertTrue(right > a.size * 0.93, "верно $right из ${a.size}")
        assertEquals(1, Aligner.align(intArrayOf(), intArrayOf(3, 4)).size)
        assertEquals(emptyList(), Aligner.align(intArrayOf(), intArrayOf()))
    }

    @Test fun alignsChaptersByNumber() {
        val en = listOf("Title page" to 100, "Chapter One" to 9000, "Chapter Two" to 3000, "Chapter Three" to 8000, "Notes" to 500)
        val ru = listOf("Глава первая" to 9900, "Глава вторая" to 3600, "Глава третья" to 8100)
        val p = Aligner.chapters(en, ru).filter { !it.left.isEmpty() && !it.right.isEmpty() }
        assertEquals(listOf(1 to 0, 2 to 1, 3 to 2), p.map { it.left.last to it.right.first })
        val noNumbers = Aligner.chapters(en.map { "" to it.second }.drop(1).dropLast(1), ru.map { "***" to it.second })
        assertEquals(listOf(0..0 to 0..0, 1..1 to 1..1, 2..2 to 2..2), noNumbers.map { it.left to it.right })
    }

    /** Глава в пять тысяч абзацев сопоставляется быстро. */
    @Test fun alignsHugeChapters() {
        val r = Random(1)
        val a = IntArray(5000) { 20 + r.nextInt(300) }
        val t = System.nanoTime()
        assertEquals(5000, Aligner.align(a, IntArray(4800) { a[it] }).sumOf { it.left.count() })
        assertTrue((System.nanoTime() - t) / 1_000_000 < 4000)
    }

    @Test fun quoteOfTheDayStaysAllDay() {
        val now = 100L * 86_400_000
        val notes = (1..40).map { "n$it" to 1000L }
        fun pick(l: List<Pair<String, Long>>, day: Long, turn: Int = 0) = DayQuote.pick(l, day, turn, now, { it.first }, { it.second })?.first
        assertEquals(pick(notes, 5), pick(notes.reversed(), 5))
        // Выделенное только что сегодняшнюю цитату не меняет.
        assertEquals(pick(notes, 5), pick(notes + ("new" to now - 1000), 5))
        assertTrue((0L..30L).map { pick(notes, it) }.toSet().size > 12)
        assertEquals(40, (0..39).map { pick(notes, 5, it) }.toSet().size)
        assertEquals("new", pick(listOf("new" to now), 5)); assertNull(pick(emptyList(), 5))
    }

    @Test fun sectionsWorthVisiting() {
        fun w(t: String) = Volumes.worth(t, "Северные маяки", "Анна Рунина")
        assertTrue(w("Северные маяки (7)") > w("Рунина Анна Игоревна")); assertTrue(w("Рунина Анна Игоревна") > w("Рунина Ольга"))
        assertTrue(w("Книги по сериям") > w("Поиск авторов")); assertEquals(0, w("Новинки"))
        fun e(title: String) = FeedEntry("1", title, "Рунина Анна", "", null, emptyList())
        // В разделе самого цикла годится и простая цифра.
        assertTrue(Volumes.score(e("3. Свет"), "Северные маяки", "Анна Рунина", 3, within = true) >= Volumes.SURE)
        assertTrue(Volumes.score(e("3. Свет"), "Северные маяки", "Анна Рунина", 3) < Volumes.SURE)
        assertTrue(Volumes.score(e("4. Свет"), "Северные маяки", "Анна Рунина", 3, within = true) < Volumes.SURE)
    }

    @Test fun audioFilesBecomeBooks() {
        fun t(path: String, album: String = "", author: String = "", track: Int? = null, minutes: Int = 20, title: String = "") =
            AudioTrack(path.substringAfterLast('/'), path.substringBeforeLast('/', ""), 1, AudioInfo(title, author, album, track, minutes * 60_000L), path)
        fun show(vararg l: AudioTrack) = AudioShelf.group(l.toList()).map { g -> g.author + "|" + g.title + "|" + g.tracks.joinToString(",") { it.ref.substringAfterLast('/') } }
        // Глав без подписей: книга называется по папке, порядок — человеческий.
        assertEquals(listOf("Рунина|Свет маяка|1.mp3,2.mp3,10.mp3"), show(t("Рунина - Свет маяка/10.mp3"), t("Рунина - Свет маяка/2.mp3"), t("Рунина - Свет маяка/1.mp3")))
        // Диски одной книги складываются по порядку.
        assertEquals(listOf("Рунина|Маяк|01.mp3,02.mp3,01.mp3"), show(t("К/CD 2/01.mp3", "Маяк", "Рунина"), t("К/CD 1/02.mp3", "Маяк", "Рунина"), t("К/CD 1/01.mp3", "Маяк", "Рунина")))
        // Две книги в одной папке; файл без подписи — к большей.
        assertEquals(listOf("|А|0.mp3,1.mp3,2.mp3", "|Б|3.mp3,4.mp3"), show(t("x/0.mp3"), t("x/1.mp3", "А"), t("x/2.mp3", "А"), t("x/3.mp3", "Б"), t("x/4.mp3", "Б")).sorted())
        // Каждый M4B — своя книга.
        assertEquals(listOf("|Один|a.m4b", "|Два|b.m4b"), show(t("x/a.m4b", title = "Один"), t("x/b.m4b", title = "Два")))
        // У каждого файла свой альбом: главы остаются книгой, а многочасовые записи — разные книги.
        assertEquals(1, show(t("x/1.mp3", "Глава 1"), t("x/2.mp3", "Глава 2")).size)
        assertEquals(2, show(t("x/1.mp3", "Книга 1", minutes = 300), t("x/2.mp3", "Книга 2", minutes = 400)).size)
        // Номера дорожек важнее имён, но только если они есть у всех.
        assertEquals(listOf("|К|b.mp3,a.mp3"), show(t("К/a.mp3", track = 2), t("К/b.mp3", track = 1)))
        assertEquals(listOf("|К|a.mp3,b.mp3"), show(t("К/a.mp3", track = 1), t("К/b.mp3", track = 1)))
    }

    @Test fun readerCanCorrectTheChapters() {
        fun book(n: Int, l: Int) = List(n) { "Глава ${it + 1}" to l }
        fun right(p: List<Pairing>, x: Int) = p.first { x in it.left }.right
        val a = book(10, 1000)
        // В переводе в начале лишняя глава, и номера сбиты на одну.
        val b = book(11, 1100)
        assertEquals(4..4, right(Aligner.chapters(a, b, emptyList()), 4))
        val p = Aligner.chapters(a, b, listOf(0 to 1))
        // Номера сдвинуты и дальше, поэтому одной поправки хватает на всю книгу.
        for (i in 0..9) assertEquals(i + 1..i + 1, right(p, i))
        assertTrue(p.sumOf { it.left.count() } == 10 && p.sumOf { it.right.count() } == 11, "$p")
        assertEquals(p.flatMap { it.left }, (0..9).toList()); assertEquals(p.flatMap { it.right }, (0..10).toList())
        val both = Aligner.chapters(a, b, listOf(3 to 4, 6 to 7, 5 to 2, 99 to 1))
        assertTrue(4 in right(both, 3), "$both"); assertTrue(7 in right(both, 6), "$both")
        assertEquals((0..10).toList(), both.flatMap { it.right })
    }
}
