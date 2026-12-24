package app.anre

import android.os.Looper
import androidx.work.Configuration
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Приложение для проверок: полка пустая. Указано в robolectric.properties. */
class TestApp : AnreApp() {
    override val withGifts = false

    /** Потоки WorkManager свои у каждой проверки: иначе его работа доживает до следующей и падает уже там. */
    private val workers = ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadPoolExecutor.DiscardPolicy())
    private val configuration by lazy { Configuration.Builder().setExecutor(workers).setTaskExecutor(workers).build() }
    override val workManagerConfiguration get() = configuration

    fun stopWork() {
        workers.shutdown()
        val until = System.currentTimeMillis() + 5_000
        while (!workers.awaitTermination(2, TimeUnit.MILLISECONDS) && System.currentTimeMillis() < until) shadowOf(Looper.getMainLooper()).idle()
    }
}
