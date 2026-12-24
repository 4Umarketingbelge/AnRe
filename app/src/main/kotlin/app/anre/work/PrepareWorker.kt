package app.anre.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.anre.app
import kotlinx.coroutines.flow.first

/** Переносит найденные в папках книги в библиотеку по одной. Прерванная работа продолжается с той же книги. */
class PrepareWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        while (app.settings.data.first().keepCopies) {
            if (!app.library.enoughSpace()) return Result.success()
            if (!app.library.prepareNext()) break
        }
        // Книги, добавленные прежними версиями, получают указатель слов для мгновенного поиска.
        app.library.indexAll()
        return Result.success()
    }

    companion object {
        private const val WORK = "prepare-books"
        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<PrepareWorker>().setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build()).build()
            // Новая работа встаёт за идущей: та могла уже решить, что готовить больше нечего.
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
