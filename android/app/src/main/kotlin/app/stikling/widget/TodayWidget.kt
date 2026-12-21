package app.stikling.widget

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.material3.ColorProviders
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.stikling.Dark
import app.stikling.Light
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.reminders.ReminderNotification
import app.stikling.round.RoundRequest
import app.stikling.today.TodayUi
import app.stikling.today.TodayUiBuilder
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal data class WidgetState(val heading: String, val counts: String?, val button: String?)

internal suspend fun widgetState(
    app: StiklingApplication,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault(),
): WidgetState = withContext(Dispatchers.Default) {
    val empty = WidgetState(app.getString(R.string.app_name), null, app.getString(R.string.widget_open))
    val active = app.sync.cachedForReminder() ?: return@withContext empty
    try {
        val builder = TodayUiBuilder(app.resources, app.getString(R.string.today_language))
        val today = builder.load(app.records.open(), active, zone, now)
        // A sign-out or a change of role can happen while Today is loading.
        if (app.sync.state.value.active != active) return@withContext empty
        when (today) {
            is TodayUi.Ready -> {
                val due = active.canRound && today.todo.any { it.action?.round == RoundRequest.Due }
                WidgetState(today.date, today.counts, if (due) app.getString(R.string.widget_start_round) else null)
            }
            is TodayUi.FirstRun -> WidgetState(today.date, null, empty.button)
            else -> empty
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("TodayWidget", "Could not read Today: ${e.javaClass.name}")
        empty
    }
}

class TodayWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as StiklingApplication
        // Glance keeps a composition alive briefly. An update during that time doesn't restart it.
        val revision = updates.value
        val initial = widgetState(app)
        val changes = updates.dropWhile { it == revision }.map { widgetState(app) }
        provideContent {
            val state by changes.collectAsState(initial)
            GlanceTheme(colors = colors) { Content(state) }
        }
    }

    companion object {
        private val colors = ColorProviders(Light, Dark)
        private val updates = MutableStateFlow(0L)

        internal fun invalidate() = updates.update { it + 1 }
    }
}

@Composable
private fun Content(state: WidgetState) {
    val context = LocalContext.current
    val open = actionStartActivity(ReminderNotification.todayIntent(context))
    val colors = GlanceTheme.colors
    val description = listOfNotNull(context.getString(R.string.today), state.heading, state.counts).joinToString(". ")
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(16.dp)
            .background(colors.surface).clickable(open).padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics { contentDescription = description },
    ) {
        Column(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.heading,
                style = TextStyle(color = colors.secondary, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                maxLines = 2,
            )
            state.counts?.let {
                Text(it, style = TextStyle(color = colors.onSurface, fontSize = 13.sp))
            }
        }
        state.button?.let { label ->
            Button(
                text = label,
                onClick = open,
                modifier = GlanceModifier.fillMaxWidth().height(48.dp).padding(4.dp)
                    .semantics { contentDescription = label },
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                maxLines = 2,
            )
        }
    }
}
