package app.anre.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.ServiceCompat
import app.anre.CrashLog
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.BlockType
import app.anre.core.Chapter
import app.anre.core.Cleaner
import app.anre.core.ReplaceRule
import app.anre.core.Replacer
import app.anre.core.sentences
import app.anre.core.words
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookPrefs
import app.anre.data.RuleKind
import app.anre.data.Session
import app.anre.reader.appliesTo
import app.anre.reader.savePosition
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import app.anre.data.BookStatus
import app.anre.reader.joinedVolumes

/** Что звучит сейчас. Позиции — по исходному тексту, как и у чтения глазами. */
data class Speech(
    val bookId: String, val chapter: Int, val block: Int, val start: Int, val end: Int, val playing: Boolean, val sleepAt: Long? = null,
)

class TtsService : Service() {
    private val scope: CoroutineScope = MainScope() + CoroutineExceptionHandler { _, e ->
        // Повреждённая глава останавливает чтение вслух, а не всё приложение.
        CrashLog.write(this, e)
        errors.value = getString(R.string.action_failed)
        stopSelf()
    }
    private var tts: TextToSpeech? = null
    private var ready = false
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var wakeLock: PowerManager.WakeLock
    private var book: Book? = null
    private var settings = AppSettings()
    private var replacer = Replacer(emptyList())
    private var prefs = BookPrefs()
    private var chapter: Chapter? = null
    private var hidden: Set<Int> = emptySet()
    private var chapterIndex = 0
    private var block = 0
    private var parts: List<IntRange> = emptyList()
    private var part = 0
    private var playing = false
    private var sleepJob: Job? = null
    private var sleepAt: Long? = null
    private var utterance = ""
    private var startedAt = 0L
    private var spokenWords = 0
    private var loading: Job? = null

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = pause()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_speech), NotificationManager.IMPORTANCE_LOW))
        audio = getSystemService(AudioManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anre:speech")
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(ATTRIBUTES)
            .setOnAudioFocusChangeListener { if (it < 0) scope.launch { pause() } }.build()
        session = MediaSession(this, "AnRe").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resume()
                override fun onPause() = pause()
                override fun onStop() = stopSelf()
                override fun onSkipToNext() = skip(1)
                override fun onSkipToPrevious() = skip(-1)
            })
            isActive = true
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Система требует уведомление сразу после startForegroundService.
        foreground()
        when (intent?.action) {
            PLAY -> play(intent)
            TOGGLE -> if (playing) pause() else resume()
            NEXT -> skip(1)
            PREVIOUS -> skip(-1)
            SLEEP -> sleep(intent.getIntExtra("minutes", 0))
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun play(i: Intent) {
        val id = i.getStringExtra("book") ?: return stopSelf()
        finishSession()
        loading?.cancel()
        loading = scope.launch {
            settings = app.settings.data.first()
            val b = app.dao.book(id) ?: return@launch stopSelf()
            book = b
            prefs = BookPrefs.decode(b.prefs)
            replacer = Replacer(
                app.dao.allRules().filter { it.enabled && it.appliesTo(b) && (it.kind == RuleKind.SPEECH || prefs.replacements) }
                    .map { ReplaceRule(it.from, it.to, it.caseSensitive, it.inflect) },
            )
            load(i.getIntExtra("chapter", 0))
            block = i.getIntExtra("block", 0)
            split()
            val offset = i.getIntExtra("offset", 0)
            part = parts.indexOfFirst { offset <= it.last }.coerceAtLeast(0)
            playing = true
            if (ready) speak() else engine()
        }
    }

    private fun engine() {
        tts?.shutdown()
        tts = TextToSpeech(this, { status ->
            scope.launch {
                if (status != TextToSpeech.SUCCESS) { errors.value = getString(R.string.tts_unavailable); return@launch stopSelf() }
                ready = true
                if (playing) speak()
            }
        }, settings.ttsEngine.ifEmpty { null })
        tts?.setAudioAttributes(ATTRIBUTES)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { scope.launch { if (id == utterance && playing) next() } }
            @Deprecated("Deprecated in Java") override fun onError(id: String) = fail(id)
            override fun onError(id: String, code: Int) = fail(id)
            private fun fail(id: String) { scope.launch { if (id == utterance) { errors.value = getString(R.string.tts_unavailable); pause() } } }
        })
    }

    private suspend fun load(i: Int): Boolean {
        val b = book ?: return false
        if (i !in 0 until b.chapters) return false
        val c = withContext(Dispatchers.IO) { runCatching { app.files.chapter(app.files.content(b.id), i) }.getOrNull() } ?: return false
        chapter = c
        chapterIndex = i
        hidden = Cleaner.hidden(c, prefs.clean).keys
        block = 0
        part = 0
        split()
        return true
    }

    /** Цикл читают подряд: за последней главой тома начинается следующий. */
    private suspend fun nextVolume(): Boolean {
        val b = book ?: return false
        if (chapterIndex + 1 < b.chapters || !settings.joins(b)) return false
        val volumes = joinedVolumes(app.dao.allBooks(), b)
        val next = volumes.getOrNull(volumes.indexOfFirst { it.id == b.id } + 1) ?: return false
        finishSession()
        app.library.setStatus(b.id, BookStatus.FINISHED)
        if (next.status == BookStatus.NEW || next.status == BookStatus.PLANNED || next.status == BookStatus.PAUSED) app.library.setStatus(next.id, BookStatus.READING)
        book = next
        return load(0)
    }

    private fun split() {
        val b = chapter?.blocks?.getOrNull(block)
        parts = if (b == null || block in hidden || b.type == BlockType.IMAGE || b.type == BlockType.BREAK) emptyList() else sentences(b.text)
    }

    private suspend fun next(step: Int = 1) {
        part += step
        while (part !in parts.indices) {
            val c = chapter ?: return stopSelf()
            block += step
            if (block !in c.blocks.indices) {
                if (!load(chapterIndex + step) && !(step > 0 && nextVolume())) {
                    if (step > 0) { stopSelf(); return }
                    block = 0; split(); part = 0
                    break
                }
                if (step < 0) block = maxOf(0, chapter!!.blocks.lastIndex)
            }
            split()
            part = if (step > 0) 0 else parts.lastIndex
        }
        if (playing) speak() else publish()
    }

    private fun speak() {
        val engine = tts ?: return
        val r = parts.getOrNull(part)
        if (r == null) { scope.launch { next() }; return }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return pause()
        val raw = chapter!!.blocks[block].text.substring(r.first, r.last + 1)
        engine.language = book?.language?.ifEmpty { null }?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        settings.ttsVoice.takeIf { it.isNotEmpty() }?.let { v -> runCatching { engine.voices?.firstOrNull { it.name == v } }.getOrNull()?.let { engine.voice = it } }
        engine.setSpeechRate(settings.ttsRate)
        engine.setPitch(settings.ttsPitch)
        utterance = UUID.randomUUID().toString()
        engine.stop()
        engine.speak(replacer.apply(raw).text, TextToSpeech.QUEUE_FLUSH, Bundle(), if (part == parts.lastIndex) "text" else utterance)
        // Пауза между абзацами — беззвучная фраза, по окончании которой читаем дальше.
        if (part == parts.lastIndex) engine.playSilentUtterance(settings.ttsPause.toLong().coerceAtLeast(1), TextToSpeech.QUEUE_ADD, utterance)
        spokenWords += words(raw).count()
        if (startedAt == 0L) startedAt = System.currentTimeMillis()
        if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L)
        publish()
    }

    private fun publish() {
        val b = book ?: return
        val r = parts.getOrNull(part)
        current.value = Speech(b.id, chapterIndex, block, r?.first ?: 0, (r?.last ?: -1) + 1, playing, sleepAt)
        scope.launch {
            app.savePosition(b, chapterIndex, block, r?.first ?: 0, chapter)
        }
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, chapter?.title?.ifBlank { null } ?: b.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, b.author).putString(MediaMetadata.METADATA_KEY_ALBUM, b.title).build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build(),
        )
        foreground()
    }

    private fun pause() {
        playing = false
        tts?.stop()
        utterance = ""
        audio.abandonAudioFocusRequest(focus)
        if (wakeLock.isHeld) wakeLock.release()
        finishSession()
        publish()
    }

    private fun resume() {
        if (book == null || playing) return
        playing = true
        if (ready) speak() else engine()
    }

    private fun skip(step: Int) { scope.launch { if (book != null) next(step) } }

    private fun sleep(minutes: Int) {
        sleepJob?.cancel()
        sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null
        if (minutes > 0) sleepJob = scope.launch { delay(minutes * 60_000L); sleepAt = null; pause() }
        publish()
    }

    private fun finishSession() {
        val b = book
        val from = startedAt
        val n = spokenWords
        startedAt = 0
        spokenWords = 0
        if (b == null || from == 0L || !settings.stats) return
        val ms = System.currentTimeMillis() - from
        if (ms > 5_000) app.scope.launch { app.dao.insertSessions(listOf(Session(UUID.randomUUID().toString(), b.id, from, ms, n))) }
    }

    private fun foreground() {
        fun action(icon: Int, label: Int, action: String) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), getString(label),
            PendingIntent.getService(this, action.hashCode(), Intent(this, TtsService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        val b = book
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_rune)
            .setContentTitle(b?.title ?: getString(R.string.app_name)).setContentText(chapter?.title.orEmpty())
            .setContentIntent(
                PendingIntent.getActivity(this, 9, b?.let { MainActivity.bookIntent(this, it.id) } ?: MainActivity.continueIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
            .addAction(action(android.R.drawable.ic_media_previous, R.string.previous, PREVIOUS))
            .addAction(if (playing) action(android.R.drawable.ic_media_pause, R.string.pause, TOGGLE) else action(android.R.drawable.ic_media_play, R.string.play, TOGGLE))
            .addAction(action(android.R.drawable.ic_media_next, R.string.next, NEXT))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, R.string.stop, STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .setOngoing(playing).build()
        ServiceCompat.startForeground(this, 11, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
    }

    override fun onDestroy() {
        playing = false
        finishSession()
        current.value = null
        unregisterReceiver(noisy)
        tts?.shutdown()
        if (wakeLock.isHeld) wakeLock.release()
        audio.abandonAudioFocusRequest(focus)
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "speech"
        private const val PLAY = "play"
        private const val TOGGLE = "toggle"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"
        private const val SLEEP = "sleep"
        private const val STOP = "stop"
        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        private val current = MutableStateFlow<Speech?>(null)
        val state: StateFlow<Speech?> = current.asStateFlow()
        val errors = MutableStateFlow<String?>(null)

        private fun send(c: Context, action: String, extras: Intent.() -> Unit = {}) {
            c.startForegroundService(Intent(c, TtsService::class.java).setAction(action).apply(extras))
        }

        fun play(c: Context, bookId: String, at: Anchor) = send(c, PLAY) {
            putExtra("book", bookId); putExtra("chapter", at.chapter); putExtra("block", at.block); putExtra("offset", at.offset)
        }
        fun toggle(c: Context) = send(c, TOGGLE)
        fun next(c: Context) = send(c, NEXT)
        fun previous(c: Context) = send(c, PREVIOUS)
        fun sleep(c: Context, minutes: Int) = send(c, SLEEP) { putExtra("minutes", minutes) }
        fun stop(c: Context) { c.stopService(Intent(c, TtsService::class.java)) }
    }
}
