package app.anre

import android.os.Looper
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import org.robolectric.Shadows.shadowOf
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import app.anre.data.Book
import app.anre.data.ImportResult
import kotlinx.coroutines.runBlocking
import java.io.File

internal val testApp: AnreApp get() = ApplicationProvider.getApplicationContext<Application>() as AnreApp

/**
 * Конец проверки — это конец процесса: фоновая работа не должна пережить его и упасть уже посреди следующей.
 * Заодно видно сбои, которые приложение пережило молча, только записав отчёт.
 */
internal fun AnreApp.finish() {
    scope.cancel()
    val until = System.currentTimeMillis() + 5_000
    while (scope.coroutineContext.job.children.any() && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
    // WorkManager следит за условиями работ в своём потоке: оставленный без присмотра, он падает, когда среду проверки уже разобрали.
    val works = WorkManager.getInstance(this).cancelAllWork().result
    while (!works.isDone && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
    val report = CrashLog.file(this)
    if (report.exists()) throw AssertionError("Приложение записало отчёт о сбое:\n" + report.readText())
}

private val SENTENCES = listOf(
    "Снег шёл весь вечер, и дорога к маяку пропала из виду.",
    "Смотритель зажёг лампу и долго слушал, как ветер перебирает доски причала.",
    "На третий день из-за мыса показался чужой парус.",
    "Никто не ждал гостей в такую погоду, но чайник всё равно поставили.",
    "Она записала время, направление ветра и одно слово, которое потом зачеркнула.",
)

internal fun paragraph(chapter: Int, n: Int) = "Абзац $chapter.$n. " + (0..(n % 4)).joinToString(" ") { SENTENCES[(chapter + n + it) % SENTENCES.size] }

internal fun fb2(title: String = "Свет маяка", author: String = "Рунина", chapters: Int = 6, paragraphs: Int = 25, number: Int = 1, edit: (Int, Int, String) -> String? = { _, _, s -> s }) = buildString {
    append("""<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info>""")
    append("<genre>adventure</genre><author><first-name>Анна</first-name><last-name>$author</last-name></author><book-title>$title</book-title>")
    append("""<annotation><p>История смотрителя, который ждал один корабль.</p></annotation><lang>ru</lang><sequence name="Северные маяки" number="$number"/></title-info></description><body>""")
    for (c in 1..chapters) {
        append("<section><title><p>Глава $c</p></title>")
        for (p in 1..paragraphs) edit(c, p, paragraph(c, p))?.let { append("<p>$it</p>") }
        append("</section>")
    }
    append("</body></FictionBook>")
}

internal fun file(name: String, text: String): File = File(testApp.cacheDir, name).apply { writeText(text) }

internal fun importBook(text: String = fb2(), name: String = "book.fb2"): Book = runBlocking {
    (testApp.library.import(file(name, text), name).single() as ImportResult.Added).book
}
