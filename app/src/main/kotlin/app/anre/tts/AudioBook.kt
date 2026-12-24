package app.anre.tts

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.anre.AnreApp
import app.anre.CrashLog
import app.anre.core.AudioSink
import app.anre.core.Phrase
import app.anre.core.Pcm
import app.anre.core.Wav
import app.anre.core.WavSink
import app.anre.data.AppSettings
import app.anre.data.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/** Запись книги в файлы. [error] — строка для читателя, если дело не дошло до конца. */
data class AudioState(
    val bookId: String, val title: String, val chapter: Int, val from: Int, val to: Int, val progress: Float,
    val done: Boolean = false, val error: Boolean = false, val saved: Int = 0,
) {
    val running get() = !done && !error
}

/** Превращает фразы в звук. */
interface Speaker : AutoCloseable {
    suspend fun open(settings: AppSettings): Boolean
    /** null — движок не справился с фразой. */
    suspend fun say(narrator: Narrator, phrase: Phrase, text: String): Pcm?
}

class EngineSpeaker(private val context: Context, private val dir: File) : Speaker {
    private var tts: TextToSpeech? = null
    private var voices = emptyList<android.speech.tts.Voice>()
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    override suspend fun open(settings: AppSettings): Boolean = withContext(Dispatchers.Main) {
        val ready = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context, { ready.complete(it == TextToSpeech.SUCCESS) }, settings.ttsEngine.ifEmpty { null })
        tts = engine
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { waiting.remove(id)?.complete(true) }
            @Deprecated("Deprecated in Java") override fun onError(id: String) { waiting.remove(id)?.complete(false) }
            override fun onError(id: String, code: Int) { waiting.remove(id)?.complete(false) }
            override fun onStop(id: String, interrupted: Boolean) { waiting.remove(id)?.complete(false) }
        })
        (withTimeoutOrNull(20_000) { ready.await() } ?: false).also { if (it) voices = Narrator.voices(engine) }
    }

    override suspend fun say(narrator: Narrator, phrase: Phrase, text: String): Pcm? {
        val engine = tts ?: return null
        val file = File(dir, "phrase.wav")
        // Движок изредка спотыкается на отдельной фразе; второй раз она обычно удаётся.
        repeat(2) {
            file.delete()
            val id = UUID.randomUUID().toString()
            val done = CompletableDeferred<Boolean>().also { waiting[id] = it }
            narrator.tune(engine, voices, phrase)
            val ok = engine.synthesizeToFile(text, Bundle(), file, id) == TextToSpeech.SUCCESS && withTimeoutOrNull(120_000) { done.await() } == true
            waiting.remove(id)
            if (ok) runCatching { return withContext(Dispatchers.IO) { file.inputStream().use(Wav::read) } }.onFailure { if (it is CancellationException) throw it }
        }
        return null
    }

    override fun close() { tts?.stop(); tts?.shutdown(); tts = null }
}

/** AAC в контейнере M4A: играет в любом плеере и в машине, час звука — около 30 МБ. */
class M4aSink(file: File, private val rate: Int) : AudioSink {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var frames = 0L
    private var closed = false

    init {
        try {
            codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    override fun write(samples: ShortArray) {
        var at = 0
        while (at < samples.size) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val buf = codec.getInputBuffer(i)!!.apply { clear() }.order(java.nio.ByteOrder.nativeOrder())
                val n = minOf(samples.size - at, buf.remaining() / 2)
                buf.asShortBuffer().put(samples, at, n)
                codec.queueInputBuffer(i, 0, n * 2, frames * 1_000_000 / rate, 0)
                frames += n
                at += n
            }
            drain(false)
        }
    }

    private fun drain(end: Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        while (true) {
            val o = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                o == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!end) return; if (System.nanoTime() > until) throw IOException("encoder is stuck") }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                o >= 0 -> {
                    if (info.size > 0 && track >= 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    override fun finish() {
        var i = -1
        while (i < 0) { i = codec.dequeueInputBuffer(10_000); if (i < 0) drain(false) }
        codec.queueInputBuffer(i, 0, 0, frames * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        muxer.stop()
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { codec.stop() }
        codec.release()
        // Недописанный файл MediaMuxer закрывает с ошибкой; он всё равно будет удалён.
        runCatching { muxer.release() }
    }
}

/** Записывает главы в папку читателя: отдельная папка на книгу, отдельный файл на главу. Прерванную запись можно продолжить. */
class AudioBook(private val app: AnreApp) {
    val state = MutableStateFlow<AudioState?>(null)
    var speaker: (File) -> Speaker = { EngineSpeaker(app, it) }
    var sink: (File, Int) -> Pair<AudioSink, String> = { f, rate ->
        // На редком устройстве без кодировщика AAC остаётся обычный WAV.
        runCatching { M4aSink(f, rate) to "m4a" }.getOrElse { WavSink(f, rate) to "wav" }
    }

    suspend fun record(bookId: String, from: Int, to: Int): Unit = withContext(Dispatchers.IO) {
        val dir = File(app.cacheDir, "audio").apply { deleteRecursively(); mkdirs() }
        var saved = 0
        try {
            val settings = app.settings.data.first()
            val book = app.dao.book(bookId)?.let { if (it.ready) it else app.library.prepare(bookId) } ?: return@withContext
            val chapters = from.coerceAtLeast(0)..to.coerceAtMost(book.chapters - 1)
            if (chapters.isEmpty()) return@withContext
            state.value = AudioState(bookId, book.title, chapters.first, chapters.first, chapters.last, 0f)
            val folder = folder(Uri.parse(settings.audioFolder), book)
            val ready = files(folder)
            speaker(dir).use { voice ->
                if (!voice.open(settings)) throw IOException("no speech engine")
                val narrator = Narrator(book, settings, app.dao.allRules())
                val sizes = app.files.index(app.files.content(bookId)).chapters
                val total = chapters.sumOf { sizes[it].chars }.coerceAtLeast(1)
                var before = 0
                for (c in chapters) {
                    val done = before
                    state.value = state.value?.copy(chapter = c, progress = done.toFloat() / total)
                    // Готовые главы не записываем заново: так продолжается прерванная работа.
                    if (chapters.first != chapters.last && ready.any { it.startsWith(number(c, book.chapters) + " ") }) saved++
                    else if (chapter(book, c, narrator, voice, folder, dir) { x -> state.value = state.value?.copy(progress = (done + x) / total) }) saved++
                    before += sizes[c].chars
                }
            }
            state.value = state.value?.copy(done = true, progress = 1f, saved = saved)
        } catch (e: CancellationException) {
            state.value = null
            throw e
        } catch (e: Exception) {
            if (e !is IOException && e !is SecurityException && e !is IllegalArgumentException) CrashLog.write(app, e)
            state.value = (state.value ?: AudioState(bookId, "", from, from, to, 0f)).copy(error = true, saved = saved)
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun chapter(book: Book, c: Int, narrator: Narrator, voice: Speaker, folder: Uri, dir: File, progress: (Float) -> Unit): Boolean {
        val chapter = app.files.chapter(app.files.content(book.id), c)
        val temp = File(dir, "chapter")
        var out: AudioSink? = null
        var type = ""
        var rate = 0
        var read = 0
        var failed = 0
        var count = 0
        try {
            narrator.script(chapter).forEachIndexed { b, phrases ->
                for (p in phrases) {
                    val text = narrator.text(chapter, b, p)
                    if (text.none { it.isLetterOrDigit() }) continue
                    count++
                    val pcm = voice.say(narrator, p, text)
                    // Одна неудачная фраза не повод терять главу, а вот молчание подряд — это уже неработающий голос.
                    if (pcm == null) { if (++failed > 3 && failed * 5 > count) throw IOException("speech engine failed"); continue }
                    val s = out ?: sink(temp, pcm.rate).let { (s, t) -> out = s; type = t; rate = pcm.rate; s }
                    s.write(pcm.at(rate))
                    progress((read + p.end).toFloat())
                }
                if (phrases.isNotEmpty()) out?.write(ShortArray((rate.toLong() * narrator.settings.ttsPause / 1000).toInt()))
                read += chapter.blocks[b].text.length
            }
            // Глава из одних картинок файла не даёт.
            val s = out ?: return if (failed > 0) throw IOException("speech engine failed") else false
            s.finish()
            s.close()
            save(folder, number(c, book.chapters) + " " + safe(chapter.title.ifBlank { book.title }), type, temp)
            return true
        } finally {
            out?.close()
            temp.delete()
        }
    }

    private suspend fun save(folder: Uri, name: String, type: String, file: File) {
        val r = app.contentResolver
        val doc = DocumentsContract.createDocument(r, folder, if (type == "m4a") "audio/mp4" else "audio/x-wav", "$name.$type") ?: throw IOException("no folder")
        try {
            r.openOutputStream(doc, "w")!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { DocumentsContract.deleteDocument(r, doc) } }
            throw e
        }
    }

    private fun children(dir: Uri): List<Triple<String, String, String>> {
        val c = DocumentsContract.Document.COLUMN_DOCUMENT_ID
        val out = ArrayList<Triple<String, String, String>>()
        app.contentResolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir)),
            arrayOf(c, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null,
        )?.use { while (it.moveToNext()) out += Triple(it.getString(0), it.getString(1).orEmpty(), it.getString(2).orEmpty()) }
        return out
    }

    private fun files(dir: Uri) = children(dir).map { it.second }

    private fun folder(tree: Uri, book: Book): Uri {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = safe(listOf(book.author, book.title).filter { it.isNotBlank() }.joinToString(" - "))
        children(root).firstOrNull { it.second == name && it.third == DocumentsContract.Document.MIME_TYPE_DIR }?.let { return DocumentsContract.buildDocumentUriUsingTree(tree, it.first) }
        return DocumentsContract.createDocument(app.contentResolver, root, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: throw IOException("no folder")
    }

    private fun number(c: Int, total: Int) = (c + 1).toString().padStart(maxOf(2, total.toString().length), '0')
    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.').take(80).trim().ifEmpty { "AnRe" }
}
