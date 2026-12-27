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
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.anre.CrashLog
import app.anre.MainActivity
import app.anre.R
import app.anre.core.Ambience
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

data class Sounding(val sound: Ambience, val volume: Float, val sleepAt: Long? = null)

fun Ambience.label() = when (this) { Ambience.RAIN -> R.string.sound_rain; Ambience.FIRE -> R.string.sound_fire; Ambience.FOREST -> R.string.sound_forest; Ambience.SEA -> R.string.sound_sea }

/** Дождь, камин и лес под чтение. Другим звукам не мешает: чтение вслух и аудиокнига играют поверх. */
class SoundService : Service() {
    private val scope: CoroutineScope = MainScope() + CoroutineExceptionHandler { _, e ->
        CrashLog.write(this, e)
        TtsService.errors.value = getString(R.string.action_failed)
        stopSelf()
    }
    private var job: Job? = null
    private lateinit var wake: PowerManager.WakeLock
    /** Громкость прямо сейчас: включается и уходит плавно. */
    @Volatile private var level = 0f

    private val noisy = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.sounds), NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anre:sound")
        // Каждый новый звук продлевает одну и ту же блокировку. Со счётчиком она пережила бы «Стоп» и до утра не давала телефону уснуть.
        wake.setReferenceCounted(false)
        ContextCompat.registerReceiver(this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sound = intent?.getStringExtra("sound")?.let { s -> Ambience.entries.firstOrNull { it.name == s } }
        if (sound != null) current.value = Sounding(sound, intent.getFloatExtra("volume", 0.5f), current.value?.sleepAt)
        foreground()
        if (sound == null) stopSelf() else play(sound)
        return START_NOT_STICKY
    }

    private fun play(sound: Ambience) {
        job?.cancel()
        // Спящий телефон иначе замолчал бы через минуту. На случай сбоя держим его не дольше ночи.
        wake.acquire(10 * 3_600_000L)
        job = scope.launch {
            val data = withContext(Dispatchers.Default) { sound.make() }
            withContext(Dispatchers.IO) {
                val chunk = Ambience.RATE / 4
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Ambience.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(maxOf(chunk * 2 * 4, AudioTrack.getMinBufferSize(Ambience.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))).build()
                try {
                    level = 0f
                    track.setVolume(0f)
                    track.play()
                    var at = 0
                    val calls = getSystemService(AudioManager::class.java)
                    while (isActive) {
                        val n = track.write(data, at, minOf(chunk, data.size - at))
                        if (n < 0) break
                        at = (at + n) % data.size
                        val s = current.value ?: break
                        val left = s.sleepAt?.let { it - System.currentTimeMillis() }
                        if (left != null && left <= 0) break
                        // Во время разговора молчим.
                        val aim = if (calls.mode != AudioManager.MODE_NORMAL) 0f else s.volume * if (left != null && left < FADE) left.toFloat() / FADE else 1f
                        level += (aim - level).coerceIn(-0.15f, 0.15f)
                        // Слух воспринимает громкость не линейно.
                        track.setVolume(level * level)
                        // В запасе ещё около секунды звука, поэтому телефону можно дать передохнуть.
                        delay(120)
                    }
                } finally { runCatching { track.pause(); track.flush() }; track.release() }
            }
            stopSelf()
        }
    }

    private fun foreground() {
        val stop = PendingIntent.getService(this, 1, Intent(this, SoundService::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(getString(R.string.sounds)).setContentText(current.value?.let { getString(it.sound.label()) })
            .setContentIntent(PendingIntent.getActivity(this, 14, MainActivity.continueIntent(this), PendingIntent.FLAG_IMMUTABLE)).setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), getString(R.string.stop), stop).build()).build()
        ServiceCompat.startForeground(this, 14, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        current.value = null
        scope.cancel()
        if (wake.isHeld) wake.release()
        unregisterReceiver(noisy)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "sounds"
        private const val FADE = 20_000L
        private val current = MutableStateFlow<Sounding?>(null)
        val state: StateFlow<Sounding?> = current.asStateFlow()

        fun play(c: Context, sound: Ambience, volume: Float) { c.startForegroundService(Intent(c, SoundService::class.java).putExtra("sound", sound.name).putExtra("volume", volume)) }
        fun volume(x: Float) { current.value = current.value?.copy(volume = x) }
        fun sleep(minutes: Int) { current.value = current.value?.copy(sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null) }
        fun stop(c: Context) { c.stopService(Intent(c, SoundService::class.java)) }
    }
}
