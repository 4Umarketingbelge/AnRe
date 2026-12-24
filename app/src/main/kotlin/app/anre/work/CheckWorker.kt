package app.anre.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.data.CheckReport
import app.anre.data.UpdateResult
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        val s = app.settings.data.first()
        if (!s.network || !s.backgroundChecks) return Result.success()
        notify(applicationContext, app.sources.checkAll())
        return Result.success()
    }

    companion object {
        private const val WORK = "check-sources"
        private const val CHANNEL = "updates"

        fun schedule(context: Context, enabled: Boolean, wifiOnly: Boolean, hours: Int) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(WORK); return }
            val request = PeriodicWorkRequestBuilder<CheckWorker>(hours.coerceAtLeast(1).toLong(), TimeUnit.HOURS)
                .setInitialDelay(hours.coerceAtLeast(1).toLong(), TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true).build(),
                ).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        private fun notify(context: Context, report: CheckReport) {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT))
            fun post(tag: String, title: String, text: String, intent: Intent) = nm.notify(
                tag, 1,
                NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(title).setContentText(text).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(context, tag.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build(),
            )
            for ((book, r) in report.books) {
                val text = when (r) {
                    is UpdateResult.Appended -> context.resources.getQuantityString(R.plurals.new_chapters, r.count, r.count)
                    is UpdateResult.NeedsReview -> context.getString(R.string.text_changed)
                    is UpdateResult.OnSite -> context.getString(R.string.site_news, r.count)
                    UpdateResult.Same -> continue
                }
                post(book.id, book.title, text, MainActivity.bookIntent(context, book.id))
            }
            if (report.items.isNotEmpty()) {
                post("feeds", context.getString(R.string.feed_news), report.items.take(3).joinToString(" · ") { it.title }, Intent(context, MainActivity::class.java))
            }
        }
    }
}
