package app.ironlog.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import app.ironlog.MainActivity
import app.ironlog.R
import app.ironlog.data.repo.QuickInfo
import app.ironlog.data.repo.QuickStart
import app.ironlog.di.AppScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun quickStart(): QuickStart

    @AppScope
    fun appScope(): CoroutineScope
}

/**
 * Home-screen widget "Next: Legs · Start" (M5). Plain RemoteViews, no extra library. The whole widget opens the
 * app; the button starts the next day (or resumes what's in progress) through [MainActivity].
 * Kept up to date by [WidgetRefresher] while the app runs, and by the system's update calls otherwise.
 */
class NextWorkoutWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val pending = goAsync()
        ep.appScope().launch {
            try {
                push(context, ep.quickStart().info())
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NextWorkoutWidget::class.java))

        fun push(context: Context, info: QuickInfo) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val views = RemoteViews(context.packageName, R.layout.widget_next_workout).apply {
                setTextViewText(R.id.widget_title, info.title)
                setTextViewText(R.id.widget_subtitle, info.subtitle)
                setOnClickPendingIntent(R.id.widget_root, intent(context, start = false))
                if (info.button != null) {
                    setViewVisibility(R.id.widget_button, View.VISIBLE)
                    setTextViewText(R.id.widget_button, info.button)
                    setOnClickPendingIntent(R.id.widget_button, intent(context, start = true))
                } else {
                    setViewVisibility(R.id.widget_button, View.GONE)
                }
            }
            AppWidgetManager.getInstance(context).updateAppWidget(ids, views)
        }

        private fun intent(context: Context, start: Boolean): PendingIntent {
            val i = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_START_NEXT, start)
            return PendingIntent.getActivity(
                context,
                if (start) 1 else 0,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }
}
