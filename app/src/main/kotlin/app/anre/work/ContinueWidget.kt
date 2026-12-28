package app.anre.work

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.data.Book
import app.anre.reader.continued
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import android.os.Bundle
import android.view.View
import app.anre.ui.quoteOfDay

class ContinueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.app.scope.launch { try { refresh(context) } finally { pending?.finish() } }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) = onUpdate(context, manager, intArrayOf(id))

    companion object {
        /** Обновляет виджет и ярлык последней книги. При включённой блокировке название не показывается. */
        suspend fun refresh(context: Context) {
            val app = context.app
            val locked = app.settings.data.first().lock
            val book = app.continued()
            val hidden = book == null || locked
            val quote = if (locked) null else quoteOfDay(app.dao.highlights().first())?.quote?.trim()
            val manager = AppWidgetManager.getInstance(context)
            val name = ComponentName(context, ContinueWidget::class.java)
            val intent = MainActivity.continueIntent(context)
            for (id in manager?.getAppWidgetIds(name) ?: intArrayOf()) {
                val views = RemoteViews(context.packageName, R.layout.widget_continue)
                views.setTextViewText(R.id.widget_title, if (hidden) context.getString(R.string.app_name) else book!!.title)
                views.setTextViewText(R.id.widget_info, if (hidden) context.getString(R.string.continue_reading) else info(book!!))
                // Цитате нужно место: она появляется, когда виджет растянут вниз.
                val height = manager!!.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0
                val lines = (height - 72) / 19
                views.setViewVisibility(R.id.widget_quote, if (quote != null && lines > 0) View.VISIBLE else View.GONE)
                if (quote != null && lines > 0) { views.setTextViewText(R.id.widget_quote, "«$quote»"); views.setInt(R.id.widget_quote, "setMaxLines", lines.coerceAtMost(10)) }
                views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 7, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                manager.updateAppWidget(id, views)
            }
            if (book == null) ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            else ShortcutManagerCompat.setDynamicShortcuts(
                context,
                listOf(
                    ShortcutInfoCompat.Builder(context, "continue").setShortLabel(if (locked) context.getString(R.string.continue_reading) else book.title.take(40).ifBlank { "AnRe" })
                        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).setIntent(intent).build(),
                ),
            )
        }

        private fun info(b: Book) = listOf("${(b.progress * 100).toInt()}%", b.chapterTitle.ifBlank { b.author }).filter { it.isNotBlank() }.joinToString(" · ")
    }
}
