package app.anre.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.tts.AudioState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Записывает книгу в аудиофайлы. Работа долгая, поэтому идёт с уведомлением: иначе система остановит её через десять минут. */
class AudioWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val audio = applicationContext.app.audio
        runCatching { setForeground(getForegroundInfo()) }
        val shown = launch {
            while (true) { delay(3_000); runCatching { applicationContext.getSystemService(NotificationManager::class.java).notify(ID, notification(audio.state.value)) } }
        }
        try {
            audio.record(inputData.getString(BOOK) ?: return@coroutineScope Result.failure(), inputData.getInt(FROM, 0), inputData.getInt(TO, 0))
        } finally {
            shown.cancel()
        }
        Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = notification(applicationContext.app.audio.state.value)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(ID, n)
    }

    private fun notification(s: AudioState?): Notification {
        val c = applicationContext
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.audio_saving), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(s?.title?.ifEmpty { null } ?: c.getString(R.string.audio_saving))
            .setContentText(c.getString(R.string.audio_saving)).setProgress(100, ((s?.progress ?: 0f) * 100).toInt(), s == null).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(c, 12, MainActivity.continueIntent(c), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(Notification.Action.Builder(null, c.getString(R.string.stop), WorkManager.getInstance(c).createCancelPendingIntent(id)).build()).build()
    }

    companion object {
        private const val WORK = "audio-book"
        private const val CHANNEL = "audio"
        private const val ID = 12
        private const val BOOK = "book"
        private const val FROM = "from"
        private const val TO = "to"

        fun start(context: Context, bookId: String, from: Int, to: Int) {
            val request = OneTimeWorkRequestBuilder<AudioWorker>().setInputData(workDataOf(BOOK to bookId, FROM to from, TO to to)).build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(WORK); context.app.audio.state.value = null }
    }
}
