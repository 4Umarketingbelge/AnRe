package app.anre.core

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TasteTest {
    private fun t(id: String, author: String = "", fandom: String = "", pairing: String = "", tags: String = "", genre: String = "") = Traits(id, "Книга $id", author, fandom, pairing, "", tags, genre)
    private val filler = (1..40).map { t("f$it", "Автор $it", "Фандом ${it % 7}", tags = "Романтика", genre = "роман") }

    @Test fun samePairingWinsAndOrderOfNamesDoesNotMatter() {
        val read = listOf(t("r", "Рунина", "Шерлок", "Шерлок/Джон", "Ангст") to 1.5)
        val s = Taste.suggest(read, filler + t("tag", tags = "ангст") + t("pair", fandom = "Шерлок", pairing = "Джон / Шерлок"), 5)
        assertEquals("pair", s.first().id)
        assertEquals(TasteField.PAIRING to "Книга r", s.first().field to s.first().because)
        assertEquals(setOf("pair", "tag"), s.map { it.id }.toSet())
    }

    @Test fun dislikedPullsDown() {
        val read = listOf(t("good", tags = "Детектив") to 1.0, t("bad", tags = "Стёкла") to -1.0, t("bad2", tags = "Стекла") to -1.0)
        val s = Taste.suggest(read, filler + t("a", tags = "Детектив") + t("b", tags = "Детектив, Стёкла"), 5)
        assertEquals(listOf("a"), s.map { it.id })
    }

    @Test fun reasonsAreMixed() {
        val read = listOf(t("r", "Рунина", tags = "Море") to 2.0)
        val s = Taste.suggest(read, (1..10).map { t("a$it", "Рунина") } + (1..10).map { t("m$it", tags = "Море") }, 6)
        assertEquals(3, s.count { it.field == TasteField.AUTHOR })
        assertEquals(3, s.count { it.field == TasteField.TAG })
    }

    @Test fun nothingToSayWithoutRatings() {
        assertTrue(Taste.suggest(emptyList(), filler, 5).isEmpty())
        assertTrue(Taste.suggest(listOf(t("x", tags = "Романтика") to -1.0), filler, 5).isEmpty())
        assertTrue(Taste.suggest(listOf(t("x", tags = "Романтика") to 1.0), emptyList(), 5).isEmpty())
    }
}
