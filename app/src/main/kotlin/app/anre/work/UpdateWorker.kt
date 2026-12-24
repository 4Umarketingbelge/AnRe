package app.anre.work

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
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
import app.anre.data.Updater
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Раз в сутки смотрит, не появилась ли в папке Диска новая версия, и ставит её, пока приложением не пользуются. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        val s = app.settings.data.first()
        if (!s.autoUpdate || s.updateFolder.isBlank()) return Result.success()
        try {
            val found = app.updater.check(s.updateFolder) ?: return Result.success()
            val apk = app.updater.download(found)
            // Установка закрывает приложение: посреди чтения или озвучки только предупреждаем.
            if (inUse() || !app.updater.allowed()) notify(applicationContext, found.name) else app.updater.install(apk)
        } catch (e: IOException) {
            return if (runAttemptCount < 3) Result.retry() else Result.success()
        }
        return Result.success()
    }

    private fun inUse(): Boolean {
        val me = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(me)
        return me.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
    }

    companion object {
        private const val WORK = "app-update"
        private const val CHANNEL = "app"

        fun schedule(context: Context, enabled: Boolean, wifiOnly: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(WORK); return }
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun notify(context: Context, name: String, intent: Intent = Intent(context, MainActivity::class.java).setAction(MainActivity.UPDATE)) {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_app), NotificationManager.IMPORTANCE_DEFAULT))
            nm.notify(
                "app", 1,
                NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(context.getString(R.string.update_ready)).setContentText(name).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(context, 11, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build(),
            )
        }
    }
}

/** Ответ системного установщика. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
                // Из фона окно открыть нельзя: тогда подтверждение ждёт в уведомлении.
                if (runCatching { context.startActivity(confirm) }.isFailure || !MainActivity.visible) UpdateWorker.notify(context, context.getString(R.string.update_confirm), confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Updater.failure.value = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        }
    }
}
