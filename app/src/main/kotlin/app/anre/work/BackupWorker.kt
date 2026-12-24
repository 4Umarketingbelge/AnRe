package app.anre.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.anre.app
import java.util.concurrent.TimeUnit

/** Копия библиотеки в папку, выбранную читателем. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Папка может быть временно недоступна (вынули карту): попробуем ещё пару раз, потом — в следующий срок.
        return if (applicationContext.app.backup.auto()) Result.success() else if (runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK = "auto-backup"

        fun schedule(context: Context, folder: String, days: Int) {
            val wm = WorkManager.getInstance(context)
            if (folder.isEmpty()) { wm.cancelUniqueWork(WORK); return }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(days.coerceAtLeast(1).toLong(), TimeUnit.DAYS)
                .setInitialDelay(days.coerceAtLeast(1).toLong(), TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
