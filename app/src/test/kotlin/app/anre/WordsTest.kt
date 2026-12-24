package app.anre

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import app.anre.core.BookException
import app.anre.core.dictionaryKey
import app.anre.data.NoteKind
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Словарь без сети: слово прямо в книге, свои словари, личный список. */
class WordsTest : UiTest() {
    @Test fun builtInDictionariesWork() = runBlocking<Unit> {
        val list = app.dictionaries.list()
        assertEquals(if (BuildConfig.PLAY) listOf("ru") else listOf("ru", "en-ru"), list.map { it.id })
        assertTrue(list.all { it.about.contains("Лицензия") })
        assertTrue(app.dictionaries.find("маяка").first().second.any { dictionaryKey(it.word) == "маяк" })
        if (!BuildConfig.PLAY) assertTrue(app.dictionaries.find("lighthouses").first().second.any { it.word == "lighthouse" })
        assertEquals(emptyList(), app.dictionaries.find("маяка", setOf("ru")))
    }

    @Test fun ownDictionaryComesFirstAndCanBeRemoved() = runBlocking<Unit> {
        val zip = File(app.cacheDir, "мой.zip")
        ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(ZipEntry("dir/мой.dsl")); z.write("#NAME \"Наш\"\nмаяк\n\t[trn]свой огонь[/trn]\n".toByteArray()) }
        assertEquals("Наш", app.dictionaries.import(listOf(zip.toUri())))
        assertEquals("свой огонь", app.dictionaries.find("маяки").first().second.first().text)
        val id = app.dictionaries.list().first { !it.builtIn }.id
        app.dictionaries.delete(id)
        app.dictionaries.delete("ru")
        assertEquals(if (BuildConfig.PLAY) 1 else 2, app.dictionaries.list().size)
        val bad = File(app.cacheDir, "bad.zip").apply { writeText("не архив") }
        assertFailsWith<BookException> { app.dictionaries.import(listOf(bad.toUri())) }
        assertFailsWith<BookException> { app.dictionaries.import(listOf(file("картинка.jpg", "x").toUri())) }
        assertTrue(app.cacheDir.list()!!.none { it.startsWith("dictionary-") }, "за собой прибрано")
    }

    @Test fun holdWordAndSaveIt() {
        val b = importBook(fb2("Маяк", chapters = 1, paragraphs = 3) { _, _, _ -> "Благоговение ".repeat(60) })
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Благоговение")
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { longClick(Offset(width * 0.5f, height * 0.4f)) }
            await("Запомнить")
            await("благогове́ние — ")
            shot("64-word")
            rule.onNodeWithText("Запомнить").performClick()
            eventually("слово в списке") { runBlocking { app.dao.allNotes() }.any { n -> n.kind == NoteKind.WORD && n.comment.startsWith("благогове́ние") } }
        }
    }
}
