package app.anre

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import app.anre.core.Ambience
import app.anre.core.Anchor
import app.anre.data.*
import app.anre.reader.PairModel
import app.anre.reader.link
import app.anre.reader.savePosition
import app.anre.tts.SoundService
import app.anre.work.ContinueWidget
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** Два языка рядом, звуки для чтения и цитата в виджете. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class PairTest : UiTest() {
    /** «Перевод»: абзацы те же по длине, но помечены; один абзац разбит надвое, одного нет. */
    private fun books(chapters: Int = 6): Pair<Book, Book> {
        val a = importBook(fb2(chapters = chapters))
        val b = importBook(fb2("The Light", "Runina", chapters) { c, p, s -> if (c == 2 && p == 9) null else s.replace("Абзац", "Paragraph") }.replace("<lang>ru", "<lang>en"), "en.fb2")
        importBook(fb2("Чужая книга", "Орлов", 2), "z.fb2")
        return a to b
    }
    private fun prefs(b: Book) = BookPrefs.decode(current(b).prefs)

    @Test fun paragraphsMeetTheirTranslation() = runBlocking<Unit> {
        val (a, b) = books()
        link(app, a.id, b.id)
        assertEquals(b.id to a.id, prefs(a).pair to prefs(b).pair)
        val m = PairModel(app, current(a), current(b), prefs(a))
        var pairs = 0
        for (s in m.segments.indices) for (r in m.rows(s)) {
            val l = r.left.joinToString { it.text }
            val x = Regex("""Абзац (\d+\.\d+)\.""").find(l)?.groupValues?.get(1) ?: continue
            if (r.right.any { "Paragraph $x." in it.text }) pairs++
        }
        // Пропущенный абзац не сбивает соседей.
        assertTrue(pairs >= 6 * 25 - 4, "$pairs")
        assertEquals(Anchor(3, 5), m.mirrored(Anchor(3, 5)))
        link(app, a.id, null)
        assertEquals("" to "", prefs(a).pair to prefs(b).pair)
    }

    @Test fun readsSideBySideAndRemembersThePlace() {
        val (a, b) = books()
        runBlocking { app.savePosition(a, 1, 3, 0, app.files.chapter(app.files.content(a.id), 1)) }
        fun menu(item: String) { rule.onNodeWithContentDescription("Ещё").performClick(); await(item); rule.onNodeWithText(item).performScrollTo().performClick() }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, a.id)).use {
            await("Абзац 2.3."); rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(center) }
            awaitButton("Ещё"); menu("Два языка рядом")
            await("Какая книга — перевод?"); await("The Light"); shot("80-pair-pick")
            // Книга на другом языке предлагается первой.
            val y = { t: String -> rule.onAllNodesWithText(t).fetchSemanticsNodes().first().positionInRoot.y }
            assertTrue(y("The Light") < y("Чужая книга"))
            rule.onNodeWithText("The Light").performClick()
            await("Paragraph 2.3."); await("Абзац 2.3."); shot("81-pair")
            // Листаем вперёд через границу глав и назад к самому началу: главы подгружаются с обеих сторон.
            fun fling(up: Boolean) { rule.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(width * 0.5f, height * if (up) 0.8f else 0.3f), Offset(width * 0.5f, height * if (up) 0.3f else 0.8f), 200) }; rule.waitForIdle() }
            var n = 0
            while (!shown("Paragraph 3.4.")) { fling(true); assertTrue(n++ < 80) }
            eventually("место сохранено") { current(a).chapter in 1..2 && current(a).let { it.chapter == 2 || it.block > 10 } }
            n = 0
            while (!shown("Абзац 1.1.")) { fling(false); assertTrue(n++ < 160) }
            shot("82-pair-start")
            eventually("место в начале") { current(a).chapter == 0 }
            // Перевод можно спрятать и открыть касанием.
            menu("Прятать перевод до касания"); rule.waitUntil(10_000) { !shown("Paragraph 1.2.") }
            rule.onNode(hasText("Абзац 1.2.", substring = true)).performClick(); await("Paragraph 1.2."); shot("83-pair-hidden")
            menu("Показывать перевод сразу"); await("Paragraph 1.3.")
            // Меняем языки местами: место то же.
            rule.onNodeWithContentDescription("Поменять языки местами").performClick()
            eventually("поменялись") { fun y(t: String) = rule.onAllNodesWithText(t).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
                val (en, ru) = y("The Light") to y("Свет маяка"); en != null && ru != null && en < ru }
            await("Paragraph 1.2.")
            rule.onNodeWithContentDescription("Назад").performClick()
            await("Абзац 1.")
        }
    }

    @Test fun wrongChapterIsCorrectedByHand() {
        val (a, b) = books(4)
        runBlocking { link(app, a.id, b.id) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, a.id)).use {
            await("Абзац 1.1."); rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(center) }
            awaitButton("Ещё"); rule.onNodeWithContentDescription("Ещё").performClick(); await("Два языка рядом"); rule.onNodeWithText("Два языка рядом").performClick()
            await("Paragraph 1.1.")
            rule.onNodeWithContentDescription("Ещё").performClick(); await("Перевод не совпадает"); rule.onNodeWithText("Перевод не совпадает").performClick()
            await("Какая глава соответствует"); shot("84-pair-fix")
            rule.onAllNodesWithText("Глава 2").onLast().performClick()
            await("Paragraph 2.1."); await("Абзац 1.1.")
            assertEquals(mapOf(0 to 1), prefs(a).pairPoints)
        }
    }

    @Test @Config(qualifiers = "ru-w1000dp-h700dp-land-xhdpi") fun columnsOnATablet() {
        val (a, b) = books(2)
        runBlocking { link(app, a.id, b.id) }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, a.id)).use {
            await("Абзац 1.1."); rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(center) }
            awaitButton("Ещё"); rule.onNodeWithContentDescription("Ещё").performClick(); await("Два языка рядом"); rule.onNodeWithText("Два языка рядом").performClick()
            await("Paragraph 1.1."); shot("85-pair-wide")
            fun at(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().first().positionInRoot
            assertTrue(at("Paragraph 1.1.").x > at("Абзац 1.1.").x + 300 && kotlin.math.abs(at("Paragraph 1.1.").y - at("Абзац 1.1.").y) < 5)
        }
    }

    @Test fun soundsPlayUntilTheTimer() {
        val a = importBook()
        lateinit var service: org.robolectric.android.controller.ServiceController<SoundService>
        fun deliver() { while (true) { val i = shadowOf(app).nextStartedService ?: break; if (i.component?.className == SoundService::class.java.name) service.get().onStartCommand(i, 0, 1) } }
        service = Robolectric.buildService(SoundService::class.java).create()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, a.id)).use {
            await("Абзац 1.1."); rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(center) }
            awaitButton("Ещё"); rule.onNodeWithContentDescription("Ещё").performClick(); await("Звуки для чтения"); rule.onNodeWithText("Звуки для чтения").performClick()
            await("Камин"); rule.onNodeWithText("Камин").performClick(); deliver()
            await("Таймер сна"); assertEquals(Ambience.FIRE, SoundService.state.value!!.sound); shot("86-sounds")
            rule.onNodeWithText("30 мин").performScrollTo().performClick()
            assertNotNull(SoundService.state.value!!.sleepAt); await("29:5")
            rule.onNodeWithText("Лес").performScrollTo().performClick(); deliver()
            assertEquals(Ambience.FOREST, SoundService.state.value!!.sound); assertNotNull(SoundService.state.value!!.sleepAt)
        }
        val wake = ShadowPowerManager.getLatestWakeLock()
        assertTrue(wake.isHeld)
        service.destroy(); assertNull(SoundService.state.value)
        assertTrue(!wake.isHeld, "после смены звука и остановки телефон снова может уснуть")
    }

    @Test fun quoteInTheWidget() = runBlocking<Unit> {
        val a = importBook()
        app.dao.save(Note("h", a.id, NoteKind.HIGHLIGHT, 1, 2, 7, 0, 30, "Снег шёл весь вечер", "", 1000))
        app.savePosition(a, 1, 0, 0, null)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(ContinueWidget::class.java, R.layout.widget_continue)
        fun height(h: Int) { manager.updateAppWidgetOptions(id, Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h) }); runBlocking { ContinueWidget.refresh(app) } }
        fun quote() = shadowOf(manager).getViewFor(id).findViewById<TextView>(R.id.widget_quote)
        height(60); assertEquals(View.GONE, quote().visibility)
        height(180); assertEquals(View.VISIBLE to "«Снег шёл весь вечер»", quote().visibility to quote().text.toString())
        // Под замком чужие глаза цитату не увидят.
        app.settings.updateData { it.copy(lock = true) }
        height(180); assertEquals(View.GONE, quote().visibility)
        app.settings.updateData { it.copy(lock = false) }
    }
}
