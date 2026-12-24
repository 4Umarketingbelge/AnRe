package app.anre.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.anre.BuildConfig
import app.anre.R
import app.anre.app
import app.anre.core.DriveFolder
import app.anre.data.BadAddress
import app.anre.data.UpdateRejected
import app.anre.data.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Раздел «Обновление AnRe». */
@Composable
fun UpdateSettings() {
    val context = LocalContext.current
    val app = context.app
    val updater = remember { Updater.of(app) }
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    var linking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<String?>(null) }
    var news by remember { mutableStateOf("") }
    val failure by Updater.failure.collectAsState()
    LaunchedEffect(failure) { failure?.let { Updater.failure.value = null; state = context.getString(R.string.update_failed) + if (it.isEmpty()) "" else " ($it)" } }

    fun check() {
        if (busy) return
        busy = true
        app.scope.launch {
            try {
                state = context.getString(R.string.update_checking)
                val found = updater.check(s.updateFolder, s.betaUpdates)
                if (found == null) state = context.getString(R.string.update_none)
                else {
                    state = context.getString(R.string.update_loading, found.name) + if (found.notes.isEmpty()) "" else "\n\n" + found.notes
                    news = found.notes
                    val apk = updater.download(found)
                    if (!updater.allowed()) {
                        state = context.getString(R.string.update_allow)
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                    } else { state = context.getString(R.string.update_installing) + if (news.isEmpty()) "" else "\n\n" + news; updater.install(apk) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = updateMessage(context, e)
            } finally { busy = false }
        }
    }

    Hint(stringResource(R.string.updates_hint, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), Modifier.padding(horizontal = 20.dp))
    SwitchRow(stringResource(R.string.auto_update), s.autoUpdate, stringResource(R.string.auto_update_hint)) { on ->
        app.update { it.copy(autoUpdate = on) }
        if (on && !updater.allowed()) state = context.getString(R.string.update_allow)
    }
    SwitchRow(stringResource(R.string.beta_updates), s.betaUpdates, stringResource(R.string.beta_updates_hint), enabled = s.updateFolder.isBlank()) { on -> app.update { it.copy(betaUpdates = on) } }
    ActionRow(stringResource(R.string.update_folder), s.updateFolder.ifBlank { stringResource(R.string.update_folder_none) }) { linking = true }
    OutlinedButton(::check, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), enabled = !busy) { Text(stringResource(R.string.update_check)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
    state?.let { Hint(it, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }

    if (linking) InputDialog(stringResource(R.string.update_folder), s.updateFolder, stringResource(R.string.update_folder_label), onDismiss = { linking = false }) { link ->
        if (link.isBlank() || DriveFolder.id(link) != null) app.update { it.copy(updateFolder = link) }
        else app.scope.launch { snackbar.showSnackbar(context.getString(R.string.update_bad_link)) }
    }
}

private fun updateMessage(context: Context, e: Exception): String = when (e) {
    is BadAddress -> context.getString(R.string.update_bad_link)
    is UpdateRejected -> context.getString(if (e.closed) R.string.update_closed else R.string.update_foreign)
    else -> networkDetails(context, e)
}
