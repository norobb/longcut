package io.github.norobb.longcut.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.SizeF
import android.widget.RemoteViews
import io.github.norobb.longcut.MainActivity
import io.github.norobb.longcut.R

const val ACTION_ROUND = "io.github.norobb.longcut.ROUND"
const val EXTRA_MINUTES = "min"

private val BUTTONS = listOf(30 to R.id.widget_30, 60 to R.id.widget_60, 90 to R.id.widget_90)
val ROUND_MINUTES = BUTTONS.map { it.first }

/** Widget „Einfach raus“: one button per duration. */
class RoundWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // From Android 12 the system chooses by size itself; before that the row of buttons fits every size.
        val views = if (Build.VERSION.SDK_INT >= 31) RemoteViews(
            mapOf(
                SizeF(100f, 40f) to roundViews(context, R.layout.widget_row),
                SizeF(180f, 100f) to roundViews(context, R.layout.widget_full),
                SizeF(100f, 180f) to roundViews(context, R.layout.widget_column),
            ),
        ) else roundViews(context, R.layout.widget_row)
        manager.updateAppWidget(ids, views)
    }
}

fun roundViews(context: Context, layout: Int) = RemoteViews(context.packageName, layout).apply {
    for ((min, id) in BUTTONS) {
        setContentDescription(id, context.getString(R.string.widget_round, min))
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_ROUND).putExtra(EXTRA_MINUTES, min)
        // The request code keeps the three targets apart.
        setOnClickPendingIntent(id, PendingIntent.getActivity(context, min, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }
}
