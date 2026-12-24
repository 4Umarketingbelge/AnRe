package app.anre

import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import app.anre.core.Anchor
import app.anre.data.*
import app.anre.reader.savePosition
import app.anre.tts.PlayerService
import app.anre.tts.TtsService
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer

/** Свои записи: добавление, плеер, переход между текстом и звуком. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class AudiobookTest : UiTest() {
    private val root = File(app.cacheDir, "sd").apply { mkdirs() }
    private fun sample(name: String) = File("../core/src/test/resources/$name").readBytes()
    private fun put(path: String, bytes: ByteArray) = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    /** Длина файла, который якобы открыт; 0 — файл не открывается. */
    private var length = 6_000

    @Before fun start() {
        FolderProvider.start(root)
        ShadowMediaPlayer.setMediaInfoProvider { if (length == 0) null else ShadowMediaPlayer.MediaInfo(length, 0) }
    }
    private fun folder() = runBlocking { app.audiobooks.addFolder(FolderProvider.tree) }
    private fun all() = runBlocking { app.dao.allAudio() }
    private fun one() = all().single()

    private fun chapters() { for (n in listOf(1, 2, 10)) put("Рунина - Лёд/$n.mp3", sample("plain.mp3") + ByteArray(n)) }

    @Test fun folderBecomesBooksAndKeepsThePlace() {
        val b = importBook()
        put("Маяк/book.m4b", sample("book.m4b")); chapters(); put("Рунина - Лёд/bad.mp3", ByteArray(0))
        val r = folder()
        assertEquals(2 to 0, r.added to r.known)
        val m4b = all().first { it.title == "Свет маяка" }
        assertEquals(listOf("Рунина", true, 3), listOf(m4b.author, m4b.cover > 0, m4b.files.single().marks.size))
        assertTrue(app.files.audioCover(m4b.id).length() > 100)
        // Книга с тем же названием и автором связывается сама.
        assertEquals(b.id, m4b.bookId)
        runBlocking { app.dao.setHeard(m4b.id, 0, 12_345, 999, false) }
        val again = folder()
        assertEquals(0 to 2, again.added to again.known)
        assertEquals(12_345, all().first { it.id == m4b.id }.positionMs)
        // Книгу удалили — запись остаётся, но уже сама по себе.
        runBlocking { app.library.delete(b.id) }
        assertEquals("", all().first { it.id == m4b.id }.bookId)
        runBlocking { app.audiobooks.delete(m4b) }
        assertEquals(1, all().size); assertTrue(!app.files.audioCover(m4b.id).exists())
        assertTrue(File(root, "Маяк/book.m4b").exists(), "файл читателя не тронут")
    }

    @Test fun separateFilesAndTooMany() = runBlocking<Unit> {
        chapters(); put("note.txt", "текст".toByteArray())
        fun uri(p: String) = DocumentsContract.buildDocumentUriUsingTree(FolderProvider.tree, "root/$p")
        assertTrue(app.audiobooks.addFiles(List(200) { uri("$it.mp3") }).tooMany)
        assertEquals(0, app.audiobooks.addFiles(listOf(uri("note.txt"))).added)
        assertEquals(1, app.audiobooks.addFiles(listOf(uri("Рунина - Лёд/10.mp3"), uri("Рунина - Лёд/2.mp3"))).added)
        assertEquals(listOf("2.mp3", "10.mp3"), one().files.map { Uri.decode(it.uri).substringAfterLast('/') })
        // Файл, который не открывается, сказан вслух, а не пропал молча.
        assertEquals(1, app.audiobooks.addFiles(listOf(uri("нет.mp3"))).failed)
    }

    private lateinit var service: ServiceController<PlayerService>
    /** Приложение просит систему, а система здесь — мы. */
    private fun deliver() {
        while (true) {
            val i = shadowOf(app).nextStartedService ?: break
            if (i.component?.className != PlayerService::class.java.name) continue
            if (!::service.isInitialized) service = Robolectric.buildService(PlayerService::class.java).create()
            service.get().onStartCommand(i, 0, 1)
        }
    }
    private fun pass(ms: Long = 1000) { repeat((ms / 100).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(2) } }
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 8000; while (!ok()) { assertTrue(System.currentTimeMillis() < end, "не дождались: $what, ${PlayerService.state.value}"); deliver(); pass(200) } }
    private val now get() = PlayerService.state.value
    private fun close() { if (::service.isInitialized) { service.destroy(); pass(300) } }

    @Test fun playsPausesAndRemembers() {
        chapters(); folder()
        val a = one()
        PlayerService.play(app, a.id); until("звук") { now?.let { it.playing && it.ms > 1500 } == true }
        PlayerService.toggle(app); until("пауза") { now?.playing == false }
        val at = now!!.ms
        until("место записано") { one().let { it.part == 0 && it.positionMs == at && it.openedAt != null } }
        pass(); assertEquals(at, now!!.ms)
        // Файл кончился — начался следующий.
        PlayerService.toggle(app); until("следующий файл") { now?.part == 1 && now!!.ms > 500 }
        PlayerService.next(app); until("третья глава") { now?.part == 2 }
        PlayerService.back(app); until("назад через границу файла") { now?.part == 1 || now!!.ms < 500 }
        PlayerService.speed(app, 1.5f); until("скорость") { one().speed == 1.5f && now?.speed == 1.5f }
        // Звонок: замолчали и продолжили сами. Другой плеер: замолчали насовсем.
        fun focus(x: Int) { shadowOf(app.getSystemService(AudioManager::class.java)).lastAudioFocusRequest.audioFocusRequest.let { r -> android.media.AudioFocusRequest::class.java.getMethod("getOnAudioFocusChangeListener").invoke(r) as AudioManager.OnAudioFocusChangeListener }.onAudioFocusChange(x); pass(300) }
        PlayerService.play(app, a.id, 0, 0); until("снова звук") { now?.playing == true && now?.part == 0 && !now!!.loading }
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT); assertEquals(false, now!!.playing)
        focus(AudioManager.AUDIOFOCUS_GAIN); assertEquals(true, now!!.playing)
        focus(AudioManager.AUDIOFOCUS_LOSS); assertEquals(false, now!!.playing)
        focus(AudioManager.AUDIOFOCUS_GAIN); assertEquals(false, now!!.playing)
        close(); assertNull(now)
    }

    @Test fun sleepTimerAndEndOfBook() {
        put("Маяк/book.m4b", sample("book.m4b")); folder(); length = 24_000
        val a = one()
        PlayerService.play(app, a.id, 0, 6_500); until("звук") { now?.playing == true && !now!!.loading }
        PlayerService.sleep(app, -1); until("таймер") { now?.sleepAtEnd == true }
        until("остановка в конце главы") { now?.playing == false }
        assertTrue(now!!.ms in 7_700..8_600, "${now!!.ms}"); assertEquals(false, now!!.sleepAtEnd)
        PlayerService.play(app, a.id, 0, 22_000)
        until("дослушано") { one().finished }
        close()
        // Дослушанная запись включается с начала.
        service = Robolectric.buildService(PlayerService::class.java).create()
        PlayerService.play(app, a.id); until("с начала") { now?.let { it.playing && it.ms in 1..5000 } == true }
        assertEquals(false, one().finished && one().positionMs > 20_000 && now!!.ms > 20_000)
        close()
    }

    /** Глава — отдельный файл: останавливаемся на границе, а продолжаем уже со следующей. Забытый плеер уходит сам. */
    @Test fun chapterTimerBetweenFiles() {
        chapters(); folder()
        val a = one()
        PlayerService.play(app, a.id, 0, 3_000); until("звук") { now?.playing == true && !now!!.loading }
        PlayerService.sleep(app, -1); until("остановка") { now?.playing == false }
        assertEquals(false, now!!.sleepAtEnd)
        PlayerService.toggle(app); until("дальше") { now?.playing == true && now!!.part == 1 }
        PlayerService.toggle(app); until("пауза") { now?.playing == false }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(31))
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        close()
    }

    @Test fun missingFileIsExplained() {
        chapters(); folder()
        val a = one()
        length = 0
        TtsService.errors.value = null
        PlayerService.play(app, a.id); until("объяснение") { TtsService.errors.value?.contains("Не удалось открыть запись") == true }
        TtsService.errors.value = null
        close()
    }

    @Test fun textAndSoundMeet() = runBlocking<Unit> {
        val b = importBook(fb2("Свет маяка", chapters = 3))
        put("book.m4b", sample("book.m4b")); folder()
        val a = one()
        assertEquals(b.id, a.bookId)
        // Начало второй главы — это 8-я секунда, и обратно.
        assertEquals(0 to 8000L, app.audiobooks.toAudio(a, Anchor(1)))
        assertEquals(1, app.audiobooks.toText(a, 0, 8_100)!!.chapter)
        assertEquals(2, app.audiobooks.toText(a, 0, 23_000)!!.chapter)
        for (c in 0..2) for (p in listOf(0, 9, 20)) {
            val (part, ms) = app.audiobooks.toAudio(a, Anchor(c, p))!!
            val back = app.audiobooks.toText(a, part, ms)!!
            assertEquals(c, back.chapter); assertTrue(abs(back.block - p) <= 1, "$c.$p → $ms → $back")
        }
        // Читатель поправил: это место важнее расчёта.
        app.audiobooks.align(a, Anchor(1, 5), 0, 14_000)
        assertEquals(0 to 14_000L, app.audiobooks.toAudio(one(), Anchor(1, 5)))
        assertNull(app.audiobooks.toAudio(one().copy(bookId = "нет"), Anchor(1)))
    }

    @Test fun screens() {
        val b = importBook(fb2("Свет маяка", chapters = 3))
        put("Маяк/book.m4b", sample("book.m4b")); chapters(); folder(); length = 24_000
        val a = all().first { it.bookId == b.id }
        runBlocking { app.dao.setHeard(a.id, 0, 9_000, 5, false) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Аудиокниги"); shot("70-audio-home")
            rule.onAllNodesWithText("Все  ›").onFirst().performClick()
            await("Лёд"); awaitButton("Папка с аудиокнигами"); shot("71-audio-list")
            rule.onAllNodesWithText("Свет маяка").onFirst().performClick()
            await("Глава 2. Шторм"); await("Читать с этого места"); shot("72-player")
            rule.onNodeWithContentDescription("Слушать").performClick()
            eventually("звук пошёл") { deliver(); now?.playing == true && !now!!.loading }
            awaitButton("Пауза"); shot("73-player-on")
            rule.onNodeWithText("Читать с этого места").performScrollTo().performClick()
            await("Абзац 2."); shot("74-text")
            eventually("пауза") { PlayerService.toggle(app); deliver(); now?.playing == false }
        }
        close()
    }

    @Test fun readerOpensTheRecording() {
        val b = importBook(fb2("Свет маяка", chapters = 3))
        put("book.m4b", sample("book.m4b")); folder(); length = 24_000
        runBlocking { app.savePosition(b, 1, 0, 0, app.files.chapter(app.files.content(b.id), 1)) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 2.1.")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(center) }
            awaitButton("Ещё"); rule.onNodeWithContentDescription("Ещё").performClick()
            await("Слушать запись"); rule.onNodeWithText("Слушать запись").performClick()
            await("Слушать с этого места"); shot("75-listen-panel")
            rule.onNodeWithText("Слушать с этого места").performClick()
            eventually("звук с главы") { deliver(); now?.let { p -> p.playing && p.ms in 7_900..12_000 } == true }
        }
        close()
    }
}
