package app.stikling.reminders

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.stikling.StiklingApplication
import app.stikling.MainActivity
import app.stikling.R

/** The one notification a day: its channel, and posting it. */
internal object ReminderNotification {
    const val CHANNEL_ID = "daily"

    /** Set on the intent that opens the app from the notification, so the app can open on Today. */
    const val EXTRA_OPEN_TODAY = "app.stikling.OPEN_TODAY"

    // One id, so a new day's notification replaces yesterday's.
    private const val NOTIFICATION_ID = 1

    fun clear(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = context.getString(R.string.reminder_channel_detail) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** The notification and the widget both open Today without passing any collection data. */
    fun openToday(app: Context): PendingIntent {
        val open = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_OPEN_TODAY, true)
        return PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** The caller has checked that notifications are allowed. */
    @android.annotation.SuppressLint("MissingPermission")
    fun show(context: Context, text: String, test: Boolean = false, language: String? = null) {
        val app = context.applicationContext
        val words = if (language != null && app is StiklingApplication) app.displayContext(language) else app
        createChannel(words)
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(words.getString(R.string.reminder_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openToday(app))
            .build()
        NotificationManagerCompat.from(app).notify(if (test) "test" else null, NOTIFICATION_ID, notification)
    }
}
