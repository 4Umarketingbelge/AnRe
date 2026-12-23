package app.anrune

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.work.Configuration
import app.anrune.data.AnRuneDb
import app.anrune.data.AppSettings
import app.anrune.data.Backup
import app.anrune.data.BookFiles
import app.anrune.data.Http
import app.anrune.data.Library
import app.anrune.data.Sources
import app.anrune.data.settingsStore
import app.anrune.work.CheckWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AnRuneApp : Application(), Configuration.Provider {
    // WorkManager поднимается при первом обращении, а не на каждом запуске.
    override val workManagerConfiguration get() = Configuration.Builder().build()

    /** Работа, которая не должна обрываться вместе с экраном: импорт, сохранение позиции. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings: DataStore<AppSettings> by lazy { settingsStore(this) }
    private val db by lazy { AnRuneDb.open(this) }
    val dao by lazy { db.dao() }
    val files by lazy { BookFiles(filesDir, cacheDir) }
    val library by lazy { Library(this, dao, files) }
    val http by lazy { Http(this) { settings.data.first().network } }
    val sources by lazy { Sources(library, http) }
    val backup by lazy { Backup(this, library, settings) }

    override fun onCreate() {
        super.onCreate()
        scope.launch(Dispatchers.IO) { files.cleanUp() }
        scope.launch {
            settings.data.map { Triple(it.network && it.backgroundChecks, it.wifiOnly, it.checkHours) }.distinctUntilChanged()
                .collect { (on, wifi, hours) -> CheckWorker.schedule(this@AnRuneApp, on, wifi, hours) }
        }
    }

    suspend fun statsEnabled() = settings.data.first().stats

    fun update(change: (AppSettings) -> AppSettings) { scope.launch { settings.updateData { change(it) } } }
}

val Context.app: AnRuneApp get() = applicationContext as AnRuneApp
