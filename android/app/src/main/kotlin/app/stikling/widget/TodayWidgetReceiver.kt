package app.stikling.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import java.time.ZonedDateTime

class TodayWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = TodayWidget()

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            MIDNIGHT, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> refresh(context)
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        TodayWidget.invalidate()
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // An inexact, non-waking alarm. Recalculate in local time for daylight saving changes.
        val now = ZonedDateTime.now()
        val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        context.getSystemService(AlarmManager::class.java)
            .set(AlarmManager.RTC, next.toInstant().toEpochMilli(), midnight(context))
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

        internal fun refresh(context: Context) {
            val receiver = ComponentName(context, TodayWidgetReceiver::class.java)
            val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(receiver)
            if (ids.isEmpty()) return
            context.sendBroadcast(
                Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(receiver)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids),
            )
        }
    }
}
