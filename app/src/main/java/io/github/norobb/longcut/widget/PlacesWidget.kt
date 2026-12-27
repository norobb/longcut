package io.github.norobb.longcut.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import io.github.norobb.longcut.App
import io.github.norobb.longcut.MainActivity
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Suggestion
import io.github.norobb.longcut.data.suggestions
import io.github.norobb.longcut.nav.inAppLanguage
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.ui.search.label
import java.time.DayOfWeek
import java.time.LocalDateTime

const val ACTION_GO = "io.github.norobb.longcut.GO"
const val EXTRA_AT = "at"
const val EXTRA_NAME = "name"

private val ROWS = listOf(R.id.widget_place_1, R.id.widget_place_2, R.id.widget_place_3, R.id.widget_place_4)

/** Widget "Where to?": the likeliest destinations, one tap each. It is an ordinary home screen widget; a car that shows those shows it too. */
class PlacesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = manager.updateAppWidget(ids, placesViews(context))

    companion object {
        /** After a place was saved or a destination chosen. */
        fun refresh(ctx: Context) {
            val manager = AppWidgetManager.getInstance(ctx) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(ctx, PlacesWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, placesViews(ctx))
        }
    }
}

fun placesViews(base: Context): RemoteViews {
    val ctx = base.inAppLanguage()
    val store = (base.applicationContext as App).store
    val now = LocalDateTime.now()
    val list: List<Suggestion> = suggestions(
        store.spots(), store.favourites(), store.recents(), null, now.hour, now.dayOfWeek in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), ROWS.size,
    )
    return RemoteViews(base.packageName, R.layout.widget_places).apply {
        setTextViewText(R.id.widget_places_empty, ctx.getString(R.string.widget_places_empty))
        setViewVisibility(R.id.widget_places_empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
        ROWS.forEachIndexed { i, id ->
            val s = list.getOrNull(i)
            setViewVisibility(id, if (s == null) View.GONE else View.VISIBLE)
            if (s == null) return@forEachIndexed
            val name = s.spot?.let { ctx.getString(it.label) } ?: s.hit.named(ctx.resources).name
            setTextViewText(id, name)
            val go = Intent(base, MainActivity::class.java).setAction(ACTION_GO).putExtra(EXTRA_AT, s.hit.at.toDoubleArray()).putExtra(EXTRA_NAME, s.hit.name)
            setOnClickPendingIntent(id, PendingIntent.getActivity(base, 100 + i, go, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
    }
}
