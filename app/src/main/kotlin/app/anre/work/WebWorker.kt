package app.anre.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.anre.app

/** Скачивает произведение по ссылке. Можно вернуться в браузер: работа продолжится, а после обрыва начнётся с последней главы. */
class WebWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.app.sources.share(inputData.getString(URL) ?: return Result.failure())
        return Result.success()
    }

    companion object {
        private const val URL = "url"
        fun start(context: Context, url: String) {
            val request = OneTimeWorkRequestBuilder<WebWorker>().setInputData(workDataOf(URL to url)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("web-book", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("web-book"); context.app.sources.web.value = null }
    }
}
