package app.anre

import app.anre.work.UpdateWorker
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Сборка со страницы проекта следит за новыми версиями сама. */
suspend fun watchForUpdates(app: AnreApp) {
    app.settings.data.map { Pair(it.autoUpdate, it.wifiOnly) }.distinctUntilChanged()
        .collect { (on, wifi) -> UpdateWorker.schedule(app, on, wifi) }
}
