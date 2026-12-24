package app.anre.core

import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Архивы, сделанные настоящим RAR: пятое поколение — им самим, старые — из набора проверок junrar. */
class RarTest {
    private val dir = File("src/test/resources/formats/rar")
    private val sums = File(dir, "sums.txt").readLines().associate { it.substringBefore(' ') to it.substringAfter(' ') }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun everyMethodGivesTheSameFiles() {
        for (name in listOf("x5", "s5", "st5", "f5")) RarFiles(File(dir, "$name.rar")).use { r ->
            assertEquals(name == "s5", r.solid, name)
            assertTrue(r.names.isNotEmpty())
            r.names.forEachIndexed { i, n -> assertEquals(sums[n], sha(r.read(i)), "$name: $n") }
        }
    }

    @Test fun solidArchiveGivesSkippedPages() {
        RarFiles(File(dir, "s5.rar")).use { r ->
            val got = HashMap<String, ByteArray>()
            val last = r.names.indexOfLast { it.startsWith("page") }
            got[r.names[last]] = r.read(last) { i, b -> got[r.names[i]] = b }
            assertEquals(4, got.keys.count { it.startsWith("page") })
            for ((n, b) in got) assertEquals(sums[n], sha(b), n)
        }
    }

    @Test fun oldGenerations() {
        for (f in listOf("rar4-solid.rar", "BoatModernEnglish-regular-unpack30.rar", "BoatModernEnglish-regular-unpack15-win.rar")) RarFiles(File(dir, f)).use { r ->
            for (i in r.names.indices) assertTrue(r.read(i).isNotEmpty(), "$f: ${r.names[i]}")
        }
    }

    @Test fun passwordAndDamage() {
        for (f in listOf("p5.rar", "p5b.rar", "rar4-password-junrar.rar"))
            assertEquals(BookError.DRM, assertFailsWith<BookException>(f) { RarFiles(File(dir, f)).use { it.read(0) } }.error, f)
        val r = Random(3)
        for (f in listOf("f5.rar", "st5.rar", "rar4-solid.rar")) {
            val good = File(dir, f).readBytes()
            repeat(40) { n ->
                val b = if (n % 3 == 0) good.copyOf(r.nextInt(10, good.size)) else good.copyOf().also { x -> repeat(1 + r.nextInt(8)) { x[r.nextInt(if (n % 2 == 0) minOf(200, x.size) else x.size)] = r.nextInt().toByte() } }
                val t = File.createTempFile("bad", ".rar").apply { writeBytes(b) }
                try { RarFiles(t).use { x -> for (i in x.names.indices) x.read(i) } } catch (e: BookException) { /* понятная ошибка */ } finally { t.delete() }
            }
        }
    }
}
