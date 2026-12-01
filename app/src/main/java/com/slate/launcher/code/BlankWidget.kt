package com.slate.launcher.code

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import com.slate.launcher.R

/**
 * Fully transparent, empty widget. Placed under the lock-screen clock it acts as a spacer that
 * pushes the notification stack further down the screen.
 */
class BlankWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_blank)
        ids.forEach { manager.updateAppWidget(it, views) }
    }
}
