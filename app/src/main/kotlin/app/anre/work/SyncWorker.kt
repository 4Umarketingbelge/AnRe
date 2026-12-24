package app.anre.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.anre.app
import java.util.concurrent.TimeUnit

/** Обмен с другими устройствами после чтения: приложение могут закрыть сразу, а дочитанное должно уйти. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (applicationContext.app.sync.run()) Result.success() else if (runAttemptCount < 4) Result.retry() else Result.success()

    companion object {
        private const val WORK = "sync"
        fun soon(context: Context) {
            // Пауза — чтобы успело записаться последнее место в книге.
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(3, TimeUnit.SECONDS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build(),
            )
        }
    }
}
