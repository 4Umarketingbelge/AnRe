package app.anre.ui

import app.anre.core.BookSites
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.core.CloudLink
import app.anre.data.CloudFolder
import kotlinx.coroutines.launch
import app.anre.data.HttpError
import app.anre.data.ImportResult
import app.anre.data.NotABook
import app.anre.work.WebWorker
import androidx.compose.ui.text.style.TextOverflow
import app.anre.LocalNav
import androidx.compose.material.icons.filled.Headphones
import app.anre.Route
import androidx.compose.material.icons.filled.Wifi

/** Выбор папки: доступ сохраняется, поэтому новые книги потом находятся одним касанием. */
@Composable
fun rememberFolderPicker(): () -> Unit {
    val context = LocalContext.current
    val app = context.app
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // Некоторые поставщики не дают постоянного доступа: книги всё равно добавятся сейчас.
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            app.update { it.copy(folders = (it.folders + uri.toString()).distinct()) }
            app.scan(listOf(uri))
        }
    }
    return { runCatching { launcher.launch(null) } }
}

/** «+ Добавить»: отдельные файлы или вся папка вместе с вложенными. */
@Composable
fun AddButton() {
    val files = rememberImporter()
    val folder = rememberFolderPicker()
    var open by remember { mutableStateOf(false) }
    var cloud by remember { mutableStateOf(false) }
    val nav = LocalNav.current
    Box {
        FilledTonalButton(
            { open = true }, contentPadding = PaddingValues(start = 16.dp, end = 18.dp),
            colors = ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), MaterialTheme.colorScheme.primary),
        ) {
            Icon(Icons.Default.Add, null, Modifier.size(20.dp))
            Text(stringResource(R.string.add), Modifier.padding(start = 6.dp))
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(stringResource(R.string.pick_files)) }, { open = false; files() }, leadingIcon = { Icon(Icons.Default.FileOpen, null) })
            DropdownMenuItem({ Text(stringResource(R.string.add_whole_folder)) }, { open = false; folder() }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) })
            DropdownMenuItem({ Text(stringResource(R.string.cloud_add)) }, { open = false; cloud = true }, leadingIcon = { Icon(Icons.Default.Cloud, null) })
            DropdownMenuItem({ Text(stringResource(R.string.lan)) }, { open = false; nav.open(Route.Lan) }, leadingIcon = { Icon(Icons.Default.Wifi, null) })
            DropdownMenuItem({ Text(stringResource(R.string.audiobooks)) }, { open = false; nav.open(Route.Audio) }, leadingIcon = { Icon(Icons.Default.Headphones, null) })
        }
    }
    if (cloud) CloudDialog { cloud = false }
}

/** Ссылка на папку Google Диска или Dropbox: книги скачаются вместе с вложенными папками. */
@Composable
fun CloudDialog(onDismiss: () -> Unit) {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    var link by remember { mutableStateOf("") }
    var network by remember { mutableStateOf(s.network) }
    val good = CloudLink.parse(link) != null
    AlertDialog(
        onDismiss, title = { Text(stringResource(R.string.cloud_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    link, { link = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.cloud_link)) }, singleLine = true, isError = link.isNotBlank() && !good,
                    supportingText = if (link.isNotBlank() && !good) ({ Text(stringResource(R.string.cloud_bad_link)) }) else null,
                )
                Hint(stringResource(R.string.cloud_hint))
                if (!s.network) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.allow_network), Modifier.weight(1f))
                    Switch(network, { network = it })
                }
            }
        },
        confirmButton = {
            TextButton({
                val url = link.trim()
                val key = CloudLink.parse(url)?.key
                onDismiss()
                app.scope.launch {
                    app.settings.updateData { o -> o.copy(network = true, clouds = if (o.clouds.any { CloudLink.parse(it.link)?.key == key }) o.clouds else o.clouds + CloudFolder(url)) }
                    app.scan(emptyList(), listOf(url))
                }
            }, enabled = good && network) { Text(stringResource(R.string.add)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Ход добавления книг. Работа не зависит от экрана: с вкладки можно уйти. */
@Composable
fun ScanBar() {
    WebBar()
    AudioBar()
    val app = LocalContext.current.app
    val scan by app.library.scan.collectAsState()
    val waiting by app.waiting.collectAsState(0)
    val keep = LocalSettings.current.keepCopies
    var details by remember { mutableStateOf(false) }
    val s = scan
    if (s == null) {
        if (waiting > 0 && keep) Hint(stringResource(R.string.preparing_left, waiting), Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        return
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = if (s.running) 12.dp else 0.dp), Arrangement.spacedBy(6.dp)) {
                Text(stringResource(if (s.running) R.string.scan_running else R.string.scan_done, s.seen), style = MaterialTheme.typography.bodyMedium)
                Hint(stringResource(R.string.scan_counts, s.added, s.duplicates))
                if (s.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (s.lostFolders > 0) Hint(stringResource(R.string.folder_lost))
                s.stopped?.let { Hint(networkDetails(LocalContext.current, it)) }
                if (s.failedCount > 0) TextButton({ details = true }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.scan_failed, s.failedCount)) }
            }
            if (!s.running) IconAction(Icons.Default.Close, R.string.close) { app.library.scanSeen() }
        }
    }
    if (details) AlertDialog(
        { details = false }, title = { Text(stringResource(R.string.scan_failed, s.failedCount)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(s.failed) { (name, why) -> Column { Text(name, style = MaterialTheme.typography.bodyMedium); Hint(stringResource(errorLabel(why))) } }
                if (s.failedCount > s.failed.size) item { Text("…", Modifier.width(24.dp)) }
            }
        },
        confirmButton = { TextButton({ details = false }) { Text(stringResource(R.string.close)) } },
    )
}

/** Ход скачивания по ссылке «Поделиться» и его итог. */
@Composable
fun WebBar() {
    val context = LocalContext.current
    val nav = LocalNav.current
    val state by context.app.sources.web.collectAsState()
    val w = state ?: return
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Text(w.title.ifEmpty { w.url }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val e = w.error
                when {
                    w.running -> {
                        Hint(if (w.total > 0) stringResource(R.string.web_chapter, w.done + 1, w.total) else if (w.done > 0) stringResource(R.string.web_chapters, w.done) else stringResource(R.string.web_looking))
                        if (w.total > 0) LinearProgressIndicator({ w.done.toFloat() / w.total }, Modifier.fillMaxWidth().padding(end = 12.dp)) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(end = 12.dp))
                    }
                    e != null -> {
                        Hint(if (e is HttpError && e.code in setOf(401, 403, 429, 503) || e is NotABook) stringResource(R.string.web_refused) else networkDetails(context, e))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            TextButton({ WebWorker.start(context, w.url) }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.retry)) }
                            if (BookSites.of(w.url) != null && nav.top !is Route.Site) TextButton({ context.app.sources.web.value = null; nav.open(Route.Site(w.url)) }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.site_open)) }
                        }
                    }
                    else -> {
                        val r = w.results.orEmpty()
                        Hint(importMessage(context, r))
                        val id = r.firstNotNullOfOrNull { (it as? ImportResult.Added)?.book?.id ?: (it as? ImportResult.Duplicate)?.book?.id }
                        if (id != null) TextButton({ context.app.sources.web.value = null; nav.read(id) }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.read)) }
                    }
                }
            }
            IconAction(Icons.Default.Close, if (w.running) R.string.stop else R.string.close) { WebWorker.stop(context) }
        }
    }
}
