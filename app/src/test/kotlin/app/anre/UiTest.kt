package app.anre

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.content.FileProvider
import androidx.core.graphics.withTranslation
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Session
import app.anre.reader.savePosition
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import android.os.Looper
import java.time.Duration
import kotlin.test.assertTrue
import org.robolectric.Shadows.shadowOf

/** Общее для проверок экранов: открыть, дождаться текста, снять картинку (с -Pscreenshots). */
@RunWith(RobolectricTestRunner::class)
abstract class UiTest {
    /**
     * По умолчанию среда возобновляет эффекты в том потоке, где закончилась фоновая работа, и экран меняется не из главного потока.
     * На телефоне так не бывает, поэтому берём диспетчер, который возвращает всё в главный поток.
     */
    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @get:Rule val rule = createEmptyComposeRule(StandardTestDispatcher())
    protected val app = testApp

    /** FileProvider помнит папку приложения, а у каждого теста она своя. */
    @Before fun forgetFolders() {
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    @After fun finish() = app.finish()

    protected fun settings(change: (AppSettings) -> AppSettings) = runBlocking<Unit> { app.settings.updateData { change(it) } }
    protected fun current(b: Book) = runBlocking { app.dao.book(b.id)!! }
    protected fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    protected fun await(text: String) = rule.waitUntil(10_000) { shown(text) }

    /** Прокручивает панель внизу экрана, пока строка не станет видна целиком. */
    protected fun reveal(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        repeat(60) {
            val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().size.height
            val at = rule.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()?.let { it.positionInRoot.y + it.size.height }
            if (at != null && at < root * 0.95f) return rule.onAllNodesWithText(text).onFirst()
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(width * 0.5f, height * 0.9f), Offset(width * 0.5f, height * 0.65f), 200) }
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
        }
        throw AssertionError("не нашли «$text»")
    }

    /** Прокручивает экран пальцем, пока не появится текст. */
    protected fun seek(text: String) {
        repeat(40) {
            if (shown(text)) return
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(width * 0.5f, height * 0.7f), Offset(width * 0.5f, height * 0.35f), 300) }
            // Пока список едет по инерции, касание только останавливает его и до кнопки не доходит.
            rule.mainClock.advanceTimeBy(2000)
            rule.waitForIdle()
        }
        throw AssertionError("не нашли «$text»")
    }

    /** Ждёт и экран, и отложенную работу: часы главного потока в проверке сами не идут. */
    protected fun eventually(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!done()) {
            assertTrue(System.currentTimeMillis() < until, "не дождались: $what")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            rule.mainClock.advanceTimeBy(100)
            Thread.sleep(20)
        }
        rule.waitForIdle()
    }

    protected fun awaitButton(label: String) = rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }

    protected fun shot(name: String) {
        val dir = System.getProperty("anre.screenshots").orEmpty().ifEmpty { return }
        File(dir).mkdirs()
        val bitmap = picture()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** То, что сейчас на экране. */
    protected fun picture(): Bitmap {
        rule.waitForIdle()
        // Панели и диалоги живут в отдельных окнах: рисуем все окна по порядку.
        val views = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }.distinct()
        return rule.runOnUiThread<Bitmap> {
            val bitmap = Bitmap.createBitmap(views[0].width, views[0].height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            for (v in views) {
                val at = IntArray(2).also(v::getLocationOnScreen)
                canvas.withTranslation(at[0].toFloat(), at[1].toFloat()) { v.draw(this) }
            }
            bitmap
        }
    }

    protected fun shelf(): Book = runBlocking {
        val b = importBook()
        importBook(fb2("Лёд и пламя костра", "Лесная", 3), "2.fb2")
        importBook(fb2("Город под дождём", "Вольская", 2), "3.fb2").let { app.library.setStatus(it.id, BookStatus.PLANNED) }
        importBook(fb2("Письма с мыса", chapters = 2), "4.fb2").let { app.library.setStatus(it.id, BookStatus.FINISHED) }
        val now = System.currentTimeMillis()
        app.dao.insertSessions((0..20).map { Session("s$it", b.id, now - TimeUnit.DAYS.toMillis(it.toLong()), (10 + it * 7 % 40) * 60_000L, 1500 + it * 90) })
        app.savePosition(b, 2, 6, 0, app.files.chapter(app.files.content(b.id), 2))
        current(b)
    }
}
