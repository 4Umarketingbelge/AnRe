package app.anre

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import app.anre.ui.SiteScreen
import app.anre.core.BookSite
import app.anre.core.BookSites
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import app.anre.ui.AuthorTodayScreen
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import app.anre.core.Anchor
import app.anre.core.UrlPolicy
import app.anre.data.AppJson
import app.anre.data.AppSettings
import app.anre.data.ImportResult
import app.anre.reader.ReaderScreen
import app.anre.tts.TtsService
import app.anre.ui.AnreTheme
import app.anre.ui.BookScreen
import app.anre.ui.ChecksScreen
import app.anre.ui.DiffScreen
import app.anre.ui.DuplicatesScreen
import app.anre.ui.FandomsScreen
import app.anre.ui.FeedScreen
import app.anre.ui.HabitsScreen
import app.anre.ui.HomeScreen
import app.anre.ui.LibraryFilter
import app.anre.ui.LibraryScreen
import app.anre.ui.LocalSettings
import app.anre.ui.LocalSnackbar
import app.anre.ui.NotesScreen
import app.anre.ui.RulesScreen
import app.anre.ui.Rune
import app.anre.ui.SeriesScreen
import app.anre.ui.SettingsPart
import app.anre.ui.SettingsPartScreen
import app.anre.ui.SettingsScreen
import app.anre.ui.SourcesScreen
import app.anre.ui.StatsScreen
import app.anre.ui.YearScreen
import app.anre.ui.importMessage
import app.anre.ui.isDark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import app.anre.data.TurnStyle
import app.anre.ui.OpeningCover
import app.anre.work.WebWorker
import app.anre.ui.DictionariesScreen
import app.anre.work.SyncWorker
import app.anre.reader.continued
import app.anre.ui.FindVolumeScreen
import app.anre.ui.TrainingScreen
import app.anre.ui.AudiobooksScreen
import app.anre.ui.ListenScreen
import app.anre.ui.ListeningBar
import app.anre.reader.PairScreen
import app.anre.ui.LanScreen
import app.anre.ui.LanTakeScreen

@Serializable
sealed interface Route {
    @Serializable data class Tab(val index: Int) : Route
    @Serializable data class Card(val id: String) : Route
    @Serializable data class Read(val id: String, val chapter: Int = -1, val block: Int = 0, val offset: Int = 0) : Route
    @Serializable data class Series(val name: String) : Route
    @Serializable data class Feed(val url: String, val title: String) : Route
    @Serializable data class Site(val url: String) : Route
    @Serializable data class Diff(val id: String) : Route
    @Serializable data class FindVolume(val series: String, val volume: Int) : Route
    @Serializable data object Audio : Route
    @Serializable data class Listen(val id: String) : Route
    @Serializable data class Pair(val id: String, val chapter: Int, val block: Int) : Route
    @Serializable data object Lan : Route
    @Serializable data object LanTake : Route
    @Serializable data object Notes : Route
    @Serializable data object Training : Route
    @Serializable data object Rules : Route
    @Serializable data object Dictionaries : Route
    @Serializable data object Duplicates : Route
    @Serializable data object Checks : Route
    @Serializable data object Year : Route
    @Serializable data object Fandoms : Route
    @Serializable data object Habits : Route
    /** [find] — настройка, к которой надо прокрутить. */
    @Serializable data class Settings(val part: SettingsPart, val find: String = "") : Route
}

class Nav(initial: List<Route> = listOf(Route.Tab(0))) {
    val stack = mutableStateListOf<Route>().apply { addAll(initial) }
    val top get() = stack.last()
    fun open(r: Route) { if (top != r) stack += r }
    fun read(id: String, at: Anchor? = null) {
        stack.removeAll { it is Route.Read }
        if (stack.isNotEmpty()) opening = id
        stack += if (at == null) Route.Read(id) else Route.Read(id, at.chapter, at.block, at.offset)
    }
    /** Книга рядом с переводом. Вернувшись, читатель попадёт туда, до чего дошёл здесь, а не откуда начал. */
    fun pair(id: String, at: Anchor) {
        for (i in stack.indices) (stack[i] as? Route.Read)?.let { stack[i] = Route.Read(it.id) }
        stack += Route.Pair(id, at.chapter, at.block)
    }
    /** Книга, которую открыли касанием: она раскрывается из своей обложки. */
    var opening by mutableStateOf<String?>(null)
    /** Где на экране стоят обложки, из которых открывают книги. */
    val coverAt = HashMap<String, androidx.compose.ui.geometry.Rect>()
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun tab(i: Int) { stack.clear(); stack += Route.Tab(i) }
    /** Отбор, с которым полка откроется после перехода с главной. */
    var wanted by mutableStateOf<LibraryFilter?>(null)
    fun settings(part: SettingsPart) { tab(4); open(Route.Settings(part)) }
    fun library(f: LibraryFilter) { wanted = f; tab(1) }

    companion object {
        val Saver = listSaver<Nav, String>(
            save = { n -> n.stack.map { AppJson.encodeToString(Route.serializer(), it) } },
            restore = { l -> Nav(l.map { AppJson.decodeFromString(Route.serializer(), it) }) },
        )
    }
}

val LocalNav = staticCompositionLocalOf { Nav() }

class MainActivity : ComponentActivity() {
    /** Экран чтения перехватывает кнопки громкости. Аргумент — «вверх». */
    var onVolume: ((Boolean) -> Boolean)? = null
    private var incoming by mutableStateOf<Intent?>(null)
    private var unlocked by mutableStateOf(false)
    private var stoppedAt = 0L

    private val unlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == RESULT_OK) unlocked = true }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) incoming = intent
        setContent {
            val s by app.settings.data.collectAsState(null)
            s?.let { settings ->
                AnreTheme(settings) {
                    val dark = isDark(settings)
                    LaunchedEffect(dark) {
                        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
                    }
                    LaunchedEffect(settings.lock) {
                        // Содержимое закрытой библиотеки не должно попадать и в список недавних приложений.
                        if (settings.lock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        if (settings.lock && !unlocked) LockScreen(::askUnlock) else Main(settings, incoming) { incoming = null }
                    }
                }
            }
        }
    }

    private fun askUnlock() {
        val km = getSystemService(KeyguardManager::class.java)
        @Suppress("DEPRECATION") // Системный экран подтверждения сам предлагает отпечаток, лицо или код на всех версиях от Android 8.
        val i = km.createConfirmDeviceCredentialIntent(getString(R.string.app_name), getString(R.string.unlock_hint))
        // Если с устройства убрали защиту, запирать библиотеку нечем.
        if (i == null) unlocked = true else unlock.launch(i)
    }

    override fun onStop() {
        super.onStop()
        visible = false
        if (isChangingConfigurations) return
        stoppedAt = android.os.SystemClock.elapsedRealtime()
        app.scope.launch { if (app.settings.data.first().syncFile.isNotEmpty()) SyncWorker.soon(app) }
    }
    override fun onStart() {
        super.onStart()
        visible = true
        touches.value++
        // Место с другого устройства нужно до того, как читатель откроет книгу.
        app.scope.launch { app.sync.run() }
        app.wakeHabits()
        if (stoppedAt > 0 && android.os.SystemClock.elapsedRealtime() - stoppedAt > 60_000) unlocked = false
    }

    override fun onUserInteraction() { super.onUserInteraction(); touches.value++ }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); incoming = intent }

    @SuppressLint("RestrictedApi") // Метод открыт в android.app.Activity; ограничение относится к внутренностям androidx.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Листание кнопками до системы не доходит, а экран о нём знать должен.
        touches.value++
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_PAGE_UP
        val down = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN
        val handler = onVolume
        if (handler != null && (up || down)) {
            if (event.action == KeyEvent.ACTION_DOWN) { if (handler(up)) { taken = true; return true } }
            else if (taken) { taken = false; return true }
        }
        return super.dispatchKeyEvent(event)
    }
    private var taken = false

    companion object {
        private const val BOOK = "app.anre.BOOK"
        const val UPDATE = "app.anre.UPDATE"
        const val HABITS = "app.anre.HABITS"
        /** Видно ли приложение прямо сейчас. */
        @Volatile var visible = false; private set
        /** Меняется при каждом касании экрана и нажатии кнопки. */
        val touches = MutableStateFlow(0)
        private const val CONTINUE = "app.anre.CONTINUE"
        fun bookIntent(c: Context, id: String): Intent = Intent(c, MainActivity::class.java).setAction(BOOK).putExtra("id", id)
        fun continueIntent(c: Context): Intent = Intent(c, MainActivity::class.java).setAction(CONTINUE)
        private const val LISTEN = "app.anre.LISTEN"
        fun listenIntent(c: Context, id: String): Intent = Intent(c, MainActivity::class.java).setAction(LISTEN).putExtra("id", id)
        fun listenId(i: Intent) = if (i.action == LISTEN) i.getStringExtra("id") else null
        fun bookId(i: Intent) = if (i.action == BOOK) i.getStringExtra("id") else null
        fun isContinue(i: Intent) = i.action == CONTINUE
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Rune(Modifier.size(96.dp))
        Text(stringResource(R.string.locked), style = MaterialTheme.typography.headlineSmall)
        Button(onUnlock) { Text(stringResource(R.string.unlock)) }
    }
}

private class TabItem(val index: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector, val label: Int)

/** Номер вкладки записан в сохранённых переходах, поэтому он не меняется, даже если вкладку спрятали. */
const val AUTHOR_TODAY_TAB = 5
private val TABS = listOf(
    TabItem(0, Icons.Default.Home, R.string.tab_home), TabItem(1, Icons.AutoMirrored.Filled.FormatListBulleted, R.string.tab_library),
    TabItem(AUTHOR_TODAY_TAB, Icons.AutoMirrored.Filled.MenuBook, R.string.tab_author_today),
    TabItem(2, Icons.Default.Search, R.string.tab_sources), TabItem(3, Icons.Default.CalendarToday, R.string.tab_stats), TabItem(4, Icons.Default.Settings, R.string.tab_settings),
)

@Composable
fun Main(settings: AppSettings, incoming: Intent?, onHandled: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val nav = rememberSaveable(saver = Nav.Saver) { Nav() }
    val snackbar = remember { SnackbarHostState() }
    val holder = rememberSaveableStateHolder()
    LaunchedEffect(incoming) {
        val i = incoming ?: return@LaunchedEffect
        onHandled()
        app.scope.launch { openIntent(context, i, nav, snackbar) }
    }
    val speechError by TtsService.errors.collectAsState()
    LaunchedEffect(speechError) { speechError?.let { TtsService.errors.value = null; snackbar.showSnackbar(it) } }

    CompositionLocalProvider(LocalNav provides nav, LocalSnackbar provides snackbar, LocalSettings provides settings) {
        BackHandler(nav.stack.size > 1 || nav.top != Route.Tab(0)) { if (nav.stack.size > 1) nav.back() else nav.tab(0) }
        val top = nav.top
        if (top is Route.Read) {
            // Без ключа по ссылке на место второй переход в ту же книгу не сработал бы.
            androidx.compose.runtime.key(top) {
                ReaderScreen(top.id, if (top.chapter >= 0) Anchor(top.chapter, top.block, top.offset) else null, nav::back) { nav.read(it) }
            }
            nav.opening?.let { id ->
                if (settings.eink || settings.turn == TurnStyle.NONE) nav.opening = null
                else OpeningCover(id, nav.coverAt[id]) { nav.opening = null }
            }
            return@CompositionLocalProvider
        }
        if (top is Route.Pair) {
            androidx.compose.runtime.key(top) { PairScreen(top.id, Anchor(top.chapter, top.block)) }
            return@CompositionLocalProvider
        }
        val content = @Composable {
            holder.SaveableStateProvider(top.toString()) {
                when (top) {
                    is Route.Tab -> when (top.index) {
                        0 -> HomeScreen(); 1 -> LibraryScreen(); 2 -> SourcesScreen(); 3 -> StatsScreen(); AUTHOR_TODAY_TAB -> AuthorTodayScreen(); else -> SettingsScreen()
                    }
                    is Route.Card -> BookScreen(top.id)
                    is Route.Series -> SeriesScreen(top.name)
                    is Route.Feed -> FeedScreen(top.url, top.title)
                    is Route.Site -> SiteScreen(top.url)
                    is Route.Diff -> DiffScreen(top.id)
                    is Route.FindVolume -> FindVolumeScreen(top.series, top.volume)
                    Route.Audio -> AudiobooksScreen()
                    is Route.Listen -> ListenScreen(top.id)
                    Route.Lan -> LanScreen()
                    Route.LanTake -> LanTakeScreen()
                    Route.Notes -> NotesScreen()
                    Route.Training -> TrainingScreen()
                    Route.Rules -> RulesScreen()
                    Route.Dictionaries -> DictionariesScreen()
                    Route.Duplicates -> DuplicatesScreen()
                    Route.Checks -> ChecksScreen()
                    Route.Year -> YearScreen()
                    Route.Fandoms -> FandomsScreen()
                    Route.Habits -> HabitsScreen()
                    is Route.Settings -> SettingsPartScreen(top.part, top.find)
                    is Route.Read, is Route.Pair -> {}
                }
            }
        }
        val tab = (nav.stack.first() as? Route.Tab)?.index ?: 0
        val tabs = TABS.filter { it.index != AUTHOR_TODAY_TAB || settings.authorTodayTab }
        val news by app.dao.newItems().collectAsState(emptyList())
        val waiting = news.count { BookSites.of(it.url) == BookSite.AUTHOR_TODAY }
        // Значок на вкладке виден глазами, но сам себя не называет: число глав произносит TalkBack.
        val spoken = if (waiting > 0) pluralStringResource(R.plurals.new_chapters, waiting, waiting) else ""
        fun told(t: TabItem) = if (t.index == AUTHOR_TODAY_TAB && waiting > 0) Modifier.semantics { stateDescription = spoken } else Modifier
        val icon = @Composable { t: TabItem ->
            if (t.index == AUTHOR_TODAY_TAB && waiting > 0) BadgedBox({ Badge { Text(waiting.toString()) } }) { Icon(t.icon, null) } else Icon(t.icon, null)
        }
        if (LocalConfiguration.current.screenWidthDp >= 700) Row(Modifier.fillMaxSize()) {
            NavigationRail {
                tabs.forEach { t -> NavigationRailItem(tab == t.index, { nav.tab(t.index) }, { icon(t) }, told(t), label = { Text(stringResource(t.label)) }) }
            }
            Box(Modifier.weight(1f), Alignment.TopCenter) { Column(Modifier.widthIn(max = 900.dp)) { Box(Modifier.weight(1f)) { content() }; if (top !is Route.Listen) ListeningBar() } }
        } else Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { content() }
            if (top !is Route.Listen) ListeningBar()
            val colors = NavigationBarItemDefaults.colors(
                MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                tabs.forEach { t ->
                    NavigationBarItem(tab == t.index, { nav.tab(t.index) }, { icon(t) }, told(t), label = { Text(stringResource(t.label), maxLines = 1, softWrap = false, fontSize = 11.sp, letterSpacing = 0.sp) }, colors = colors)
                }
            }
        }
    }
}

/** Файл из проводника, ссылка из браузера, ярлык, виджет или уведомление. */
private suspend fun openIntent(context: Context, i: Intent, nav: Nav, snackbar: SnackbarHostState) {
    val app = context.app
    MainActivity.bookId(i)?.let { id -> if (app.dao.book(id) != null) nav.read(id); return }
    MainActivity.listenId(i)?.let { id -> if (app.dao.audioItem(id) != null && nav.top != Route.Listen(id)) nav.open(Route.Listen(id)); return }
    if (i.action == MainActivity.UPDATE) { nav.settings(SettingsPart.UPDATES); return }
    if (i.action == MainActivity.HABITS) { nav.tab(0); nav.open(Route.Habits); return }
    if (MainActivity.isContinue(i)) { app.continued()?.let { nav.read(it.id) }; return }
    val results: List<ImportResult> = when (i.action) {
        Intent.ACTION_VIEW -> i.data?.let { app.library.import(it) }
        Intent.ACTION_SEND -> {
            val stream = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
            val url = i.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("""https?://\S+""").find(it)?.value?.trimEnd('.', ',', ';', ')', '»', '"') }
            when {
                stream != null -> app.library.import(stream)
                url != null && UrlPolicy.normalize(url) != null -> {
                    if (!app.settings.data.first().network) { nav.tab(2); app.scope.launch { snackbar.showSnackbar(context.getString(R.string.network_off_hint)) }; return }
                    nav.tab(1)
                    // На этих сайтах файл берут на самой странице: открываем её вместо скачивания по главам.
                    if (BookSites.of(url)?.direct == false) nav.open(Route.Site(url)) else WebWorker.start(context, url)
                    return
                }
                else -> null
            }
        }
        else -> null
    } ?: return
    when (val only = results.singleOrNull()) {
        is ImportResult.Added -> nav.read(only.book.id)
        is ImportResult.Duplicate -> nav.read(only.book.id)
        else -> { nav.tab(1); snackbar.showSnackbar(importMessage(context, results)) }
    }
}
