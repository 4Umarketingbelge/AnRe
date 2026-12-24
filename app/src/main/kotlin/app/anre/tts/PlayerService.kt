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
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.anre.CrashLog
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.data.AudioItem
import app.anre.data.AudioPart
import app.anre.data.AudioSpot
import app.anre.data.BookFiles
import app.anre.data.Session
import app.anre.data.encodeParts
import app.anre.data.files
import app.anre.data.spots
import java.util.UUID
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

/** Что звучит из своих записей. [loading] — файл ещё открывается. */
data class Listening(
    val id: String, val title: String, val part: Int, val ms: Long, val playing: Boolean, val loading: Boolean = false, val speed: Float = 1f,
    val sleepAt: Long? = null, val sleepAtEnd: Boolean = false,
)

/** Проигрывает аудиокниги читателя, в том числе с погашенным экраном. */
class PlayerService : Service() {
    private val scope: CoroutineScope = MainScope() + CoroutineExceptionHandler { _, e ->
        CrashLog.write(this, e)
        TtsService.errors.value = getString(R.string.action_failed)
        stopSelf()
    }
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private var player: MediaPlayer? = null
    private var ready = false
    private var item: AudioItem? = null
    private var parts: List<AudioPart> = emptyList()
    private var chapters: List<AudioSpot> = emptyList()
    private var cover: Bitmap? = null
    private var part = 0
    private var ms = 0L
    private var speed = 1f
    /** Чего хочет читатель. Файл при этом может ещё открываться. */
    private var wanted = false
    /** Звук прервал звонок или навигатор: когда они замолчат, продолжаем сами. */
    private var interrupted = false
    private var pausedAt = 0L
    private var sleepAt: Long? = null
    private var sleepAtEnd = false
    private var stopHere: AudioSpot? = null
    private var ticker: Job? = null
    private var idle: Job? = null
    private var opening: Job? = null
    private var startedAt = 0L

    private val noisy = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = pause() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.audiobooks), NotificationManager.IMPORTANCE_LOW))
        audio = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(ATTRIBUTES).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change -> scope.launch { focused(change) } }.build()
        session = MediaSession(this, "AnRe audio").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resume()
                override fun onPause() = pause()
                override fun onStop() = stopSelf()
                override fun onSkipToNext() = chapter(1)
                override fun onSkipToPrevious() = chapter(-1)
                override fun onFastForward() = jump(FORWARD_MS)
                override fun onRewind() = jump(-BACK_MS)
                override fun onSeekTo(pos: Long) = seek(part, pos)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) { if (action == BACK) jump(-BACK_MS) else if (action == FORWARD) jump(FORWARD_MS) }
            })
            isActive = true
        }
        ContextCompat.registerReceiver(this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun focused(change: Int) {
        if (change == AudioManager.AUDIOFOCUS_GAIN) { if (interrupted) resume(); return }
        val back = wanted && change != AudioManager.AUDIOFOCUS_LOSS
        pause(keepFocus = back)
        interrupted = back
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Система требует уведомление сразу после startForegroundService.
        foreground()
        when (intent?.action) {
            PLAY -> open(intent.getStringExtra("id").orEmpty(), intent.getIntExtra("part", -1), intent.getLongExtra("ms", 0))
            SEEK -> seek(intent.getIntExtra("part", part), intent.getLongExtra("ms", 0))
            TOGGLE -> if (wanted) pause() else resume()
            NEXT -> chapter(1)
            PREVIOUS -> chapter(-1)
            FORWARD -> jump(FORWARD_MS)
            BACK -> jump(-BACK_MS)
            SPEED -> changeSpeed(intent.getFloatExtra("speed", 1f))
            SLEEP -> sleep(intent.getIntExtra("minutes", 0))
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    /** [at] −1 — продолжить с того места, где остановились. */
    private fun open(id: String, at: Int, from: Long) {
        val now = item
        if (now?.id == id && at >= 0) { wanted = true; return seek(at, from) }
        if (now?.id == id) return resume()
        remember()
        finishSession()
        opening?.cancel()
        close()
        item = null
        opening = scope.launch {
            val a = app.dao.audioItem(id) ?: return@launch stopSelf()
            parts = a.files
            if (parts.isEmpty()) return@launch stopSelf()
            chapters = spots(parts)
            item = a
            speed = a.speed
            cover = withContext(Dispatchers.IO) { runCatching { BookFiles.decode(app.files.audioCover(id), 320) }.getOrNull() }
            wanted = true
            // Дослушанная книга начинается сначала.
            if (at >= 0) load(at, from) else if (a.finished) load(0, 0) else load(a.part, a.positionMs)
        }
    }

    private fun load(index: Int, from: Long) {
        val p = parts.getOrNull(index) ?: return stopSelf()
        close()
        part = index
        ms = from.coerceAtLeast(0)
        publish()
        val m = MediaPlayer()
        player = m
        m.setAudioAttributes(ATTRIBUTES)
        m.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
        m.setOnPreparedListener { if (it === player) prepared(it) }
        m.setOnCompletionListener { if (it === player && ready) completed() }
        m.setOnErrorListener { it, _, _ -> if (it === player) broken(); true }
        opening = scope.launch {
            try {
                // Открытие файла из облачной папки может занять время: экран в этом участвовать не должен.
                withContext(Dispatchers.IO) { m.setDataSource(this@PlayerService, Uri.parse(p.uri)) }
                if (m === player) m.prepareAsync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (m === player) broken()
            }
        }
    }

    private fun prepared(m: MediaPlayer) {
        ready = true
        val real = m.duration.toLong()
        val p = parts[part]
        // Подписи иногда врут о длине; верим тому, кто файл открыл.
        if (real > 0 && kotlin.math.abs(real - p.durationMs) > 1500) {
            parts = parts.toMutableList().also { it[part] = p.copy(durationMs = real) }
            chapters = spots(parts)
            val id = item?.id
            val total = parts.sumOf { it.durationMs }
            val text = encodeParts(parts)
            if (id != null) app.scope.launch { app.dao.setParts(id, text, total) }
        }
        if (ms > 0) m.seekTo(ms.coerceAtMost(maxOf(0, real - 500)), MediaPlayer.SEEK_CLOSEST)
        if (wanted) start() else publish()
    }

    private fun start() {
        val m = player?.takeIf { ready } ?: return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return pause()
        interrupted = false
        idle?.cancel()
        m.start()
        tune(m)
        if (sleepAtEnd && stopHere == null) stopHere = here()
        if (startedAt == 0L) startedAt = System.currentTimeMillis()
        publish()
        ticker?.cancel()
        ticker = scope.launch {
            var n = 0
            while (isActive) {
                delay(500)
                if (!ready || player !== m) return@launch
                ms = m.currentPosition.toLong()
                val end = stopHere
                if (end != null && (end.part != part || ms >= end.endMs - 200)) { sleepAtEnd = false; stopHere = null; pause(); return@launch }
                val left = sleepAt?.let { it - System.currentTimeMillis() }
                if (left != null) {
                    // Последние секунды звук тихо уходит, чтобы не разбудить тишиной.
                    if (left <= 0) { sleepAt = null; pause(); m.setVolume(1f, 1f); return@launch }
                    if (left < FADE) (left.toFloat() / FADE).let { m.setVolume(it, it) }
                }
                show()
                if (++n % 20 == 0) remember()
            }
        }
    }

    /** Скорость меняем только у звучащей записи: у стоящей эта команда сама включила бы звук. */
    private fun tune(m: MediaPlayer) { try { m.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f) } catch (e: IllegalArgumentException) { /* устройство не умеет — играет как есть */ } catch (e: IllegalStateException) { } }

    private fun completed() {
        if (part < parts.lastIndex) {
            if (sleepAtEnd) { sleepAtEnd = false; stopHere = null; wanted = false; finishSession(); pausedAt = System.currentTimeMillis(); audio.abandonAudioFocusRequest(focus); waitIdle() }
            load(part + 1, 0)
            remember()
            return
        }
        ms = parts[part].durationMs
        pause(finished = true)
        stopSelf()
    }

    private fun broken() {
        TtsService.errors.value = getString(R.string.audio_missing, parts.getOrNull(part)?.name.orEmpty())
        wanted = false
        close()
        remember()
        finishSession()
        publish()
        stopSelf()
    }

    private fun pause(keepFocus: Boolean = false, finished: Boolean = false) {
        interrupted = false
        wanted = false
        ticker?.cancel()
        if (!finished) player?.takeIf { ready }?.let { m -> runCatching { ms = m.currentPosition.toLong(); if (m.isPlaying) m.pause() } }
        if (!keepFocus) audio.abandonAudioFocusRequest(focus)
        pausedAt = System.currentTimeMillis()
        remember(finished)
        finishSession()
        publish()
        waitIdle()
    }

    /** Забытая на паузе запись не должна держать приложение в памяти до утра. */
    private fun waitIdle() { idle?.cancel(); idle = scope.launch { delay(30 * 60_000L); stopSelf() } }

    private fun resume() {
        if (item == null || wanted) return
        wanted = true
        if (player == null) return load(part, ms)
        if (!ready) return publish()
        // После долгой паузы возвращаемся чуть назад: так проще вспомнить, о чём шла речь.
        val away = System.currentTimeMillis() - pausedAt
        if (pausedAt > 0 && away > 60_000) { ms = (ms - if (away > 3_600_000) 20_000 else 8_000).coerceAtLeast(0); player?.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }
        start()
    }

    private fun seek(to: Int, at: Long) {
        if (item == null) return
        stopHere = null
        if (to != part || player == null) return load(to.coerceIn(parts.indices), at)
        ms = at.coerceIn(0, parts[part].durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (ready) { player?.seekTo(ms, MediaPlayer.SEEK_CLOSEST); if (wanted && player?.isPlaying != true) start() }
        if (sleepAtEnd) stopHere = here()
        remember()
        publish()
    }

    private fun jump(by: Long) {
        if (item == null) return
        val to = position() + by
        val length = parts[part].durationMs
        when {
            to < 0 && part > 0 -> seek(part - 1, (parts[part - 1].durationMs + to).coerceAtLeast(0))
            to >= length && length > 0 && part < parts.lastIndex -> seek(part + 1, 0)
            else -> seek(part, to.coerceIn(0, maxOf(0, length - 1000)))
        }
    }

    private fun here(): AudioSpot? { val at = position(); return chapters.lastOrNull { it.part == part && it.startMs <= at } }

    private fun chapter(step: Int) {
        if (item == null) return
        val now = chapters.indexOf(here())
        // Как в любом плеере: первое нажатие «назад» возвращает к началу главы, второе — к предыдущей.
        val to = if (step < 0 && now >= 0 && position() - chapters[now].startMs > 4000) now else now + step
        chapters.getOrNull(to)?.let { seek(it.part, it.startMs) }
    }

    private fun position(): Long = player?.takeIf { ready }?.let { runCatching { it.currentPosition.toLong() }.getOrNull() } ?: ms

    private fun changeSpeed(x: Float) {
        speed = x.coerceIn(0.5f, 3f)
        val id = item?.id ?: return
        app.scope.launch { app.dao.setSpeed(id, speed) }
        player?.takeIf { ready && it.isPlaying }?.let(::tune)
        publish()
    }

    /** [minutes] −1 — до конца главы, 0 — выключить. */
    private fun sleep(minutes: Int) {
        sleepAtEnd = minutes < 0
        stopHere = if (sleepAtEnd) here() else null
        sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null
        player?.takeIf { ready }?.setVolume(1f, 1f)
        publish()
    }

    private fun remember(finished: Boolean = false) {
        val a = item ?: return
        val (p, at) = part to ms
        app.scope.launch { app.dao.setHeard(a.id, p, at, System.currentTimeMillis(), finished) }
    }

    /** Время с книгой, которая есть и в тексте, входит в общую статистику. */
    private fun finishSession() {
        val from = startedAt
        val book = item?.bookId.orEmpty()
        startedAt = 0
        val long = System.currentTimeMillis() - from
        if (from == 0L || book.isEmpty() || long < 5_000) return
        app.scope.launch { if (app.settings.data.first().stats) app.dao.insertSessions(listOf(Session(UUID.randomUUID().toString(), book, from, long, 0))) }
    }

    private fun close() {
        ticker?.cancel()
        ready = false
        player?.release()
        player = null
    }

    private fun show() { val a = item ?: return; current.value = Listening(a.id, a.title, part, ms, wanted, !ready && wanted, speed, sleepAt, sleepAtEnd) }

    private fun publish() {
        val a = item ?: return
        show()
        val spot = chapters.lastOrNull { it.part == part && it.startMs <= ms }
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, spot?.title?.ifBlank { null } ?: a.title).putString(MediaMetadata.METADATA_KEY_ARTIST, a.author.ifBlank { a.title })
                .putString(MediaMetadata.METADATA_KEY_ALBUM, a.title).putLong(MediaMetadata.METADATA_KEY_DURATION, parts.getOrNull(part)?.durationMs ?: 0)
                .apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder().setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND,
            ).addCustomAction(BACK, getString(R.string.back_15), R.drawable.ic_back_15).addCustomAction(FORWARD, getString(R.string.forward_30), R.drawable.ic_forward_30)
                .setState(if (wanted && ready) PlaybackState.STATE_PLAYING else if (wanted) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PAUSED, ms, if (wanted && ready) speed else 0f).build(),
        )
        foreground()
    }

    private fun foreground() {
        fun action(icon: Int, label: Int, action: String) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), getString(label),
            PendingIntent.getService(this, 100 + action.hashCode(), Intent(this, PlayerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        val a = item
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(a?.title ?: getString(R.string.app_name))
            .setContentText(chapters.lastOrNull { it.part == part && it.startMs <= ms }?.title.orEmpty()).setLargeIcon(cover)
            .setContentIntent(PendingIntent.getActivity(this, 12, a?.let { MainActivity.listenIntent(this, it.id) } ?: MainActivity.continueIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(action(R.drawable.ic_back_15, R.string.back_15, BACK))
            .addAction(if (wanted) action(android.R.drawable.ic_media_pause, R.string.pause, TOGGLE) else action(android.R.drawable.ic_media_play, R.string.play, TOGGLE))
            .addAction(action(R.drawable.ic_forward_30, R.string.forward_30, FORWARD))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, R.string.stop, STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).setOngoing(wanted).build()
        ServiceCompat.startForeground(this, 13, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
    }

    override fun onDestroy() {
        if (wanted) { ms = position(); remember() }
        wanted = false
        finishSession()
        close()
        current.value = null
        unregisterReceiver(noisy)
        audio.abandonAudioFocusRequest(focus)
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "audiobooks"
        private const val PLAY = "play"
        private const val SEEK = "seek"
        private const val TOGGLE = "toggle"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"
        private const val FORWARD = "forward"
        private const val BACK = "back"
        private const val SPEED = "speed"
        private const val SLEEP = "sleep"
        private const val STOP = "stop"
        private const val FORWARD_MS = 30_000L
        private const val BACK_MS = 15_000L
        private const val FADE = 8_000L
        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        private val current = MutableStateFlow<Listening?>(null)
        val state: StateFlow<Listening?> = current.asStateFlow()

        private fun send(c: Context, action: String, extras: Intent.() -> Unit = {}) { c.startForegroundService(Intent(c, PlayerService::class.java).setAction(action).apply(extras)) }

        fun play(c: Context, id: String, part: Int = -1, ms: Long = 0) = send(c, PLAY) { putExtra("id", id); putExtra("part", part); putExtra("ms", ms) }
        /** Остальные команды имеют смысл, только пока плеер открыт. */
        private fun tell(c: Context, action: String, extras: Intent.() -> Unit = {}) { if (current.value != null) send(c, action, extras) }
        /** Переставляет место, не включая звук, если запись на паузе. */
        fun seek(c: Context, part: Int, ms: Long) = tell(c, SEEK) { putExtra("part", part); putExtra("ms", ms) }
        fun toggle(c: Context) = tell(c, TOGGLE)
        fun next(c: Context) = tell(c, NEXT)
        fun previous(c: Context) = tell(c, PREVIOUS)
        fun forward(c: Context) = tell(c, FORWARD)
        fun back(c: Context) = tell(c, BACK)
        fun speed(c: Context, x: Float) = tell(c, SPEED) { putExtra("speed", x) }
        fun sleep(c: Context, minutes: Int) = tell(c, SLEEP) { putExtra("minutes", minutes) }
        fun stop(c: Context) { c.stopService(Intent(c, PlayerService::class.java)) }
    }
}
