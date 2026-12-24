package app.anre.core

import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DictionaryTest {
    private val dir: File = Files.createTempDirectory("dict").toFile().apply { deleteOnExit() }
    private fun build(fill: (DictionaryBuilder) -> Unit): Dictionary { val f = File(dir, "d${Random.nextInt()}.adx"); DictionaryBuilder(dir).also(fill).finish(f, "Проба", "лицензия"); return Dictionary.open(f) }
    private fun Dictionary.words(w: String) = find(w).map { it.word }

    @Test fun findsFormsStressAndReferences() = build { b ->
        b.add("мая́к", "башня с огнём"); b.add("маячить", "виднеться"); b.add("ёж", "зверь"); b.add("идти́", "двигаться шагом"); b.alias("шёл", "идти")
        b.add("идя́", "дееприч. от идти"); b.add("стать", "сделаться"); b.add("стать", "осанка"); b.add("make", "делать"); b.add("run", "бежать"); b.add("city", "город"); b.add("Чёрное море", "море")
    }.use { d ->
        assertEquals(listOf("мая́к"), d.words("Маяку"))
        assertEquals(listOf("ёж"), d.words("еж"))
        assertEquals(listOf("идти́"), d.words("шел"))
        assertEquals(listOf("идя́", "идти́"), d.words("идя"))
        assertEquals(listOf("сделаться", "осанка"), d.find("стать").map { it.text })
        assertEquals(listOf("make", "run", "city"), listOf("making", "running", "cities").map { d.words(it).single() })
        assertEquals(listOf("Чёрное море"), d.words("«Черное море»,"))
        assertEquals(emptyList(), d.words("абракадабра"))
        assertEquals(emptyList(), d.words("—"))
        assertEquals("Проба", d.info.name)
    }

    /** Большой словарь в случайном порядке: каждое слово находится, одинаковые статьи не двоятся. */
    @Test fun bigShuffledDictionary() {
        val words = (0 until 60_000).map { "w" + (it * 7919L % 1_000_003).toString(36) }.distinct().shuffled(Random(1))
        val t = "толкование ".repeat(12)
        build { b -> words.forEach { b.add(it, t + it) }; b.add(words[0], t + words[0]) }.use { d ->
            for (w in words.take(3000)) assertTrue(d.find(w).any { it.word == w && it.text.endsWith(w) }, w)
            assertEquals(1, d.find(words[0]).count { it.word == words[0] })
        }
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("run") })
    }

    private fun file(name: String, b: ByteArray) = File(dir, name).apply { writeBytes(b) }
    private fun gz(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    @Test fun starDict() {
        val texts = listOf("дом" to "<b>здание</b><br>жильё &amp; кров", "идти" to "двигаться", "кот" to "зверь")
        val dict = ByteArrayOutputStream(); val idx = ByteArrayOutputStream()
        for ((w, t) in texts) { val b = t.toByteArray(); DataOutputStream(idx).run { write(w.toByteArray()); write(0); writeInt(dict.size()); writeInt(b.size) }; dict.write(b) }
        val syn = ByteArrayOutputStream().also { o -> DataOutputStream(o).run { write("шёл".toByteArray()); write(0); writeInt(1); write("дома".toByteArray()); write(0); writeInt(0) } }
        val files = listOf(file("a.ifo", "StarDict's dict ifo file\nversion=2.4.2\nbookname=Малый\nsametypesequence=h\n".toByteArray()), file("a.idx", idx.toByteArray()), file("a.dict.dz", gz(dict.toByteArray())), file("a.syn", syn.toByteArray()))
        var name = ""
        build { name = DictionaryImport.read(files, it) }.use { d ->
            assertEquals("Малый", name)
            assertEquals("здание\nжильё & кров", d.find("домом").single().text)
            assertEquals("идти", d.words("шёл").single())
        }
        // Обрезанные файлы не роняют чтение.
        for (n in 0 until idx.size()) { file("a.idx", idx.toByteArray().copyOf(n)); runCatching { build { DictionaryImport.read(files, it) }.close() }.exceptionOrNull().let { assertTrue(it == null || it is BookException, "$it") } }
        assertFailsWith<BookException> { DictionaryImport.read(files.take(1), DictionaryBuilder(dir)) }
    }

    @Test fun dslAndPlainText() {
        val dsl = "\uFEFF#NAME \"Мой словарь\"\n#INDEX_LANGUAGE \"Russian\"\n\nкот{ (зоол.)}\nкотик\n\t[m1][p]сущ.[/p] [i]зверь[/i][/m]\n\t[m2]~ учёный \\[шутл.\\][/m]\n\nпёс\n\t[trn]друг <<кот>>[/trn]\n"
        var name = ""
        build { name = DictionaryImport.read(listOf(file("x.dsl", dsl.toByteArray(Charsets.UTF_16LE))), it) }.use { d ->
            assertEquals("Мой словарь", name)
            assertEquals("сущ. зверь\nкот учёный [шутл.]", d.find("котик").single().text)
            assertEquals("друг кот", d.find("пес").single().text)
        }
        build { DictionaryImport.read(listOf(file("y.txt", "дом\tздание\\nжильё\nкот|котик\tзверь\nбез таба\n".toByteArray(charset("windows-1251")))), it) }.use { d -> assertEquals("здание\nжильё", d.find("дом").single().text) }
        assertFailsWith<BookException> { build { DictionaryImport.read(listOf(file("z.txt", "просто текст".toByteArray())), it) } }
    }

    @Test fun damagedFilesAreRefused() {
        val f = File(dir, "bad.adx")
        DictionaryBuilder(dir).apply { repeat(500) { add("слово$it", "текст $it") } }.finish(f, "x")
        val good = f.readBytes()
        val r = Random(2)
        repeat(300) {
            val b = good.copyOf(if (it % 3 == 0) r.nextInt(good.size) else good.size)
            repeat(3) { if (b.isNotEmpty()) b[r.nextInt(b.size)] = r.nextInt().toByte() }
            f.writeBytes(b)
            try { Dictionary.open(f).use { d -> d.find("слово7") } } catch (e: java.io.IOException) { }
        }
    }

    /** Словари, вложенные в приложение: обычные слова из книг находятся в любой форме. */
    @Test fun bundledDictionaries() {
        val assets = File("../app/src/main/assets/dict")
        Dictionary.open(File(assets, "ru.adx")).use { d ->
            for ((form, word) in mapOf("маяка" to "мая́к", "шёл" to "идти́", "людей" to "лю́ди", "стали" to "стать", "амбразурах" to "амбразу́ра", "юдоли" to "юдо́ль", "благоговейно" to "благогове́йно", "ел" to "есть", "глазами" to "глаз", "ёкнуло" to "ёкнуть"))
                assertTrue(d.words(form).any { dictionaryKey(it) == dictionaryKey(word) }, "$form: ${d.words(form)}")
            assertEquals("глаз", dictionaryKey(d.words("глазами")[0]))
            val from = System.nanoTime()
            repeat(300) { d.find("слово$it"); d.find("по") }
            assertTrue(System.nanoTime() - from < 5_000_000_000)
        }
        Dictionary.open(File("../app/src/github/assets/dict/en-ru.adx")).use { d ->
            for ((form, word) in mapOf("lighthouses" to "lighthouse", "running" to "run", "went" to "go", "cities" to "city", "glimpsed" to "glimpse")) assertTrue(d.words(form).any { it == word }, "$form: ${d.words(form)}")
        }
    }
}
