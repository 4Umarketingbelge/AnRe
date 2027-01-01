package app.anre.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.data.Book
import app.anre.ui.Cover
import app.anre.ui.Hint
import app.anre.ui.LocalSettings
import app.anre.ui.Section
import app.anre.ui.opens
import app.anre.ui.percent

/** Название открытой книги в верхней строке. Касание показывает последние книги, чтобы перейти в другую, не выходя на главную. */
@Composable
fun BookSwitch(book: Book, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.clickable(onClickLabel = stringResource(R.string.switch_book), role = Role.Button, onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.Default.ArrowDropDown, null)
    }
}

/** Последние книги, кроме открытой: [open] — она или все тома, которые читают вместе с ней. */
@Composable
fun SwitchPanel(open: Set<String>, onClose: () -> Unit, onOpenBook: (String) -> Unit) = Sheet(onClose) {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    val books by app.books.collectAsState(null)
    val places = remember(books, s.joined, open) { books?.let { l -> readingNow(l, s, RECENT_PLACES + open.size).filter { it.book.id !in open }.take(RECENT_PLACES) } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Section(stringResource(R.string.switch_book))
        if (places?.isEmpty() == true) Hint(stringResource(R.string.switch_book_empty), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        places?.forEach { p ->
            val b = p.book
            Row(Modifier.fillMaxWidth().clickable { onClose(); onOpenBook(b.id) }.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Cover(b, Modifier.width(44.dp).opens(b.id))
                Column(Modifier.weight(1f)) {
                    Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (p.joined) Hint(stringResource(R.string.joined_place, b.series.trim(), p.number, p.volumes.size)) else if (b.author.isNotBlank()) Hint(b.author)
                }
                Text(percent(p.progress), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
