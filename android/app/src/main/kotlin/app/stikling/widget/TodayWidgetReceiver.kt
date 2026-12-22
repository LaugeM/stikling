package app.stikling.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import app.stikling.StiklingApplication
import app.stikling.reminders.reminderScope
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class TodayWidgetReceiver : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            MIDNIGHT, Intent.ACTION_LOCALE_CHANGED -> refresh(context, clear = false)
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext as StiklingApplication
        // What Today shows changes with the records and the date, so the widget needs no updates in
        // between. This alarm does not wake the phone. The length of a local day can change.
        val now = ZonedDateTime.now()
        val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        app.getSystemService(AlarmManager::class.java)
            .set(AlarmManager.RTC, next.toInstant().toEpochMilli(), midnight(app))

        val result: PendingResult? = goAsync()
        reminderScope.launch {
            try {
                withTimeoutOrNull(9_000) {
                    updateTodayWidgets(app) { it.show(app, manager, ids) }
                } ?: app.emptyWidget().show(app, manager, ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TodayWidget", "Could not update the widget: ${e.javaClass.name}")
            } finally {
                result?.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        onUpdate(context, manager, intArrayOf(id))
    }

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(midnight(context))
    }

    private fun midnight(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, TodayWidgetReceiver::class.java).setAction(MIDNIGHT),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val MIDNIGHT = "app.stikling.WIDGET_MIDNIGHT"

        internal fun refresh(context: Context, clear: Boolean) {
            try {
                val receiver = ComponentName(context, TodayWidgetReceiver::class.java)
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(receiver)
                if (ids.isEmpty()) return
                if (clear) context.emptyWidget().show(context, manager, ids)
                context.sendBroadcast(
                    Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(receiver)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids),
                )
            } catch (e: Exception) {
                // A launcher failure must not stop sign-out or sync.
                Log.w("TodayWidget", "Could not refresh the widget: ${e.javaClass.name}")
            }
        }
    }
}
