package app.anre.core

import org.junit.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DialogueTest {
    /** Реплики — в квадратных скобках, слова автора — как есть. */
    private fun show(t: String) = Dialogue.parts(t).joinToString("") { val s = t.substring(it.start, it.end); if (it.speech) "[$s]" else s }

    @Test fun russianDialogue() {
        for (s in listOf(
            "[— Привет.]",
            "[— Привет, — ]сказал Рон.",
            "[— Привет! — ]Он обернулся. — [Ты пришёл?]".replace(". — [", ". — ["),
            "[— Я думаю, — ]сказал он, — [что пора.]",
            "[— Москва — большой город, — ]заметила она.",
            "[— Мой друг, — ]говорил он, — [всегда опаздывал.]",
            "Он вошёл в комнату — и замер.",
            "Он сказал: [«Пора».]".replace("».]", "»]."),
            "[«Пора»], — сказал он.",
            "[«Куда ты?»] — спросила Анна.",
            "Она читала «Войну и мир» весь вечер.",
            "Клуб «Маяк» закрыт.",
            "[“Come here,”] she said.",
            "[\"Where are you?\"] he asked, and [\"Who are you?\"]",
        )) assertEquals(s, show(s.replace("[", "").replace("]", "")))
    }

    @Test fun partsCoverEverything() {
        val r = Random(3)
        val bits = listOf("— ", " — ", ", — ", "«", "»", "\"", ". ", "Рон", "сказал", "! ", "…", " ", "“", "”", "„", "-", "\n", "а", ":")
        repeat(20_000) {
            val t = (0..r.nextInt(14)).joinToString("") { bits[r.nextInt(bits.size)] }
            val p = Dialogue.parts(t)
            if (t.isBlank()) { assertTrue(p.isEmpty()); return@repeat }
            assertEquals(0, p.first().start, t)
            assertEquals(t.length, p.last().end, t)
            for ((a, b) in p.zipWithNext()) assertEquals(a.end, b.start, t)
            assertTrue(p.all { it.end > it.start }, t)
            Dialogue.author(t)
        }
    }

    @Test fun whoSpeaks() {
        assertEquals("Рон" to Gender.MALE, Dialogue.author("сказал Рон."))
        assertEquals("Гермиона" to Gender.FEMALE, Dialogue.author("Гермиона вздохнула и отвернулась."))
        assertEquals("" to Gender.FEMALE, Dialogue.author("прошептала она."))
        assertEquals("Анна" to Gender.FEMALE, Dialogue.author("тихо ответила ему Анна."))
        assertEquals("Holmes" to Gender.UNKNOWN, Dialogue.author("said Holmes."))
        assertEquals("" to Gender.MALE, Dialogue.author("he said."))
        assertEquals(null, Dialogue.author("За окном шёл снег."))
    }

    @Test fun speakersAlternate() {
        val scene = Dialogue.scene(listOf(
            "— Где ты был? — спросила Анна.", "— На маяке, — ответил Виктор.", "— Опять?", "— Опять.", "— Я ждала, — сказала она.", "Снег шёл весь вечер.", "— Прости, — попросил Виктор Анну.",
        ))
        assertEquals(listOf("Анна", "Виктор", "Анна", "Виктор", "Анна", null, "Виктор"), scene.map { p -> p.firstOrNull { it.speech }?.speaker })
        assertEquals(Gender.FEMALE, scene[2].first().gender)
    }

    private fun b(vararg t: String) = t.map { Block(BlockType.TEXT, it) }
    private fun kinds(blocks: List<Block>, phrases: List<String> = emptyList()) = Dialogue.kinds(blocks, TextKind.entries.toSet(), phrases).map { l -> l.map { it.kind } }

    @Test fun lettersAndChats() {
        val k = kinds(b("Она развернула лист.", "Дорогая Анна!", "Пишу тебе с маяка.", "Здесь снова шторм.", "Твой Виктор", "P.S. Жди весны.", "Она сложила лист.",
            "[12:01] Рон: ты где", "[12:02] Гарри: в библиотеке", "[12:02] Рон: иди сюда", "Гарри выключил телефон."))
        assertEquals(listOf(null, TextKind.LETTER, TextKind.LETTER, TextKind.LETTER, TextKind.LETTER, TextKind.LETTER, null, TextKind.CHAT, TextKind.CHAT, TextKind.CHAT, null), k.map { it.firstOrNull() })
        assertEquals(listOf(null, null), kinds(b("Дорогая Анна!", "Больше ничего там не было написано.")).map { it.firstOrNull() }, "без прощания это не письмо")
        assertEquals(listOf(null, null, null), kinds(b("Вывод: пора идти.", "Итог: мы опоздали.", "Совет: берите зонт.")).map { it.firstOrNull() }, "двоеточие само по себе не переписка")
        assertEquals(TextKind.LETTER, kinds(listOf(Block(BlockType.QUOTE, "Приезжай."))).single().single())
    }

    @Test fun thoughtsAndPhrases() {
        assertEquals(listOf(TextKind.THOUGHT), kinds(b("«Пора домой», — подумал он.")).single())
        assertEquals(listOf(TextKind.SPEECH), kinds(b("«Пора домой», — сказал он.")).single())
        val t = "Он остановился. Только бы успеть до ночи. И побежал."
        assertEquals(listOf(TextKind.THOUGHT), kinds(listOf(Block(BlockType.TEXT, t, listOf(Mark(16, 41, MarkKind.ITALIC))))).single())
        assertEquals(emptyList(), kinds(listOf(Block(BlockType.TEXT, t, listOf(Mark(0, 2, MarkKind.ITALIC))))).single())
        val own = Dialogue.kinds(b("Маяк погас. У маяка никого."), setOf(TextKind.PHRASE), listOf("", "маяк")).single()
        assertEquals(listOf(KindSpan(0, 4, TextKind.PHRASE, 1)), own)
    }

    @Test fun hardTextIsSlower() {
        val easy = "— Да. — Он встал. — Идём."
        val hard = "Необходимость противопоставления индивидуалистических устремлений общественным обязательствам представлялась исследователям самоочевидной, несмотря на недостаточность доказательств."
        assertTrue(Rhythm.weight(hard) > Rhythm.weight(easy) * 1.4f)
        val usual = "Снег шёл весь вечер, и дорога к маяку пропала из виду. Смотритель зажёг лампу и долго слушал, как ветер перебирает доски причала."
        assertTrue(Rhythm.weight(usual) in 0.9f..1.15f, "обычная проза идёт с обычной скоростью: ${Rhythm.weight(usual)}")
        assertTrue(Rhythm.millis(usual, 400f) < Rhythm.millis(usual, 200f))
        assertEquals(0, Rhythm.millis("***", 200f))
    }

    @Test fun eveningComesSmoothly() {
        fun at(h: Int, m: Int = 0) = Evening.level(h * 60 + m, 21 * 60, 7 * 60)
        assertEquals(listOf(0f, 0f, 0.5f, 1f, 1f, 1f, 0f), listOf(at(12), at(20), at(21), at(22), at(0), at(6), at(7)))
        assertEquals(0.5f, at(6, 45))
        for (from in 0 until 1440 step 15) for (until in 0 until 1440 step 15) {
            val l = (0..1440).map { Evening.level(it % 1440, from, until) }
            assertTrue(l.all { it in 0f..1f } && l.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.5f || from == until }, "$from $until")
        }
    }
}
