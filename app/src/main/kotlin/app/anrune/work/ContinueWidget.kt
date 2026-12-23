package app.anrune.work

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.anrune.MainActivity
import app.anrune.R
import app.anrune.app
import app.anrune.data.Book
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ContinueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.app.scope.launch { try { refresh(context) } finally { pending.finish() } }
    }

    companion object {
        /** Обновляет виджет и ярлык последней книги. При включённой блокировке название не показывается. */
        suspend fun refresh(context: Context) {
            val app = context.app
            val locked = app.settings.data.first().lock
            val book = app.dao.lastOpened()
            val views = RemoteViews(context.packageName, R.layout.widget_continue)
            val hidden = book == null || locked
            views.setTextViewText(R.id.widget_title, if (hidden) context.getString(R.string.app_name) else book!!.title)
            views.setTextViewText(R.id.widget_info, if (hidden) context.getString(R.string.continue_reading) else info(book!!))
            val intent = MainActivity.continueIntent(context)
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 7, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            AppWidgetManager.getInstance(context)?.updateAppWidget(ComponentName(context, ContinueWidget::class.java), views)
            if (book == null) ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            else ShortcutManagerCompat.setDynamicShortcuts(
                context,
                listOf(
                    ShortcutInfoCompat.Builder(context, "continue").setShortLabel(if (locked) context.getString(R.string.continue_reading) else book.title.take(40).ifBlank { "AnRune" })
                        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).setIntent(intent).build(),
                ),
            )
        }

        private fun info(b: Book) = listOf("${(b.progress * 100).toInt()}%", b.chapterTitle.ifBlank { b.author }).filter { it.isNotBlank() }.joinToString(" · ")
    }
}
