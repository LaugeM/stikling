package app.stikling.widget

import android.content.Context
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.reminders.ReminderNotification
import app.stikling.round.RoundRequest
import app.stikling.today.TodayUi
import app.stikling.today.TodayUiBuilder
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

internal data class WidgetState(val heading: String, val counts: String?, val action: String?)

internal fun Context.emptyWidget() = WidgetState(getString(R.string.app_name), null, getString(R.string.widget_open))

private suspend fun StiklingApplication.readToday(owner: ActiveRecords, now: Instant, zone: TimeZone): WidgetState {
    val builder = TodayUiBuilder(resources, getString(R.string.today_language))
    return when (val today = builder.load(records.open(), owner, zone, now, backupDays.read(owner.space))) {
        is TodayUi.Ready -> {
            val due = today.todo.firstOrNull { it.action?.round == RoundRequest.Due }
            val action = if (owner.canRound && due != null) {
                val count = due.rows.size
                resources.getQuantityString(R.plurals.widget_check, count, count)
            } else null
            WidgetState(today.date, today.counts, action)
        }
        is TodayUi.FirstRun -> WidgetState(today.date, getString(R.string.today_title), getString(R.string.widget_open))
        else -> emptyWidget()
    }
}

// Read once for all copies. A slower read must never replace a newer one.
private val updates = Mutex()

internal suspend fun updateTodayWidgets(
    app: StiklingApplication,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault(),
    show: (WidgetState) -> Unit,
) = updates.withLock {
    val owner = app.sync.cachedForReminder()
    if (owner == null) {
        show(app.emptyWidget())
        return@withLock
    }
    val state = try {
        app.readToday(owner, now, zone)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("TodayWidget", "Could not read Today: ${e.javaClass.name}")
        app.emptyWidget()
    }
    currentCoroutineContext().ensureActive()
    // Send to the launcher under the same lock that clears the widget on a switch.
    app.sync.ifCurrent(owner) { show(state) }
}

internal fun WidgetState.views(context: Context) = RemoteViews(context.packageName, R.layout.today_widget).apply {
    setTextViewText(R.id.widget_date, heading)
    setTextViewText(R.id.widget_counts, counts)
    setViewVisibility(R.id.widget_counts, if (counts == null) View.GONE else View.VISIBLE)
    setTextViewText(R.id.widget_action, action)
    setViewVisibility(R.id.widget_action, if (action == null) View.GONE else View.VISIBLE)
    val description = listOfNotNull(context.getString(R.string.today), heading, counts, action).joinToString(". ")
    setContentDescription(R.id.widget_card, description)
    setOnClickPendingIntent(R.id.widget_card, ReminderNotification.openToday(context))
}
