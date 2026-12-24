package app.anre.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.anre.R
import app.anre.app
import app.anre.data.Book
import app.anre.work.AudioWorker
import kotlinx.coroutines.launch

/** Кнопка «Сохранить в аудиофайл»: глава или вся книга в папку читателя. */
@Composable
fun SaveAudio(book: Book, chapter: Int) {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    var asking by remember { mutableStateOf(false) }
    val state by app.audio.state.collectAsState()
    OutlinedButton({ asking = true }, Modifier.padding(horizontal = 20.dp), enabled = state?.running != true) { Text(stringResource(R.string.audio_save)) }
    AudioBar()
    if (!asking) return
    fun start(all: Boolean) { asking = false; if (all) AudioWorker.start(context, book.id, 0, book.chapters - 1) else AudioWorker.start(context, book.id, chapter, chapter) }
    var after by remember { mutableStateOf<Boolean?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.scope.launch {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            app.settings.updateData { it.copy(audioFolder = uri.toString()) }
            after?.let(::start)
        }
    }
    fun go(all: Boolean) { if (s.audioFolder.isEmpty()) { after = all; runCatching { pick.launch(null) } } else start(all) }
    // Речь — около 150 слов в минуту, час звука занимает примерно 30 МБ.
    val minutes = (book.words / 150f / s.ttsRate).toInt().coerceAtLeast(1)
    AlertDialog(
        { asking = false }, title = { Text(stringResource(R.string.audio_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.audio_text, duration(minutes), (minutes / 2).coerceAtLeast(1)))
                if (s.audioFolder.isNotEmpty()) {
                    Hint(s.audioFolder.toUri().lastPathSegment.orEmpty().substringAfterLast(':'))
                    TextButton({ after = null; runCatching { pick.launch(s.audioFolder.toUri()) } }) { Text(stringResource(R.string.other_folder)) }
                }
            }
        },
        confirmButton = { TextButton({ go(true) }) { Text(stringResource(R.string.audio_book)) } },
        dismissButton = { TextButton({ go(false) }) { Text(stringResource(R.string.audio_chapter)) } },
    )
}

/** Ход записи и её итог. */
@Composable
fun AudioBar() {
    val context = LocalContext.current
    val state by context.app.audio.state.collectAsState()
    val a = state ?: return
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Text(a.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Hint(when {
                    a.error -> stringResource(R.string.audio_failed)
                    a.done -> stringResource(R.string.audio_done, a.saved)
                    else -> stringResource(R.string.audio_progress, a.chapter - a.from + 1, a.to - a.from + 1)
                })
                if (a.running) LinearProgressIndicator({ a.progress }, Modifier.fillMaxWidth())
            }
            IconAction(Icons.Default.Close, if (a.running) R.string.stop else R.string.close) { if (a.running) AudioWorker.stop(context) else context.app.audio.state.value = null }
        }
    }
}
