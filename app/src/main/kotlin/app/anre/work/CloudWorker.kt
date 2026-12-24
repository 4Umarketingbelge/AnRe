package app.anre.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.anre.app

/** Скачивает книги из облачных папок. Если система прервёт работу, она продолжится с того же места. */
class CloudWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.app.cloud.sync(inputData.getStringArray(LINKS)?.toList().orEmpty())
        return Result.success()
    }

    companion object {
        private const val LINKS = "links"
        fun start(context: Context, links: List<String>) {
            val request = OneTimeWorkRequestBuilder<CloudWorker>().setInputData(workDataOf(LINKS to links.toTypedArray())).build()
            WorkManager.getInstance(context).enqueueUniqueWork("cloud-books", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
