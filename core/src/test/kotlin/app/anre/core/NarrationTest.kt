package app.anre.core

import org.junit.Test
import java.io.File
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NarrationTest {
    private fun text(vararg t: String) = t.map { Block(BlockType.TEXT, it) }

    @Test fun scriptSplitsRoles() {
        val b = text("— Ты пришла, — сказал Виктор. — Наконец.", "Снег шёл. Было тихо.", "***") + Block(BlockType.IMAGE, "", ref = "x")
        fun show(roles: Boolean) = Narration.script(b, emptySet(), roles).mapIndexed { i, l -> l.map { b[i].text.substring(it.start, it.end) + if (it.speech) "/${it.speaker}" else "" } }
        assertEquals(listOf(listOf("— Ты пришла, —/Виктор", "сказал Виктор.", "Наконец./Виктор"), listOf("Снег шёл.", "Было тихо."), listOf("***"), emptyList()), show(true))
        assertEquals(listOf("Снег шёл.", "Было тихо."), show(false)[1])
        assertTrue(show(false)[0].none { "/" in it })
        assertEquals(emptyList(), Narration.script(b, setOf(1), true)[1])
    }

    @Test fun longSentenceIsCut() {
        val t = (1..3000).joinToString(" ") { "слово$it" }
        val p = Narration.script(text(t), emptySet(), false).single()
        assertTrue(p.size > 4 && p.all { it.end - it.start <= Narration.LIMIT })
        assertEquals(t.filter { it != ' ' }, p.joinToString("") { t.substring(it.start, it.end) }.filter { it != ' ' })
        val solid = "а".repeat(10_000)
        assertEquals(solid, Narration.script(text(solid), emptySet(), false).single().joinToString("") { solid.substring(it.start, it.end) })
    }

    @Test fun voicesAreStable() {
        val voices = listOf("ru-ru-x-ruc-local", "ru-ru-x-rud-local", "ru-ru-x-rue-local", "ru-ru-x-ruf-local").map { VoiceInfo(it, "ru") } + VoiceInfo("ru-ru-x-ruf-network", "ru", true) + VoiceInfo("en-us-x-iol-local", "en")
        fun role(who: String, g: Gender, male: String = "", v: List<VoiceInfo> = voices) = Narration.role(Phrase(0, 1, true, who, g), "ru-ru-x-ruc-local", male, "", v, "ru")
        assertEquals(Role("ru-ru-x-ruc-local", 1f), Narration.role(Phrase(0, 1), "ru-ru-x-ruc-local", "", "", voices, "ru"))
        assertEquals("ru-ru-x-rue-local", role("Анна", Gender.FEMALE).voice, "женская роль — другой женский голос")
        assertTrue(role("Рон", Gender.MALE).voice in setOf("ru-ru-x-rud-local", "ru-ru-x-ruf-local"))
        assertEquals(role("Рон", Gender.MALE), role("Рону", Gender.MALE), "имя в другом падеже — тот же герой")
        assertEquals("en-us-x-iol-local", role("Рон", Gender.MALE, male = "en-us-x-iol-local").voice, "выбор читателя главнее")
        assertNotEquals("нет такого", role("Рон", Gender.MALE, male = "нет такого").voice)
        // Один голос на всё: различаем высотой.
        val one = voices.take(1)
        assertTrue(role("Рон", Gender.MALE, v = one).pitch < 1f && role("", Gender.UNKNOWN, v = one).pitch > 1f)
    }

    @Test fun wavRoundTrip() {
        val f = File.createTempFile("snd", ".wav")
        val s = ShortArray(5000) { Random(it).nextInt(-32768, 32767).toShort() }
        WavSink(f, 22_050).use { it.write(s.copyOf(2000)); it.write(s.copyOfRange(2000, 5000)); it.finish() }
        val back = f.inputStream().use(Wav::read)
        assertEquals(22_050, back.rate)
        assertContentEquals(s, back.samples)
        // Потоковый заголовок без размера.
        val bytes = f.readBytes().also { for (i in 40..43) it[i] = 0 }
        assertContentEquals(s, Wav.read(bytes.inputStream()).samples)
        assertEquals(48_000 * 5000 / 22_050, back.at(48_000).size)
        assertFailsWith<BookException> { Wav.read(ByteArray(10).inputStream()) }
        for (i in 0 until 44) runCatching { Wav.read(bytes.copyOf(i).inputStream()) }.exceptionOrNull().let { assertTrue(it is BookException, "$i: $it") }
        f.delete()
    }
}
