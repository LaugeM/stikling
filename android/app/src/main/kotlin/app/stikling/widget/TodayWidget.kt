package app.stikling.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.view.isGone
import app.stikling.DisplayFormats
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.ClockStyle
import app.stikling.core.sync.latestSettings
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.reminders.ReminderNotification
import app.stikling.round.RoundRequest
import app.stikling.today.TodayUi
import app.stikling.today.TodayUiBuilder
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The short heading is shown when the long one does not fit on one line. */
internal data class WidgetState(
    val heading: String,
    val counts: String?,
    val action: String?,
    val shortHeading: String = heading,
    /** Explicit preference, or null when the user follows the phone's language. */
    val language: String? = null,
)

internal fun Context.emptyWidget() = WidgetState(getString(R.string.app_name), null, getString(R.string.widget_open))

/** In the app's own language, which can differ from the phone's. */
internal fun StiklingApplication.emptyWidget() = (this as Context).emptyWidget().copy(language = language)

private suspend fun StiklingApplication.readToday(owner: ActiveRecords, now: Instant, zone: TimeZone): WidgetState {
    val store = records.open()
    // A broadcast can be the first entry after a pull; no activity has to update PersonalLook first.
    val choices = SettingsReader(store.latestSettings(owner.person, zone)?.data)
    val wording = displayContext(choices.language)
    val formats = DisplayFormats(choices.choice("dates", DateStyle.entries) ?: DateStyle.DayFirst,
        choices.choice("clock", ClockStyle.entries) ?: ClockStyle.TwentyFourHour)
    val builder = TodayUiBuilder(wording.resources, wording.getString(R.string.today_language), formats)
    val short = builder.shortDate(now.toLocalDateTime(zone).date)
    return when (val today = builder.load(store, owner, zone, now, backupDays.read(owner.space), readRecords, includeLookBack = false)) {
        is TodayUi.Ready -> {
            val due = today.todo.firstOrNull { it.action?.round == RoundRequest.Due }
            val action = if (owner.canLog && due != null) {
                val count = due.rows.size
                wording.resources.getQuantityString(R.plurals.widget_check, count, count)
            } else null
            WidgetState(today.date, today.counts, action, short)
        }
        is TodayUi.FirstRun ->
            WidgetState(today.date, wording.getString(R.string.today_title), wording.getString(R.string.widget_open), short)
        else -> wording.emptyWidget()
    }.copy(language = choices.language)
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

/** Show the state on each copy, laid out for that copy's own size. */
internal fun WidgetState.show(context: Context, manager: AppWidgetManager, ids: IntArray) {
    for (id in ids) manager.updateAppWidget(id, views(context, manager.getAppWidgetOptions(id)))
}

/** A launcher that gives no size gets the layout as it is. */
internal fun WidgetState.views(context: Context, options: Bundle?): RemoteViews {
    val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
    val maxWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) ?: 0
    val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0
    val maxHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0
    if (minOf(minWidth, maxWidth, minHeight, maxHeight) <= 0) return views(context)
    val portrait = views(context, fit(context, minWidth, maxHeight))
    val landscape = views(context, fit(context, maxWidth, minHeight))
    return RemoteViews(landscape, portrait)
}

internal fun WidgetState.views(context: Context, fit: WidgetFit? = null) =
    RemoteViews(context.packageName, R.layout.today_widget).apply {
        val date = if (fit?.shortDate == true) shortHeading else heading
        val shownCounts = counts.takeIf { fit?.counts != false }
        setTextViewText(R.id.widget_date, date)
        setTextViewText(R.id.widget_counts, shownCounts)
        setViewVisibility(R.id.widget_counts, if (shownCounts == null) View.GONE else View.VISIBLE)
        setTextViewText(R.id.widget_action, action)
        setViewVisibility(R.id.widget_action, if (action == null) View.GONE else View.VISIBLE)
        if (fit != null) {
            setInt(R.id.widget_date, "setMaxLines", 2)
            setInt(R.id.widget_action, "setMaxLines", 2)
            fit.dateSize?.let { setTextViewTextSize(R.id.widget_date, TypedValue.COMPLEX_UNIT_PX, it) }
            fit.actionSize?.let { setTextViewTextSize(R.id.widget_action, TypedValue.COMPLEX_UNIT_PX, it) }
        }
        val wording = (context.applicationContext as? StiklingApplication)?.displayContext(language) ?: context
        val description = listOfNotNull(wording.getString(R.string.today), heading, counts, action).joinToString(". ")
        setContentDescription(R.id.widget_card, description)
        setOnClickPendingIntent(R.id.widget_card, ReminderNotification.openToday(context))
    }

/** What one size has room for. A text size is only set when the text must be smaller than usual. */
internal data class WidgetFit(
    val shortDate: Boolean,
    val counts: Boolean,
    val dateSize: Float? = null,
    val actionSize: Float? = null,
)

/**
 * Measure the real layout with the real text. The action and the date must be whole, so they get
 * smaller in a very small widget. The counts are only shown when they fit too.
 */
private fun WidgetState.fit(context: Context, widthDp: Int, heightDp: Int): WidgetFit {
    val density = context.resources.displayMetrics.density
    val width = (widthDp * density).roundToInt()
    val height = (heightDp * density).roundToInt()
    val card = LayoutInflater.from(context)
        .inflate(R.layout.today_widget, FrameLayout(context), false) as LinearLayout
    val date = card.findViewById<TextView>(R.id.widget_date)
    val summary = card.findViewById<TextView>(R.id.widget_counts)
    val button = card.findViewById<TextView>(R.id.widget_action)
    for (text in listOf(date, summary, button)) {
        // Without a limit, the line count shows what the text really needs.
        text.maxLines = Int.MAX_VALUE
        text.ellipsize = null
    }
    summary.text = counts
    button.text = action
    button.visibility = if (action == null) View.GONE else View.VISIBLE
    val dateSize = date.textSize
    val actionSize = button.textSize
    val room = width - card.paddingLeft - card.paddingRight

    fun measure() = card.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
    )

    fun TextView.wholeIn(lines: Int) =
        isGone ||
            lineCount <= lines && text.split(' ').all { paint.measureText(it) <= room }

    var scale = 1f
    while (true) {
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, dateSize * scale)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, actionSize * scale)
        val short = date.paint.measureText(heading) > room
        date.text = if (short) shortHeading else heading
        summary.visibility = View.GONE
        measure()
        val fits = card.measuredHeight <= height && date.wholeIn(2) && button.wholeIn(2)
        if (fits || scale <= SMALLEST_SCALE) {
            var showCounts = false
            if (fits && counts != null) {
                summary.visibility = View.VISIBLE
                measure()
                showCounts = card.measuredHeight <= height && summary.wholeIn(2)
            }
            return WidgetFit(
                short, showCounts,
                (dateSize * scale).takeIf { scale < 1f },
                (actionSize * scale).takeIf { scale < 1f },
            )
        }
        scale -= 0.05f
    }
}

private const val SMALLEST_SCALE = 0.5f
