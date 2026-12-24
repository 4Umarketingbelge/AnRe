package app.anre

import app.anre.data.Note
import app.anre.data.NoteKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Автоматическая копия: появляется сама, не копит лишнего и не губит прежние копии. */
@RunWith(RobolectricTestRunner::class)
class AutoBackupTest {
    private val app = testApp
    private val root = File(app.cacheDir, "copies").apply { mkdirs() }

    @Before fun start() = runBlocking<Unit> {
        FolderProvider.start(root)
        app.settings.updateData { it.copy(backupFolder = FolderProvider.tree.toString(), backupKeep = 3) }
    }
    @After fun finish() = app.finish()

    private fun state() = runBlocking { app.settings.data.first() }
    private fun names() = root.list()!!.sorted()
    private fun old(day: Int) = File(root, "AnRe-auto-2026-01-%02d-120000.zip".format(day)).apply { writeText("копия $day") }

    @Test fun copyIsWrittenAndCanBeRestored() = runBlocking<Unit> {
        val b = importBook()
        app.dao.save(Note("n", b.id, NoteKind.HIGHLIGHT, 1, 1, 3, 0, 5, "Абзац", "мысль", 1))
        assertTrue(app.backup.auto())
        val copy = File(root, names().single())
        assertTrue(state().backupAt > 0)
        assertEquals("", state().backupDraft)
        app.dao.deleteNote("n")
        copy.inputStream().use { app.backup.restore(it, withSettings = true) }
        assertEquals("мысль", app.dao.allNotes().single().comment)
        assertEquals(FolderProvider.tree.toString(), state().backupFolder, "папка для копий принадлежит устройству")
    }

    @Test fun onlyLastCopiesAreKeptAndForeignFilesAreNotTouched() = runBlocking<Unit> {
        File(root, "Мои документы.zip").writeText("чужое")
        File(root, "AnRe-full-2026-01-01.zip").writeText("ручная копия")
        (1..5).forEach(::old)
        assertTrue(app.backup.auto())
        val auto = names().filter { it.startsWith("AnRe-auto-") }
        assertEquals(3, auto.size)
        assertEquals(listOf("AnRe-auto-2026-01-04-120000.zip", "AnRe-auto-2026-01-05-120000.zip"), auto.take(2))
        assertTrue("Мои документы.zip" in names() && "AnRe-full-2026-01-01.zip" in names())
    }

    /** Кончилось место: новой копии нет, а прежние на месте. */
    @Test fun failureKeepsOldCopies() = runBlocking<Unit> {
        importBook()
        val before = (1..5).map { old(it).name }
        FolderProvider.full = true
        assertFalse(app.backup.auto())
        assertEquals(before, names())
        assertTrue(state().backupFailed)
        FolderProvider.full = false
        assertTrue(app.backup.auto())
        assertFalse(state().backupFailed)
    }

    /** Папку удалили или отозвали доступ. */
    @Test fun missingFolderIsReported() = runBlocking<Unit> {
        FolderProvider.broken = setOf("root")
        assertFalse(app.backup.auto())
        assertTrue(state().backupFailed)
    }

    /** Систему выключили посреди записи: обрывок убирается при следующей копии. */
    @Test fun abandonedDraftIsRemoved() = runBlocking<Unit> {
        val draft = old(9)
        app.settings.updateData { it.copy(backupDraft = android.provider.DocumentsContract.buildDocumentUriUsingTree(FolderProvider.tree, "root/" + draft.name).toString()) }
        assertTrue(app.backup.auto())
        assertFalse(draft.exists())
        assertEquals(1, names().size)
    }
}
