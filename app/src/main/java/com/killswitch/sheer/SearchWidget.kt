package com.killswitch.sheer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * The Home screen search bar. Tapping it opens Sheer with the address bar ready to type in; the plus opens a new private tab the same way.
 * It shows nothing from the browser (no history, no page), so there is nothing to update after it is placed.
 */
class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            try {
                val views = RemoteViews(context.packageName, R.layout.widget_search)
                views.setOnClickPendingIntent(R.id.widget_root, pending(context, ACTION_SEARCH, 1))
                views.setOnClickPendingIntent(R.id.widget_private, pending(context, ACTION_PRIVATE, 2))
                appWidgetManager.updateAppWidget(id, views)
            } catch (e: Throwable) { }
        }
    }

    companion object {
        const val ACTION_SEARCH = "com.killswitch.sheer.SEARCH"
        const val ACTION_PRIVATE = "com.killswitch.sheer.PRIVATE_TAB"

        private fun pending(c: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getActivity(
                c, code,
                Intent(c, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** Asks the launcher to offer placing the widget. False when this launcher cannot be asked (then the Widgets list of the Home screen does it). */
        fun requestPin(c: Context): Boolean = try {
            val m = AppWidgetManager.getInstance(c)
            m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(c, SearchWidget::class.java), null, null)
        } catch (e: Throwable) {
            false
        }
    }
}
