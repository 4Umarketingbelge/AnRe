package app.anre.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FandomTest {
    private fun chapter(vararg p: String) = Chapter("1", 0, p.map { Block(BlockType.TEXT, it) })
    private fun detect(annotation: String = "", title: String = "Тень", vararg p: String) = FanDetector.detect(BookMeta(title, annotation = annotation), listOf(chapter(*p)))

    @Test fun readsFicbookHeader() {
        val i = detect("Фэндом: Роулинг Джоан «Гарри Поттер», Шерлок (BBC) (кроссовер)\nПэйринг и персонажи: Гарри Поттер/Драко Малфой, Гермиона Грейнджер\nРейтинг: NC-17\nРазмер: Макси, 320 страниц\nСтатус: в процессе\nМетки: AU, Ангст, Хороший Драко\nОписание: Всё началось: с письма.")
        assertEquals(FanInfo("Гарри Поттер, Шерлок", "Гарри Поттер/Драко Малфой", "Гермиона Грейнджер", "NC-17", "AU, Ангст, Хороший Драко", Completion.WIP), i)
    }

    @Test fun readsHeaderWrittenInOneLine() {
        val i = detect("Автор: Кто-то Фандом: Наруто Пейринг: Какаши/Ирука Рейтинг: R Статус: завершён Описание: нет")
        assertEquals(listOf("Наруто", "Какаши/Ирука", "R", "DONE"), listOf(i.fandom, i.pairing, i.ageRating, i.completion?.name))
    }

    @Test fun readsAo3PrefaceWithValuesOnNextLine() {
        val i = detect(
            "", "Light", "Posted originally on the Archive of Our Own at http://archiveofourown.org/works/123456.", "Rating:", "Teen And Up Audiences", "Archive Warning:", "No Archive Warnings Apply",
            "Category:", "M/M", "Fandoms:", "Harry Potter - J. K. Rowling, The Goblin Emperor - Katherine Addison", "Relationship:", "Remus Lupin/Sirius Black", "Characters:", "Remus Lupin, Sirius Black",
            "Additional Tags:", "Fluff, Slow Burn", "Stats:", "Published: 2020-01-02 Words: 5000 Chapters: 3/?",
        )
        assertEquals(FanInfo("Гарри Поттер, The Goblin Emperor", "Remus Lupin/Sirius Black", "Remus Lupin, Sirius Black", "T", "Fluff, Slow Burn", Completion.WIP, "https://archiveofourown.org/works/123456"), i)
    }

    @Test fun recognisesWorldByNamesInText() {
        val p = List(6) { "Гермиона закрыла книгу и посмотрела на Малфоя. В Хогвартсе давно спали, только Снейп ходил по коридору." }.toTypedArray()
        assertEquals("Гарри Поттер", detect("", "Тень", *p).fandom)
        val e = List(6) { "Geralt sighed. Yennefer smiled at Ciri, and Jaskier kept singing." }.toTypedArray()
        assertEquals("Ведьмак", detect("", "Snow", *e).fandom)
    }

    @Test fun ordinaryBookGetsNoFandom() {
        val p = List(20) { "Артур шёл по улице. Клара ждала его у метро, а Эдвард и Антон спорили о Канте. «Рейтинг у газеты низкий», — сказал Роберт." }.toTypedArray()
        assertEquals("", detect("Роман о сумерках большого города: любовь, долг и зима.", "Долгая зима", *p).fandom)
        assertEquals("", FanDetector.byTitle("Сумерки богов", "Метро", "Мерлин и королева"))
        assertEquals("Гарри Поттер", FanDetector.byTitle("", "Гарри Поттер и методы рационального мышления"))
    }

    @Test fun commonNamesAreNotEnough() {
        for (t in listOf(
            "Вечером Антон, Арсений и Попов ехали домой, а Позов молчал.", "Тогда в Казань пришла Зима. Старый Валера надел Пальто, а Суворов завёл Турбо.",
            "Там была Зона, и Стрелок отдал Долг, а Меченый нашёл Артефакт.", "Потом Елена позвонила, и Клаус ответил, что Деймон спит.",
            "Пустошь. Убежище. Крышки. Рейдер. Анклав. Зима. Долг.", "Then Dean met Sam and Bobby near the lake, and Crowley laughed.",
        )) assertEquals("", detect("", "Повесть", *List(30) { t }.toTypedArray()).fandom, t)
        // Те же имена вместе с узнаваемыми — уже вселенная.
        assertEquals("Сверхъестественное", detect("", "Дорога", *List(30) { "Утром Дин и Сэм нашли Кастиэля, а Винчестер-старший молчал. Рядом стоял Винчестер." }.toTypedArray()).fandom)
    }

    @Test fun oddInputDoesNotBreakDetector() {
        val r = kotlin.random.Random(3)
        val alphabet = "Фандом: рейтинг:Статус:/,;«»()\n \t:Chapters:1/?AБв"
        repeat(3000) { detect(String(CharArray(r.nextInt(120)) { alphabet[r.nextInt(alphabet.length)] })) }
        assertEquals(FanInfo(), FanDetector.detect(BookMeta(), emptyList()))
        assertEquals("", detect("Фандом:").fandom)
    }

    @Test fun turnsWorkPageIntoFile() {
        assertEquals("https://archiveofourown.org/downloads/77/work.html", FicLinks.direct("https://archiveofourown.org/works/77/chapters/99?view_adult=true"))
        assertEquals("https://example.com/?u=https://archiveofourown.org/works/77", FicLinks.direct("https://example.com/?u=https://archiveofourown.org/works/77"))
    }

    @Test fun castStopsAtReadingPlace() {
        val blocks = List(8) { Block(BlockType.TEXT, "Утром Марта пошла к причалу. Навстречу шёл Игнат. Дорога была пуста, и дорога вела к морю.") } + Block(BlockType.TEXT, "Здесь появился Виктор, и Виктор молчал, и Виктор ушёл.")
        val cast = CastBuilder().apply { add(0, blocks, until = 7) }.result()
        assertEquals(setOf("Марта", "Игнат"), cast.map { it.name }.toSet())
        assertEquals(Anchor(0, 0, 6), cast.first { it.name == "Марта" }.first)
        assertTrue(CastBuilder().apply { add(0, blocks) }.result().any { it.name == "Виктор" })
    }
}
