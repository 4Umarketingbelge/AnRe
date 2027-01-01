package app.anre

import app.anre.data.SiteMarks
import java.io.IOException
import app.anre.data.ImportResult
import app.anre.core.BookError
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.datastore.core.DataStore
import androidx.work.Configuration
import app.anre.data.AnreDb
import app.anre.data.AppSettings
import app.anre.data.Backup
import app.anre.data.Book
import app.anre.data.BookFiles
import app.anre.data.Catalog
import app.anre.data.Cloud
import app.anre.data.Habits
import app.anre.data.Http
import app.anre.data.Library
import app.anre.data.MoonImport
import app.anre.data.Session
import app.anre.data.Sources
import app.anre.data.Updater
import app.anre.data.settingsStore
import app.anre.work.CheckWorker
import app.anre.work.CloudWorker
import app.anre.work.PrepareWorker
import app.anre.work.UpdateWorker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import app.anre.work.BackupWorker
import app.anre.tts.AudioBook
import app.anre.data.Dictionaries
import app.anre.data.Sync
import app.anre.data.Audiobooks
import app.anre.data.LanShare

open class AnreApp : Application(), Configuration.Provider {
    // WorkManager поднимается при первом обращении, а не на каждом запуске.
    override val workManagerConfiguration get() = Configuration.Builder().build()

    /** Работа, которая не должна обрываться вместе с экраном: импорт, сохранение позиции. */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e ->
            // Неудача одного действия — не повод закрывать приложение вместе с открытой книгой.
            CrashLog.write(this, e)
            Handler(Looper.getMainLooper()).post { Toast.makeText(this, getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
        },
    )

    val settings: DataStore<AppSettings> by lazy { settingsStore(this) }
    private val db by lazy { AnreDb.open(this) }
    val dao by lazy { db.dao() }
    val files by lazy { BookFiles(filesDir, cacheDir) }
    val library by lazy { Library(this, dao, files) { settings.data.first().autoFandom } }
    val dictionaries by lazy { Dictionaries(this) }
    val audio by lazy { AudioBook(this) }
    val lan by lazy { LanShare(this, library, scope) }
    val habits by lazy { Habits(this, scope) }
    val audiobooks by lazy { Audiobooks(this, library) }
    val http by lazy { Http(this, ::connect) { settings.data.first().network } }
    /** Проверки подставляют сюда готовые ответы вместо сети. */
    protected open fun connect(url: String) = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    val sources by lazy { Sources(library, http, SiteMarks(this)) { url -> runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull() } }
    val cloud by lazy {
        Cloud(library, http) { link, title -> settings.updateData { s -> s.copy(clouds = s.clouds.map { if (it.link == link) it.copy(title = title) else it }) } }
    }
    val catalog by lazy { Catalog(sources, scope, cacheDir) }
    val updater by lazy { Updater(this, Http(this) { true }) }
    val moon by lazy { MoonImport(this, library) }

    /** Общий на все экраны список. Пока книги готовятся в фоне, он меняется каждую секунду: перечитывать базу чаще нет смысла. */
    val books: Flow<List<Book>> by lazy { dao.books().conflate().transform { emit(it); delay(250) }.shareIn(scope, SharingStarted.WhileSubscribed(5_000), 1) }
    /** Сеансы для статистики, рун и героя: время над документами чтением книг не считается. */
    val sessions: Flow<List<Session>> by lazy {
        combine(books.map { l -> l.filter { it.isDocument }.mapTo(HashSet()) { it.id } }.distinctUntilChanged(), dao.sessions()) { papers, all -> if (papers.isEmpty()) all else all.filter { it.bookId !in papers } }
            .flowOn(Dispatchers.Default)
    }
    val waiting: Flow<Int> by lazy { dao.waiting() }
    val broken: Flow<Int> by lazy { dao.broken() }

    fun recognizeFandoms() { scope.launch { library.recognizeAll() } }
    fun prepare() = PrepareWorker.start(this)

    /** Ищет книги в папках и ставит их на полку; перенос в библиотеку продолжается в фоне. */
    fun scan(trees: List<Uri>, clouds: List<String> = emptyList()) {
        scope.launch {
            // По очереди: одновременно обход идёт только один.
            if (trees.isNotEmpty()) library.scanFolders(trees)
            if (clouds.isNotEmpty()) CloudWorker.start(this@AnreApp, clouds)
            if (settings.data.first().keepCopies) prepare()
        }
    }
    val backup by lazy { Backup(this, library, settings) }
    val sync by lazy { Sync(this, library, settings) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        scope.launch(Dispatchers.IO) {
            files.cleanUp()
            if (withGifts) addGifts()
            if (dao.nextToPrepare(0) != null || library.needsIndex()) PrepareWorker.start(this@AnreApp)
        }
        scope.launch {
            settings.data.map { Pair(it.autoUpdate, it.wifiOnly) }.distinctUntilChanged()
                .collect { (on, wifi) -> UpdateWorker.schedule(this@AnreApp, on, wifi) }
        }
        scope.launch {
            settings.data.map { Triple(it.network && it.backgroundChecks, it.wifiOnly, it.checkHours) }.distinctUntilChanged()
                .collect { (on, wifi, hours) -> CheckWorker.schedule(this@AnreApp, on, wifi, hours) }
        }
        scope.launch {
            settings.data.map { Pair(it.backupFolder, it.backupDays) }.distinctUntilChanged()
                .collect { (folder, days) -> BackupWorker.schedule(this@AnreApp, folder, days) }
        }
    }

    /** Пока приложение живо, шаги считаются без пробуждений. */
    fun wakeHabits() { scope.launch { habits.watch(); habits.tick() } }

    /** В проверках полка должна быть пустой, пока её не наполнит сама проверка. */
    protected open val withGifts = true

    /** Книги автора приложения ставятся на полку один раз: удалённые больше не возвращаются. В сборке без папки books делать нечего. */
    suspend fun addGifts() {
        val names = assets.list("books").orEmpty()
        if (names.isEmpty() || settings.data.first().giftsAdded) return
        // С конца: последней встаёт первая книга цикла, и среди новых она окажется впереди.
        val results = names.sortedDescending().flatMap { name ->
            val temp = files.temp()
            try {
                assets.open("books/$name").use { i -> temp.outputStream().use { i.copyTo(it) } }
                library.import(temp, name)
            } catch (e: IOException) { listOf(ImportResult.Failed(name, BookError.DAMAGED)) } finally { temp.delete() }
        }
        // Не хватило места — попробуем при следующем запуске; уже добавленные узнаются как дубликаты.
        if (results.none { it is ImportResult.Failed }) settings.updateData { it.copy(giftsAdded = true) }
    }

    suspend fun statsEnabled() = settings.data.first().stats

    fun update(change: (AppSettings) -> AppSettings) { scope.launch { settings.updateData { change(it) } } }
}

val Context.app: AnreApp get() = applicationContext as AnreApp
