package app.anre

import app.anre.core.Pcm
import app.anre.core.Phrase
import app.anre.core.Wav
import app.anre.core.WavSink
import app.anre.data.AppSettings
import app.anre.tts.Narrator
import app.anre.tts.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Книга в аудиофайл: папка на книгу, файл на главу, продолжение после обрыва. */
@RunWith(RobolectricTestRunner::class)
class AudioTest {
    private val app = testApp
    private val root = File(app.cacheDir, "sound").apply { mkdirs() }

    /** Вместо движка: каждая буква — десять отсчётов. */
    private class Voice(val works: (Int) -> Boolean = { true }) : Speaker {
        val said = ArrayList<Pair<String, Float>>()
        var closed = false
        override suspend fun open(settings: AppSettings) = true
        override suspend fun say(narrator: Narrator, phrase: Phrase, text: String): Pcm? {
            said += text to narrator.role(phrase, emptyList()).pitch
            // Второй голос звучит с другой частотой.
            return if (works(said.size)) Pcm(if (phrase.speech) 48_000 else 24_000, ShortArray(text.length * if (phrase.speech) 20 else 10) { 1000 }) else null
        }
        override fun close() { closed = true }
    }

    @Before fun start() = runBlocking<Unit> {
        FolderProvider.start(root)
        app.settings.updateData { it.copy(audioFolder = FolderProvider.tree.toString(), ttsPause = 0) }
        app.audio.sink = { f, r -> WavSink(f, r) to "wav" }
    }
    @After fun finish() = app.finish()

    private fun files() = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path }.sorted().toList()

    @Test fun wholeBook() = runBlocking<Unit> {
        app.settings.updateData { it.copy(ttsRoles = true) }
        val b = importBook(fb2("Свет: маяка?", "Рунина", 3, 4) { _, p, s -> if (p == 1) "— Иди, — сказал Рон." else s })
        val v = Voice()
        app.audio.speaker = { v }
        app.audio.record(b.id, 0, 99)
        assertEquals(listOf("01 Глава 1.wav", "02 Глава 2.wav", "03 Глава 3.wav"), files().map { File(it).name })
        assertTrue(files().all { it.contains("Свет маяка") }, "запрещённых знаков в имени папки нет: ${files()}")
        val sound = File(root, files()[0]).inputStream().use(Wav::read)
        val first = v.said.takeWhile { it.first != "Глава 2" }
        assertEquals(first.sumOf { it.first.length * 10 }, sound.samples.size, "ни одна фраза не потерялась, частота одна")
        assertTrue(v.said.any { it.first.startsWith("— Иди") && it.second < 1f } && v.said.any { it.first.startsWith("сказал Рон") && it.second == 1f })
        assertTrue(v.closed)
        assertEquals(3, app.audio.state.value!!.saved)
        assertTrue(app.audio.state.value!!.done)

        // Повторная запись готовые главы не трогает.
        File(root, files()[1]).delete()
        val again = Voice()
        app.audio.speaker = { again }
        app.audio.record(b.id, 0, 99)
        assertEquals(3, files().size)
        assertTrue(again.said.all { "1.1" !in it.first } && again.said.any { "Глава 2" in it.first })
    }

    @Test fun oneBadPhraseIsSkippedButDeadVoiceStops() = runBlocking<Unit> {
        val b = importBook(fb2("Маяк", chapters = 2, paragraphs = 10))
        app.audio.speaker = { Voice { it != 3 } }
        app.audio.record(b.id, 0, 0)
        assertEquals(1, files().size)
        root.listFiles()!!.forEach { it.deleteRecursively() }
        app.audio.speaker = { Voice { false } }
        app.audio.record(b.id, 0, 1)
        assertTrue(app.audio.state.value!!.error)
        assertEquals(emptyList(), files(), "пустых файлов не остаётся")
    }

    @Test fun noSpaceAndNoFolder() = runBlocking<Unit> {
        val b = importBook(fb2("Маяк", chapters = 1, paragraphs = 3))
        app.audio.speaker = { Voice() }
        FolderProvider.full = true
        try { app.audio.record(b.id, 0, 0) } finally { FolderProvider.full = false }
        assertTrue(app.audio.state.value!!.error)
        assertEquals(emptyList(), files())
        app.settings.updateData { it.copy(audioFolder = "content://нет.такой/tree/x") }
        app.audio.record(b.id, 0, 0)
        assertTrue(app.audio.state.value!!.error)
    }

    @Test fun cancelLeavesNoTrace() = runBlocking<Unit> {
        val b = importBook(fb2("Маяк", chapters = 2, paragraphs = 3))
        app.audio.speaker = { Voice { n -> if (n == 4) throw CancellationException("стоп"); true } }
        assertFailsWith<CancellationException> { app.audio.record(b.id, 0, 1) }
        assertNull(app.audio.state.value)
        assertEquals(emptyList(), files())
        assertTrue(!File(app.cacheDir, "audio").exists())
    }
}
