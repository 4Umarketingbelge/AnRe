package app.anre.core

/** Что удалось узнать о фанфике. Пустая строка — не нашли. */
data class FanInfo(
    val fandom: String = "", val pairing: String = "", val characters: String = "", val ageRating: String = "", val tags: String = "",
    val completion: Completion? = null, val source: String = "",
)

enum class Completion { DONE, WIP, FROZEN }

/** Место, где фанфик лежит в сети, и прямая ссылка на его файл. */
object FicLinks {
    private val AO3 = Regex("""https?://(?:www\.)?archiveofourown\.org/(?:collections/[\w-]+/)?works/(\d+)""", RegexOption.IGNORE_CASE)

    /** Адрес произведения, упомянутый в самой книге. */
    fun find(text: String): String? = AO3.find(text)?.let { "https://archiveofourown.org/works/" + it.groupValues[1] }

    /**
     * Страница произведения → файл, который сайт сам предлагает скачать. Остальные ссылки не меняются.
     * С ноября 2026 года AO3 отдаёт только HTML; книга, взятая раньше в EPUB, сверяется с EPUB, чтобы разница форматов не выглядела правкой текста.
     */
    fun direct(url: String, type: String = "html"): String = AO3.find(url)?.takeIf { it.range.first == 0 }?.let { "https://archiveofourown.org/downloads/${it.groupValues[1]}/work.$type" } ?: url
}

/**
 * Определяет фандом без сети. Сначала читает шапку, которую оставляют сайты с фанфиками («Фэндом: …», «Relationships: …»),
 * а если её нет — узнаёт вселенную по именам и названиям в тексте.
 */
object FanDetector {
    private class World(val name: String, val aliases: List<String>, val names: List<String>)

    private fun w(name: String, aliases: String, names: String) = World(name, (aliases.split('|') + name).map(::fold).distinct(), names.split(' '))

    /** Слова выбраны так, чтобы не встречаться в обычных книгах: распространённых имён вроде «Гарри» или «Джон» здесь нет. */
    private val WORLDS = listOf(
        w("Гарри Поттер", "harry potter|фантастические твари|fantastic beasts|мародёры|hogwarts", "Хогвартс Гермиона Дамблдор Малфой Снейп Снегг Волдеморт Волан-де-Морт Уизли Гриффиндор Слизерин Пуффендуй Хаффлпафф Когтевран Рейвенкло Поттер Азкабан Лестрейндж Квиддич Макгонагалл Hogwarts Hermione Dumbledore Malfoy Snape Voldemort Weasley Gryffindor Slytherin Hufflepuff Ravenclaw Potter Azkaban Quidditch McGonagall Lestrange"),
        w("Наруто", "naruto|боруто|boruto", "Наруто Саске Сакура Какаши Коноха Учиха Узумаки Хината Хокаге Шикамару Итачи Джирайя Цунаде Орочимару Шаринган Акацуки Гаара Хатаке Naruto Sasuke Kakashi Konoha Uchiha Uzumaki Hinata Hokage Shikamaru Itachi Jiraiya Tsunade Orochimaru Sharingan"),
        w("Мстители / Marvel", "marvel|марвел|мстители|avengers|железный человек|iron man|captain america|капитан америка|spider-man|человек-паук|thor|люди икс|x-men|дэдпул|deadpool", "Старк Мстители Роджерс Романофф Локи Танос Асгард Джарвис Мьёльнир Таноса Беннер Бартон Фьюри ЩИТ Паркер Баки Барнс Ванда Дэдпул Ксавье Росомаха Stark Avengers Rogers Romanoff Loki Thanos Asgard Jarvis Mjolnir Banner Barton Bucky Barnes Deadpool Xavier Wolverine"),
        w("DC", "dc comics|бэтмен|batman|супермен|superman|batfamily|teen titans|юные титаны", "Бэтмен Готэм Джокер Уэйн Супермен Криптон Метрополис Робин Грейсон Аркхэм Альфред Найтвинг Batman Gotham Joker Wayne Superman Krypton Metropolis Grayson Arkham Nightwing Damian"),
        w("Шерлок", "sherlock|шерлок|шерлок холмс|sherlock holmes", "Шерлок Холмс Ватсон Уотсон Мориарти Лестрейд Майкрофт Бейкер-стрит Sherlock Holmes Watson Moriarty Lestrade Mycroft"),
        w("Сверхъестественное", "supernatural|сверхъестественное", "Винчестер Кастиэль Дин Сэм Импала Кроули Бобби Левиафан Winchester Castiel Impala Crowley Dean Sam"),
        w("Властелин колец", "lord of the rings|властелин колец|хоббит|hobbit|сильмариллион|silmarillion|толкин|толкиен|tolkien|арда", "Фродо Гэндальф Арагорн Леголас Гимли Мордор Саурон Бильбо Торин Шир Ривенделл Гондор Рохан Трандуил Мелькор Маэдрос Феанор Frodo Gandalf Aragorn Legolas Gimli Mordor Sauron Bilbo Thorin Rivendell Gondor Rohan Thranduil"),
        w("Звёздные войны", "star wars|звёздные войны|звездные войны|мандалорец|mandalorian", "Джедай Ситх Скайуокер Вейдер Кеноби Падаван Асока Дарт Йода Татуин Корусант Мандалорец Энакин Оби-Ван Палпатин Jedi Sith Skywalker Vader Kenobi Padawan Ahsoka Yoda Tatooine Coruscant Mandalorian Anakin Palpatine"),
        w("Игра престолов", "game of thrones|игра престолов|песнь льда и огня|a song of ice and fire|дом дракона|house of the dragon", "Вестерос Ланнистер Таргариен Старки Винтерфелл Дейенерис Тирион Серсея Джейме Санса Арья Баратеон Тирелл Westeros Lannister Targaryen Winterfell Daenerys Tyrion Cersei Jaime Sansa Arya Baratheon"),
        w("Ведьмак", "witcher|ведьмак|wiedźmin", "Геральт Йеннифэр Цири Лютик Каэр-Морхен Ривия Нильфгаард Трисс Весемир Плотва Geralt Yennefer Ciri Jaskier Rivia Nilfgaard Triss Vesemir"),
        w("Bangtan Boys (BTS)", "bts|bangtan|bangtan boys", "Чонгук Тэхён Чимин Юнги Намджун Хосок Сокджин Бантан Чон Ким Jungkook Taehyung Jimin Yoongi Namjoon Hoseok Seokjin"),
        w("Stray Kids", "stray kids|skz", "Банчан Минхо Чанбин Хёнджин Джисон Феликс Сынмин Чонин Changbin Hyunjin Jisung Seungmin Jeongin"),
        w("Магистр дьявольского культа", "mo dao zu shi|mdzs|магистр дьявольского культа|the untamed|неукротимый|модао цзуши", "Усянь Ванцзи Лань Чжань Гусу Юньмэн Цзян Вэнь Лотоса Сычэнь Хуайсан Wuxian Wangji Gusu Yunmeng Xichen Jiang Lan"),
        w("Благословение небожителей", "heaven official's blessing|благословение небожителей|tgcf|тгкф|tian guan ci fu", "Лянь Хуа Чэн Сяньлэ Фэн Синь Цин Лазурный Xie Lian Hua Cheng Xianle"),
        w("Система «Спаси-Себя-Сам»", "scum villain|система спаси себя|svsss|система «спаси-себя-сам»", "Цинцю Бинхэ Цанцюн Цинхуа Шэнь Ло Qingqiu Binghe Qinghua Cangqiong"),
        w("Геншин Импакт", "genshin impact|genshin|геншин|геншин импакт", "Тейват Мондштадт Лиюэ Инадзума Чжун Кэйа Дилюк Тарталья Венти Паймон Сяо Сумеру Фонтейн Аякс Teyvat Mondstadt Liyue Inazuma Zhongli Kaeya Diluc Tartaglia Venti Paimon Sumeru"),
        w("Honkai: Star Rail", "honkai star rail|star rail|хонкай", "Стеллариды Ярило Лофу Келус Стелла Кафка Блэйд Данхэн Белобог Герта Kafka Blade Danheng Belobog Herta Caelus Trailblazer"),
        w("Атака титанов", "attack on titan|атака титанов|shingeki no kyojin|вторжение титанов", "Эрен Микаса Армин Леви Аккерман Ханджи Эрвин Титан Йегер Eren Mikasa Armin Levi Ackerman Hange Erwin Yeager Jaeger"),
        w("Магическая битва", "jujutsu kaisen|магическая битва", "Итадори Годжо Мегуми Сукуна Нобара Нанами Гето Фушигуро Itadori Gojo Megumi Sukuna Nobara Nanami Geto Fushiguro"),
        w("Моя геройская академия", "boku no hero academia|my hero academia|моя геройская академия|bnha|mha", "Мидория Бакуго Тодороки Изуку Кацуки Урарака Айзава Причуда Всемогущий Midoriya Bakugou Bakugo Todoroki Izuku Katsuki Uraraka Aizawa"),
        w("Великий из бродячих псов", "bungou stray dogs|bungo stray dogs|великий из бродячих псов|проза бродячих псов", "Дазай Чуя Накахара Ацуши Акутагава Осаму Порт Куникида Рампо Dazai Chuuya Nakahara Atsushi Akutagawa Kunikida Ranpo"),
        w("Волейбол!!", "haikyuu|haikyu|волейбол", "Хината Кагеяма Карасуно Ойкава Некома Куроо Кенма Бокуто Акааши Цукишима Kageyama Karasuno Oikawa Nekoma Kuroo Kenma Bokuto Akaashi Tsukishima"),
        w("Блич", "bleach|блич", "Ичиго Куросаки Рукия Урахара Айзен Готей Сейрейтей Бьякуя Занпакто Шинигами Ichigo Kurosaki Rukia Urahara Aizen Seireitei Byakuya Zanpakuto"),
        w("One Piece", "one piece|ван пис", "Луффи Зоро Санджи Нами Усопп Чоппер Мугивара Шанкс Йонко Luffy Zoro Sanji Usopp Chopper Mugiwara Shanks"),
        w("Тетрадь смерти", "death note|тетрадь смерти", "Лайт Ягами Рюук Миса Кира Рьюзаки Yagami Ryuk Misa Ryuzaki Kira"),
        w("Клинок рассекающий демонов", "demon slayer|kimetsu no yaiba|клинок, рассекающий демонов|клинок рассекающий демонов", "Танджиро Незуко Зеницу Иноске Гию Кибуцуджи Ренгоку Шинобу Tanjiro Nezuko Zenitsu Inosuke Giyuu Kibutsuji Rengoku"),
        w("Волчонок", "teen wolf|волчонок", "Стайлз Дерек Хейл Бикон-Хиллз Скотт МакКолл Стилински Лидия Stiles Derek Hale Stilinski McCall Beacon Lydia"),
        w("Сумерки", "twilight|сумерки", "Каллен Белла Форкс Вольтури Эдвард Блэк Карлайл Cullen Bella Forks Volturi Carlisle Renesmee"),
        w("Мерлин", "merlin|мерлин", "Мерлин Камелот Артур Моргана Гаюс Утер Гвиневра Пендрагон Merlin Camelot Morgana Gaius Uther Pendragon"),
        w("Доктор Кто", "doctor who|доктор кто", "ТАРДИС Далек Галлифрей Роза Тайлер Далеки Повелитель TARDIS Dalek Gallifrey Tyler Daleks"),
        w("Перси Джексон", "percy jackson|перси джексон", "Перси Аннабет Полукровка Посейдон Гроувер Кроноc Percy Annabeth Grover Poseidon Chiron"),
        w("Mass Effect", "mass effect", "Шепард Нормандия Гаррус Лиара Цитадель Жнецы Турианец Кварианка Тали Shepard Normandy Garrus Liara Citadel Turian Quarian"),
        w("Dragon Age", "dragon age", "Тедас Инквизитор Солас Ферелден Кассандра Дориан Скайхолд Хоук Андерс Фенрис Орлей Thedas Inquisitor Solas Ferelden Skyhold Hawke Fenris Orlais"),
        w("Baldur's Gate", "baldur's gate|baldurs gate|врата балдура", "Астарион Гейл Шэдоухарт Карлах Лаэзель Уилл Фаэрун Тав Astarion Gale Shadowheart Karlach Lae'zel Faerun"),
        w("Tokyo Revengers", "tokyo revengers|токийские мстители", "Такемичи Майки Дракен Тосва Чифую Манджиро Ханагаки Takemichi Mikey Draken Toman Chifuyu Manjiro"),
        w("Hazbin Hotel / Helluva Boss", "hazbin hotel|helluva boss|отель хазбин|адский босс", "Аластор Чарли Хаск Вэгги Энджел Блиц Столас Alastor Husk Vaggie Blitzo Stolas Vox"),
        w("Fallout", "fallout|фоллаут", "Пустошь Убежище Супермутант Рейдер Крышки Анклав Пип-бой Vault Wasteland Enclave Pip-Boy Supermutant"),
        w("Skyrim / The Elder Scrolls", "skyrim|скайрим|elder scrolls|the elder scrolls|морровинд|morrowind|oblivion", "Скайрим Довакин Тамриэль Вайтран Солитьюд Талмор Драконорождённый Skyrim Dovahkiin Tamriel Whiterun Solitude Thalmor Dragonborn"),
        w("Warhammer", "warhammer|warhammer 40000|warhammer 40k|вархаммер", "Астартес Хорус Примарх Космодесант Инквизиция Терра Орки Astartes Horus Primarch Terra Tyranid"),
        w("Дневники вампира", "vampire diaries|дневники вампира|the originals|первородные", "Сальваторе Деймон Мистик-Фоллс Елена Клаус Майклсон Элайджа Salvatore Damon Klaus Mikaelson Elijah Stefan"),
        w("Однажды в сказке", "once upon a time|однажды в сказке", "Сторибрук Реджина Румпельштильцхен Эмма Свон Крюк Storybrooke Regina Rumpelstiltskin Swan Hook"),
        w("Импровизаторы", "импровизация|импровизаторы", "Шастун Попов Матвиенко Позов Арсений Антон"),
        w("Слово пацана", "слово пацана", "Турбо Кащей Суворов Пальто Универсам Зима Валера Казань"),
        w("Мор. Утопия", "мор утопия|мор. утопия|pathologic", "Бакалавр Гаруспик Данковский Бурах Самозванка Клара Каины Степь Dankovsky Burakh Haruspex Bachelor"),
        w("Отблески Этерны", "отблески этерны", "Алва Рокэ Окделл Эпинэ Савиньяк Талиг Ричард Дикон Лаик Оллария"),
        w("Метро 2033", "метро 2033|metro 2033|метро", "Артём ВДНХ Полис Хантер Ганза Чёрные Сталкер"),
        w("S.T.A.L.K.E.R.", "s.t.a.l.k.e.r.|stalker|сталкер", "Зона Стрелок Меченый Припять Сидорович Долг Монолит Псевдособака Артефакт Кровосос"),
        w("Роман Клуб", "роман клуб|клуб романтики|romance club", "Дракула Влад Люцифер Кали Небеса Непризнанная Амен Эва Vlad Lucifer"),
        w("Стрейндж Тингс", "stranger things|очень странные дела", "Хоукинс Одиннадцать Демогоргон Харрингтон Мансон Хоппер Стив Робин Hawkins Eleven Demogorgon Harrington Munson Hopper"),
        w("Уэнсдэй", "wednesday|уэнсдей|уэнсдэй|семейка аддамс", "Аддамс Невермор Энид Синклер Уэнсдэй Торп Вещь Addams Nevermore Enid Sinclair"),
        w("Мой маленький пони", "my little pony|мой маленький пони|friendship is magic|mlp", "Эквестрия Твайлайт Селестия Понивилль Рэрити Эпплджек Кантерлот Equestria Twilight Celestia Ponyville Rarity Applejack Canterlot"),
        w("Undertale / Deltarune", "undertale|андертейл|deltarune", "Санс Папирус Фриск Чара Ториэль Азриэль Андайн Альфис Sans Papyrus Frisk Chara Toriel Asriel Undyne Alphys"),
    )

    /** Имена и слова, которых полно в обычных книгах. Подтверждают догадку, но сами по себе ничего не значат. */
    private val WEAK = ("Дин Сэм Бобби Джон Роза Тайлер Елена Клаус Деймон Эмма Свон Крюк Реджина Стив Робин Вещь Чарли Феликс Джисон Артур Моргана Мерлин Эдвард Белла Блэк Карлайл Скотт Лидия Дерек Перси " +
        "Антон Арсений Попов Позов Турбо Пальто Зима Валера Казань Суворов Клара Степь Бакалавр Каины Ричард Артём Полис Хантер Чёрные Сталкер Зона Стрелок Меченый Долг Монолит Артефакт Кровосос Припять " +
        "Дракула Влад Люцифер Кали Небеса Амен Эва Непризнанная Ким Чон Лань Хуа Синь Цин Чэн Фэн Ло Шэнь Цзян Вэнь Лотоса Лазурный Повелитель Инквизитор Инквизиция Хоук Дориан Кассандра Андерс Уилл Гейл Титан " +
        "Пустошь Убежище Рейдер Крышки Анклав Супермутант Лайт Кира Миса Мадара Паркер Робинс Альфред Леви Армин Нами Зона Цитадель Жнецы Терра Орки Хорус Шир Арья Джейме Старки ЩИТ Порт Причуда Всемогущий Аякс Венти " +
        "Стелла Кафка Герта Минхо Ватсон Уотсон Холмс Роджерс Паркер Барнс Бартон Беннер Ванда Локи Вада Хейл Аннабет Посейдон Полукровка Торп Синклер Майки Хаск Одиннадцать Клара Гвиневра Утер Камелот " +
        "Dean Sam Bobby Crowley John Rose Tyler Damon Klaus Stefan Elijah Emma Swan Hook Regina Robin Steve Felix Arthur Merlin Morgana Edward Bella Scott Lydia Derek Hale Percy Grover Hunter Hawke Will Light Kira Parker " +
        "Alfred Levi Armin Kafka Blade Herta Watson Holmes Rogers Barnes Barton Banner Loki Damian Wayne Grayson Stella Vault Enclave Wasteland Citadel Inquisitor Solitude Terra Lan Lian Hua Cheng Jiang Vlad Lucifer Beacon Eleven Sinclair Bachelor Clara Sans Vox Mikey Camelot Poseidon Shepard Normandy Potter Jaime Swan")
        .split(' ').map(Stemmer::stem).toSet()

    private fun fold(s: String) = s.lowercase().replace('ё', 'е').trim()

    private val byStem: Map<String, List<Int>> by lazy {
        val m = HashMap<String, MutableSet<Int>>()
        WORLDS.forEachIndexed { i, world -> world.names.forEach { n -> m.getOrPut(Stemmer.stem(n)) { LinkedHashSet() } += i } }
        m.mapValues { it.value.toList() }
    }
    /** Самые длинные названия первыми: «шерлок холмс» раньше, чем «шерлок». */
    private val aliases: List<Pair<String, String>> by lazy { WORLDS.flatMap { x -> x.aliases.map { it to x.name } }.sortedByDescending { it.first.length } }

    val known: List<String> get() = WORLDS.map { it.name }

    /** Разные написания одного фандома сводятся к одному имени; незнакомый остаётся как есть. */
    fun canonical(raw: String): String {
        val s = raw.trim().trim('«', '»', '"', '.', ';').trim()
        val f = fold(s)
        aliases.firstOrNull { (a, _) -> whole(f, a) }?.let { return it.second }
        // «Роулинг Джоан «Название»» и «Title - Author» — в имени полки нужно только название.
        Regex("«([^»]+)»").find(s)?.let { return it.groupValues[1].replace(",", "").trim() }
        // Запятая разделяет фандомы в карточке, поэтому внутри имени её не бывает.
        return s.replace(",", "").substringBefore(" - ").replace(Regex("""\s*\((?:TV|Movies?|Anime|Manga|Video Game|Cartoon|кроссовер)[^)]*\)""", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun whole(text: String, word: String): Boolean {
        var i = text.indexOf(word)
        while (i >= 0) {
            val end = i + word.length
            if ((i == 0 || !text[i - 1].isLetterOrDigit()) && (end == text.length || !text[end].isLetterOrDigit())) return true
            i = text.indexOf(word, i + 1)
        }
        return false
    }

    private enum class Field { FANDOM, CATEGORY, PAIRING, CHARACTERS, RATING, TAGS, STATUS, CHAPTERS, OTHER }

    private val LABELS: Map<String, Field> = buildMap {
        fun add(f: Field, s: String) = s.split('|').forEach { put(it, f) }
        add(Field.FANDOM, "фэндом|фендом|фандом|фэндомы|фендомы|фандомы|fandom|fandoms")
        add(Field.CATEGORY, "category|категория")
        add(Field.PAIRING, "пэйринг и персонажи|пейринг и персонажи|пэйринг|пейринг|пэйринги|пейринги|пары|relationship|relationships|pairing|pairings")
        add(Field.CHARACTERS, "персонажи|основные персонажи|герои|character|characters")
        add(Field.RATING, "рейтинг|rating|rated")
        add(Field.TAGS, "метки|теги|жанр|жанры|additional tag|additional tags|tags|genre|genres")
        add(Field.STATUS, "статус|status|состояние")
        add(Field.CHAPTERS, "chapters")
        add(Field.OTHER, "автор|авторы|author|беты|бета|размер|кол-во частей|количество частей|направленность|описание|summary|примечания|примечания автора|notes|посвящение|публикация на других ресурсах|archive warning|archive warnings|language|language|stats|words|published|updated|completed|series|collections|warnings|предупреждения|предупреждение|саммари|аннотация|дисклеймер|disclaimer|переводчик|оригинальный текст")
    }
    private val LABEL = Regex("(?:^|(?<=[\\s.;]))(" + LABELS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")\\s*:", RegexOption.IGNORE_CASE)
    fun isLabel(s: String) = s.lowercase() in LABELS
    private val KINDS = setOf("f/f", "m/m", "f/m", "gen", "multi", "other", "джен", "гет", "слэш", "фемслэш", "слеш")

    private fun header(lines: List<String>): Map<Field, String> {
        val out = LinkedHashMap<Field, String>()
        var wanting: Field? = null
        for (line in lines) {
            if (line.length > 4000) { wanting = null; continue }
            val found = LABEL.findAll(line).filter { m ->
                // Внутри фразы слово с двоеточием меткой не считается: у метки большая буква.
                m.range.first == 0 || line[m.groups[1]!!.range.first].isUpperCase()
            }.toList()
            if (found.isEmpty()) {
                val f = wanting
                // Значение на следующей строке — так устроены страницы AO3.
                if (f != null && line.isNotBlank()) { out.putIfAbsent(f, line.trim()); wanting = null }
                continue
            }
            wanting = null
            found.forEachIndexed { i, m ->
                val f = LABELS.getValue(m.groupValues[1].lowercase())
                val v = line.substring(m.range.last + 1, found.getOrNull(i + 1)?.range?.first ?: line.length).trim()
                if (v.isNotEmpty()) out.putIfAbsent(f, v) else if (i == found.lastIndex) wanting = f
            }
        }
        return out
    }

    private fun list(s: String, max: Int) = s.split(',', ';').map { it.trim().trim('.').trim() }.filter { it.length in 2..80 }.distinct().take(max).joinToString(", ")

    private fun rating(s: String): String {
        val f = s.lowercase()
        return when {
            f.startsWith("general") -> "G"; f.startsWith("teen") -> "T"; f.startsWith("mature") -> "M"; f.startsWith("explicit") -> "E"; f.startsWith("not rated") -> ""
            else -> Regex("""(?i)\b(NC-?21|NC-?17|PG-?13|PG-?15|PG|G|T|M|E|R|K\+?)(?![\w+])""").find(s)?.value?.uppercase().orEmpty()
        }
    }

    private fun completion(status: String?, chapters: String?): Completion? {
        val s = status?.let(::fold).orEmpty()
        return when {
            Regex("заморож|hiatus|abandon|заброш").containsMatchIn(s) -> Completion.FROZEN
            Regex("в процессе|не заверш|не законч|in.progress|incomplete|wip").containsMatchIn(s) -> Completion.WIP
            Regex("заверш|законч|complete").containsMatchIn(s) -> Completion.DONE
            else -> chapters?.let { Regex("""(\d+)\s*/\s*(\d+|\?)""").find(it) }?.let { if (it.groupValues[1] == it.groupValues[2]) Completion.DONE else Completion.WIP }
        }
    }

    /** По одним названиям: годится для книг, которые ещё не прочитаны целиком. */
    fun byTitle(vararg texts: String): String {
        val f = texts.map(::fold).filter { it.isNotEmpty() }
        // Короткие и многозначные слова («метро», «волейбол») в заголовке ничего не доказывают.
        return aliases.firstOrNull { (a, _) -> a.length >= 7 && a !in COMMON && f.any { whole(it, a) } }?.second.orEmpty()
    }
    private val COMMON = setOf("волейбол", "сталкер", "stalker", "сумерки", "twilight", "ведьмак", "хоббит", "avengers", "волчонок", "импровизация", "oblivion", "fallout", "warhammer", "первородные", "the originals", "blessing", "wednesday", "уэнсдей", "supernatural", "сверхъестественное", "однажды в сказке", "once upon a time", "мстители", "demon slayer", "неукротимый", "pathologic", "неукротимый").minus(setOf("ведьмак", "хоббит", "fallout", "warhammer"))

    private const val SAMPLE = 240_000

    fun detect(meta: BookMeta, chapters: List<Chapter>, folder: String = ""): FanInfo = detect(meta, chapters.size, folder) { chapters[it] }

    /** [chapter] читается только там, где нужен текст, поэтому длинная книга не грузится целиком. */
    fun detect(meta: BookMeta, count: Int, folder: String, chapter: (Int) -> Chapter): FanInfo {
        val head = ArrayList<String>()
        head += meta.annotation.lines()
        var left = 14_000
        for (c in 0 until minOf(3, count)) for (b in chapter(c).blocks) { if (left <= 0) break; head += b.text.lines(); left -= b.text.length }
        val h = header(head)
        val category = h[Field.CATEGORY]?.takeIf { v -> list(v, 9).split(", ").none { fold(it) in KINDS } }
        val named = (h[Field.FANDOM] ?: category)?.let { v -> splitFandoms(v).map(::canonical).filter { it.length in 2..80 }.distinct().take(4).joinToString(", ") }.orEmpty()
        val fandom = named.ifEmpty { byTitle(meta.series, meta.title, meta.genre, folder.replace('/', ' ')) }.ifEmpty { byNames(count, chapter) }
        val pairing = h[Field.PAIRING].orEmpty()
        return FanInfo(
            fandom, list(pairing.split(',').filter { '/' in it || '&' in it || pairing.count { c -> c == ',' } == 0 }.joinToString(","), 6),
            list(h[Field.CHARACTERS] ?: pairing.split(',').filter { '/' !in it && '&' !in it }.takeIf { ',' in pairing }?.joinToString(",").orEmpty(), 12),
            h[Field.RATING]?.let(::rating).orEmpty(), list(h[Field.TAGS].orEmpty(), 25), completion(h[Field.STATUS], h[Field.CHAPTERS]),
            FicLinks.find(head.joinToString("\n")).orEmpty(),
        )
    }

    /** Запятая внутри кавычек или скобок фандомы не разделяет. */
    private fun splitFandoms(s: String): List<String> {
        val whole = fold(s)
        aliases.firstOrNull { (a, _) -> ',' in a && whole(whole, a) }?.let { return listOf(it.second) }
        val out = ArrayList<String>(); val cur = StringBuilder(); var depth = 0
        for (ch in s) {
            if (ch in "«(") depth++ else if (ch in "»)") depth = maxOf(0, depth - 1)
            if (ch == ',' && depth == 0 || ch == ';') { out += cur.toString(); cur.clear() } else cur.append(ch)
        }
        return out + cur.toString()
    }

    /** Узнаёт вселенную по словам: нужны несколько разных имён, одного совпадения мало. */
    private fun byNames(count: Int, chapter: (Int) -> Chapter): String {
        if (count == 0) return ""
        val hits = HashMap<Int, HashMap<String, Int>>()
        var read = 0
        // Главы берём равномерно по всей книге: кроссовер может начинаться в обычном мире.
        val step = maxOf(1, count / 12)
        var c = 0
        while (c < count && read < SAMPLE) {
            for (b in chapter(c).blocks) {
                if (read >= SAMPLE) break
                read += b.text.length
                for (r in words(b.text)) {
                    if (!b.text[r.start].isUpperCase()) continue
                    val stem = Stemmer.stem(b.text.substring(r.start, r.end))
                    // Первое слово фразы всегда с большой буквы: «Зима» там — просто зима.
                    if (stem in WEAK && opensSentence(b.text, r.start)) continue
                    byStem[stem]?.forEach { i -> hits.getOrPut(i) { HashMap() }.merge(stem, 1, Int::plus) }
                }
            }
            c += step
        }
        val scored = hits.map { (i, m) -> Triple(i, m.size, m.values.sumOf { minOf(it, 12) }) }.filter { it.second >= 3 && it.third >= 8 && hits.getValue(it.first).keys.count { s -> s !in WEAK } >= 2 }
            .sortedWith(compareByDescending<Triple<Int, Int, Int>> { it.second * 4 + it.third })
        val best = scored.firstOrNull() ?: return ""
        // Второй мир в кроссовере называем, только если он представлен почти так же широко.
        return scored.take(2).filter { it === best || it.second >= 5 && (it.second * 4 + it.third) * 10 >= (best.second * 4 + best.third) * 6 }.joinToString(", ") { WORLDS[it.first].name }
    }
}
