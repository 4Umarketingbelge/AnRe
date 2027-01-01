package app.anre.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.anre.core.CleanRule
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalTime
import app.anre.core.Evening
import app.anre.core.TextKind

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; coerceInputValues = true }

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class ReadMode { PAGES, SCROLL }
enum class TurnStyle { NONE, SLIDE, PAPER }
enum class TapAction { NONE, NEXT, PREVIOUS, MENU, BOOKMARK, THEME, CONTENTS, SPEAK, NEXT_CHAPTER, PREVIOUS_CHAPTER }
enum class StatusItem { CLOCK, BATTERY, CHAPTER, PERCENT, TIME_LEFT }
enum class HomeBlock { HABITS, UPDATES, AUDIO, WORDS, FOR_YOU, ADDED, RECENT, SMART, FANDOMS, SERIES, PLANNED, QUOTE, STATS }
enum class ScreenOrientation { AUTO, PORTRAIT, LANDSCAPE, REVERSE }

/** Цвета страницы. [name] пуст у встроенных тем: их названия лежат в ресурсах. */
@Serializable
data class PageTheme(val id: String, val paper: Long, val ink: Long, val accent: Long, val texture: Boolean = false, val name: String = "") {
    companion object {
        val BUILT_IN = listOf(
            PageTheme("paper", 0xFFFAF8F1, 0xFF24232A, 0xFF7A5120, texture = true),
            PageTheme("scroll", 0xFFF3E1AE, 0xFF17130C, 0xFF85380F, texture = true),
            PageTheme("sepia", 0xFFF1E4CB, 0xFF43352A, 0xFF8A4B1F),
            PageTheme("day", 0xFFFFFFFF, 0xFF17171B, 0xFF4B3F7A),
            PageTheme("evening", 0xFF2B2733, 0xFFD9CFC4, 0xFFE3BE78),
            PageTheme("sky", 0xFF0B1433, 0xFFEDB25E, 0xFFFFDF9E),
            PageTheme("graphite", 0xFF1A1A22, 0xFFC9C7CF, 0xFFE3BE78),
            PageTheme("amoled", 0xFF000000, 0xFFB4B2BA, 0xFFA796D0),
            PageTheme("amber", 0xFF171008, 0xFFE0A24A, 0xFFF3C77E),
            PageTheme("forest", 0xFF16211B, 0xFFBCCDB9, 0xFFD5B66B),
        )
    }
}

@Serializable
data class Typography(
    /** literata, ptserif, sans, mono либо имя файла из папки шрифтов. */
    val font: String = "literata",
    val size: Float = 18f,
    val weight: Int = 400,
    val lineHeight: Float = 1.5f,
    val letterSpacing: Float = 0f,
    val wordSpacing: Float = 0f,
    val paragraphSpacing: Float = 0.2f,
    val indent: Float = 1.4f,
    val left: Int = 22,
    val top: Int = 20,
    val right: Int = 22,
    val bottom: Int = 12,
    val justify: Boolean = true,
    val hyphens: Boolean = true,
    val headingScale: Float = 1.35f,
    /** Курсив, полужирный и прочее оформление из файла. */
    val publisherStyles: Boolean = true,
)

/** Как показывать особый текст. [tone] — номер оттенка, 0 — обычные чернила. */
@Serializable
data class Look(val tone: Int = 0, val italic: Boolean = false, val bold: Boolean = false, val font: String = "", val back: Boolean = false) {
    companion object {
        fun default(k: TextKind) = when (k) {
            TextKind.SPEECH -> Look(tone = 2)
            TextKind.THOUGHT -> Look(tone = 4, italic = true)
            TextKind.LETTER -> Look(italic = true, back = true)
            TextKind.CHAT -> Look(font = "sans", back = true)
            TextKind.PHRASE -> Look(tone = 1, bold = true)
        }
    }
}

@Serializable
data class PhraseLook(val text: String, val look: Look)

@Serializable
data class QuickProfile(val id: String, val theme: String, val type: Typography, val brightness: Float = -1f, val dim: Float = 0f, val name: String = "") {
    companion object {
        val BUILT_IN = listOf(
            QuickProfile("street", "day", Typography(size = 21f, weight = 500), brightness = 1f),
            QuickProfile("trip", "sepia", Typography(size = 20f, lineHeight = 1.6f)),
            QuickProfile("sleep", "amber", Typography(size = 19f, lineHeight = 1.6f), brightness = 0.02f, dim = 0.3f),
        )
    }
}

/** Настройки одной книги; null — действуют общие. */
@Serializable
data class BookPrefs(
    val theme: String? = null,
    val type: Typography? = null,
    val clean: Set<CleanRule> = emptySet(),
    val replacements: Boolean = true,
    /** Эта же книга на другом языке. */
    val pair: String = "",
    /** Поправки читателя: какая глава перевода начинается там же, где глава этой книги. */
    val pairPoints: Map<Int, Int> = emptyMap(),
) {
    fun encode() = AppJson.encodeToString(serializer(), this)
    companion object {
        fun decode(s: String) = if (s.isEmpty()) BookPrefs() else runCatching { AppJson.decodeFromString(serializer(), s) }.getOrDefault(BookPrefs())
    }
}

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    /** Главная и карточка книги подстраиваются под обложку. */
    val coverColors: Boolean = true,
    val eink: Boolean = false,
    // Оформление страницы
    val theme: String = "paper",
    val customThemes: List<PageTheme> = emptyList(),
    /** Порядок тем, выбранный читателем; пусто — как задумано в приложении. */
    val themeOrder: List<String> = emptyList(),
    val type: Typography = Typography(),
    val profiles: List<QuickProfile> = QuickProfile.BUILT_IN,
    val schedule: Boolean = false,
    val nightTheme: String = "evening",
    /** Ночная тема включена вручную (без расписания). */
    val night: Boolean = false,
    val nightFrom: Int = 21 * 60,
    val dayFrom: Int = 7 * 60,
    /** К ночи экран теплеет и темнеет. */
    val evening: Boolean = false,
    val eveningStrength: Float = 0.6f,
    // Чтение
    val mode: ReadMode = ReadMode.PAGES,
    val turn: TurnStyle = TurnStyle.SLIDE,
    val twoPages: Boolean = true,
    val zones: List<TapAction> = RIGHT_HAND,
    val doubleTap: TapAction = TapAction.THEME,
    val volumeKeys: Boolean = true,
    val swipeBrightness: Boolean = true,
    val swipeFont: Boolean = true,
    val keepScreenOn: Boolean = true,
    val orientation: ScreenOrientation = ScreenOrientation.AUTO,
    /** Меньше нуля — системная яркость. */
    val brightness: Float = -1f,
    val dim: Float = 0f,
    val statusLine: Set<StatusItem> = setOf(StatusItem.CLOCK, StatusItem.CHAPTER, StatusItem.PERCENT, StatusItem.TIME_LEFT),
    val focusParagraph: Boolean = false,
    /** Своё оформление для реплик, мыслей, писем и переписки; пусто — всё как в книге. */
    val looks: Map<TextKind, Look> = emptyMap(),
    val phrases: List<PhraseLook> = emptyList(),
    val autoScroll: Float = 30f,
    /** Автопрокрутка подстраивается под сложность текста и скорость читателя. */
    val rhythm: Boolean = true,
    val pace: Float = 1f,
    val wordForms: Boolean = true,
    // Главная и полка
    val home: List<HomeBlock> = HomeBlock.entries,
    val hiddenHome: Set<HomeBlock> = emptySet(),
    val grid: Boolean = true,
    /** Циклы, которые читаются подряд, как одна книга. */
    val joined: Set<String> = emptySet(),
    val folders: List<String> = emptyList(),
    /** Книги, вложенные в приложение, уже побывали на полке. */
    val giftsAdded: Boolean = false,
    /** Переносить найденные в папках книги в библиотеку, не дожидаясь первого открытия. */
    val keepCopies: Boolean = true,
    /** Узнавать фандом, пейринг, рейтинг и статус фанфиков при добавлении. */
    val autoFandom: Boolean = true,
    /** Напоминать последние события после перерыва в чтении. */
    val recap: Boolean = true,
    // Итоги
    val stats: Boolean = true,
    val goalMinutes: Int = 30,
    val goalBooks: Int = 24,
    /** Основы имён, открытых в «Кто есть кто»: по ним считается руна Манназ. */
    val people: Set<String> = emptySet(),
    // Сеть: по умолчанию приложение никуда не обращается
    val network: Boolean = false,
    val backgroundChecks: Boolean = false,
    /** Вкладка Author.Today внизу экрана. */
    val authorTodayTab: Boolean = true,
    val wifiOnly: Boolean = true,
    val checkHours: Int = 12,
    /** Папки Google Диска и Dropbox, открытые по ссылке. */
    val clouds: List<CloudFolder> = emptyList(),
    val lock: Boolean = false,
    // Автоматическая копия
    /** Папка для копий; пусто — выключено. */
    val backupFolder: String = "",
    /** Читатель отказался от предложения на главной. */
    val backupAsked: Boolean = false,
    val backupDays: Int = 7,
    val backupKeep: Int = 5,
    val backupBooks: Boolean = false,
    val backupAt: Long = 0,
    val backupFailed: Boolean = false,
    /** Копия, запись которой могла оборваться. */
    val backupDraft: String = "",
    /** Общий файл в облаке читателя, через который обмениваются его устройства. */
    val syncFile: String = "",
    val syncAt: Long = 0,
    /** Почему не вышел последний обмен: FOREIGN, ACCESS, FAILED или пусто. */
    val syncProblem: String = "",
    // Новые версии приложения
    val autoUpdate: Boolean = false,
    /** Получать и пробные версии, а не только стабильные. */
    val betaUpdates: Boolean = false,
    /** Папка Google Диска вместо страницы проекта. */
    val updateFolder: String = "",
    /** Громкость звуков для чтения. */
    val soundVolume: Float = 0.5f,
    /** На двух языках: перевод скрыт, пока его не коснутся. */
    val pairHidden: Boolean = false,
    // Чтение вслух
    val ttsEngine: String = "",
    /** Выключенные словари. */
    val dictionariesOff: Set<String> = emptySet(),
    val ttsVoice: String = "",
    /** Реплики героев — другими голосами. Пустой голос подбирается сам. */
    val ttsRoles: Boolean = false,
    val ttsMale: String = "",
    val ttsFemale: String = "",
    /** Папка для аудиофайлов. Принадлежит этому устройству. */
    val audioFolder: String = "",
    val ttsRate: Float = 1f,
    val ttsPitch: Float = 1f,
    val ttsPause: Int = 350,
) {
    /** Темы в порядке читателя. Появившиеся позже встают в конец, чтобы не сдвигать любимые. */
    val themes: List<PageTheme> get() = (PageTheme.BUILT_IN + customThemes).let { all ->
        if (themeOrder.isEmpty()) all else all.sortedBy { t -> themeOrder.indexOf(t.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    /** Ставит тему на место [to] в списке. */
    fun moveTheme(id: String, to: Int): AppSettings {
        val ids = themes.map { it.id }.toMutableList()
        if (!ids.remove(id)) return this
        ids.add(to.coerceIn(0, ids.size), id)
        return copy(themeOrder = ids)
    }

    fun pageTheme(id: String) = themes.firstOrNull { it.id == id } ?: PageTheme.BUILT_IN[0]

    /** Порядок, выбранный читателем, и новые разделы, которых тогда ещё не было. */
    val homeBlocks: List<HomeBlock> get() {
        val out = home.distinct().toMutableList()
        HomeBlock.entries.forEachIndexed { i, b -> if (b !in out) out.add(i.coerceAtMost(out.size), b) }
        return out
    }

    /** Насколько сейчас вечер: 0 — день, 1 — ночь. */
    fun eveningAt(now: LocalTime): Float = if (!evening || eink) 0f else Evening.level(now.hour * 60 + now.minute, nightFrom, dayFrom)

    fun joins(b: Book) = b.series.isNotBlank() && b.series.trim().lowercase() in joined && !b.bookFormat.isPaged
    fun join(series: String, on: Boolean) = series.trim().lowercase().let { copy(joined = if (on) joined + it else joined - it) }

    fun themeAt(now: LocalTime): String {
        if (!schedule) return if (night) nightTheme else theme
        val m = now.hour * 60 + now.minute
        val dark = if (nightFrom > dayFrom) m >= nightFrom || m < dayFrom else m in nightFrom until dayFrom
        return if (dark) nightTheme else theme
    }

    companion object {
        private val P = TapAction.PREVIOUS
        private val N = TapAction.NEXT
        private val M = TapAction.MENU
        val RIGHT_HAND = listOf(P, M, TapAction.BOOKMARK, P, M, N, P, N, N)
        val LEFT_HAND = listOf(TapAction.BOOKMARK, M, P, N, M, P, N, N, P)
    }
}

@Serializable
data class CloudFolder(val link: String, val title: String = "")

internal object SettingsSerializer : Serializer<AppSettings> {
    override val defaultValue = AppSettings()
    override suspend fun readFrom(input: InputStream): AppSettings = try {
        AppJson.decodeFromString(AppSettings.serializer(), input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("settings", e)
    }
    override suspend fun writeTo(t: AppSettings, output: OutputStream) =
        output.write(AppJson.encodeToString(AppSettings.serializer(), t).encodeToByteArray())
}

fun settingsStore(context: Context): DataStore<AppSettings> = DataStoreFactory.create(
    SettingsSerializer, ReplaceFileCorruptionHandler { AppSettings() },
) { File(context.filesDir, "settings.json") }
