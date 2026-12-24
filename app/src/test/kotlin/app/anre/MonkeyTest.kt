package app.anre

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Нажимает всё подряд в случайном порядке: приложение не должно вылетать, а книги — пропадать без спроса. */
class MonkeyTest : UiTest() {
    private fun run(seed: Int, steps: Int, reading: Boolean, start: () -> ActivityScenario<MainActivity>) {
        // С готовой папкой переключатель обновлений не открывает диалог с полем ввода.
        settings { it.copy(updateFolder = "https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrStUv") }
        // Экран, который не успокоился за десять секунд, — это ошибка; ждать минуту незачем.
        Class.forName("androidx.test.espresso.IdlingPolicies").getMethod("setMasterPolicyTimeout", Long::class.java, TimeUnit::class.java).invoke(null, 10L, TimeUnit.SECONDS)
        val random = Random(seed)
        val log = ArrayDeque<String>()
        val seen = HashSet<String>()
        var scenario = start()
        var failure: Throwable? = null
        try {
            repeat(steps) { step ->
                if (scenario.state == Lifecycle.State.DESTROYED) scenario = start()
                rule.waitForIdle()
                val roots = rule.onAllNodes(isRoot()).fetchSemanticsNodes()
                if (roots.isEmpty()) return@repeat
                fun all(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().filter { it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0 }
                val buttons = all(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).filter { name(it).none { n -> n in DIALOGS || DELETES.any { d -> d in n } } }
                val dice = random.nextInt(100)
                when {
                    // Касаемся только самой страницы: над ней нет ни панелей, ни диалогов.
                    dice < 25 && reading && roots.size == 1 && shown("Абзац") -> {
                        val at = listOf(0.5f, 0.5f, 0.9f, 0.1f)[random.nextInt(4)]
                        val long = random.nextInt(5) == 0
                        log += "$step коснуться $at${if (long) " и держать" else ""}"
                        rule.onAllNodes(isRoot())[roots.lastIndex].performTouchInput { val c = Offset(width * at, height * 0.45f); if (long) longClick(c) else { down(c); up() } }
                        rule.mainClock.advanceTimeBy(600)
                    }
                    dice < 70 && buttons.isNotEmpty() -> {
                        val b = buttons[random.nextInt(buttons.size)]
                        log += "$step нажать ${name(b)}"
                        rule.runOnUiThread { b.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() }
                    }
                    dice < 78 -> all(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText)).firstOrNull()?.let { t ->
                        val text = listOf("", "а", "маяк", "«»%_*[", "7", "https://", "Ё".repeat(300))[random.nextInt(7)]
                        log += "$step ввести ${text.take(9)}"
                        rule.runOnUiThread { t.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(androidx.compose.ui.text.AnnotatedString(text)) }
                    }
                    dice < 88 -> {
                        val i = roots.lastIndex
                        val up = random.nextBoolean()
                        log += "$step провести ${if (up) "вверх" else "влево"}"
                        rule.onAllNodes(isRoot())[i].performTouchInput {
                            val c = Offset(width * 0.8f, height * 0.7f)
                            swipe(c, if (up) Offset(c.x, height * 0.2f) else Offset(width * 0.1f, c.y), 120)
                        }
                    }
                    dice < 97 -> { log += "$step назад"; back(roots.last()) }
                    else -> { log += "$step поворот"; if (scenario.state == Lifecycle.State.RESUMED) scenario.recreate() }
                }
                log.lastOrNull()?.let { seen += it.substringAfter(" ") }
                if (log.size > 25) log.removeFirst()
            }
            rule.waitForIdle()
        } catch (e: Throwable) {
            if (e.javaClass.simpleName != "AppNotIdleException" || !typingInDialog()) failure = AssertionError("Семя $seed:\n" + log.joinToString("\n"), e)
        }
        // После сбоя закрытие экрана может упасть ещё раз и заслонить настоящую причину.
        runCatching { scenario.close() }.onFailure { if (failure == null) failure = it }
        failure?.let { throw it }
        assertTrue(seen.size >= 10, "нажатий должно быть много и разных: $seen")
    }

    /** Поле ввода в отдельном окне: в Robolectric Compose после этого не успокаивается даже без кода приложения. */
    private fun typingInDialog(): Boolean {
        val windows = WindowInspector.getGlobalWindowViews()
        fun roots(v: View): List<ViewRootForTest> = if (v is ViewRootForTest) listOf(v) else (v as? ViewGroup)?.children?.toList().orEmpty().flatMap(::roots)
        return windows.size > 1 && windows.drop(1).flatMap(::roots).any { r -> r.semanticsOwner.getAllSemanticsNodes(false).any { SemanticsActions.SetText in it.config } }
    }

    /** Клавиша «Назад» верхнему окну: панель и диалог закрываются раньше самого экрана. */
    private fun back(root: SemanticsNode) = rule.runOnUiThread {
        val v = (root.root as ViewRootForTest).view.rootView
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) v.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_BACK))
    }

    private fun name(n: SemanticsNode): List<String> =
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.children.flatMap(::name)

    private fun sections(seed: Int) {
        shelf()
        val books = runBlocking { app.dao.allBooks().size }
        run(seed, 160, false) { ActivityScenario.launch(MainActivity::class.java) }
        assertEquals(books, runBlocking { app.dao.allBooks().size })
    }

    private fun reading(seed: Int) {
        val b = shelf()
        run(seed, 160, true) { ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).also { rule.waitUntil(10_000) { shown("Абзац") || shown("Глава") } } }
        app.files.chapter(app.files.content(b.id), 0)
    }

    @Test fun sections1() = sections(1)
    @Test fun sections2() = sections(2)
    @Test @Config(qualifiers = "ru-w1100dp-h700dp-land-mdpi") fun sectionsOnTablet() = sections(3)
    @Test fun reading1() = reading(11)
    @Test fun reading2() = reading(12)
    @Test @Config(qualifiers = "ru-w320dp-h480dp-hdpi") fun readingOnSmallScreen() = reading(13)

    private companion object {
        val DELETES = listOf("Удалить", "Восстановить", "Объединить")
        /** Эти кнопки открывают диалог с полем ввода или запускают непрерывное движение: на них маршрут закончился бы раньше времени. */
        val DIALOGS = setOf(
            "Добавить каталог", "Добавить", "Обновлять автоматически", "Комментарий", "Изменить", "По ссылке", "Новая полка", "Своя тема", "Вставить список", "Замечание",
            "Заменить везде", "Автопрокрутка", "Сохранить текущий", "Выделить 1", "Выделить 2", "Выделить 3", "Выделить 4", "Выделить 5", "Папка с Google Диска или Dropbox", "Обновить", "Брать обновления из папки на Google Диске",
            "Своё слово или фраза", "В ритме чтения",
        )
    }
}
