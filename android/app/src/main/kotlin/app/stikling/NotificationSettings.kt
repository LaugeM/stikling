package app.stikling

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.Weekday
import app.stikling.core.reminders.DailyReminder
import app.stikling.reminders.ReminderController
import app.stikling.settings.OneOf
import app.stikling.settings.SettingSwitch
import app.stikling.settings.SettingsHeading
import app.stikling.settings.WeekdayChips
import app.stikling.settings.shortName
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalTime

/** What the Notifications section shows. The time and days come from the synced settings, on/off from this device. */
internal data class NotificationSettingsUi(
    val on: Boolean = false,
    val needsSync: Boolean = false,
    val time: LocalTime = LocalTime(8, 0),
    val days: NotifyDays = NotifyDays.EveryDay,
    val weekdays: Set<Weekday> = emptySet(),
    val roundDays: List<Weekday> = emptyList(),
)

internal class NotificationSettingsViewModel(application: Application, active: ActiveRecords) : AndroidViewModel(application) {
    private val controller = ReminderController(application, active = active)
    private val mutableState = MutableStateFlow<NotificationSettingsUi?>(null)
    val state: StateFlow<NotificationSettingsUi?> = mutableState.asStateFlow()

    private val changes = Mutex()

    init {
        refresh()
    }

    /** Reads the settings again, e.g. after a sync or when the screen comes back. */
    fun refresh() = save {}

    fun turnOn() = save { controller.turnOn() }
    fun turnOff() = save { controller.turnOff() }
    fun setTime(time: LocalTime) = save { controller.setTime(time) }
    fun setDays(days: NotifyDays) = save { controller.setDays(days) }

    // One day at a time against what is stored, as the screen may not show the tap before this one yet
    fun setWeekday(day: Weekday, picked: Boolean) = save {
        val days = controller.settings().notifyWeekdays.orEmpty().toSet()
        controller.setWeekdays(if (picked) days + day else days - day)
    }

    // Then reads back what was saved, so the screen shows the stored values. Changes run one at a time in the order
    // they were made, so a slow turn on can't finish after a later turn off.
    private fun save(change: suspend () -> Unit) {
        viewModelScope.launch {
            changes.withLock {
                try {
                    change()
                    val settings = controller.settings()
                    mutableState.value = NotificationSettingsUi(
                        on = controller.isOn,
                        time = DailyReminder.time(settings),
                        days = settings.notifyOn,
                        weekdays = settings.notifyWeekdays.orEmpty().toSet(),
                        roundDays = settings.roundDays.orEmpty(),
                    )
                } catch (_: SettingsUnavailableException) {
                    mutableState.value = mutableState.value?.copy(needsSync = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Only the type: a message can quote a record.
                    Log.e(TAG, "The notification settings could not be read or saved: ${e.javaClass.name}")
                }
            }
        }
    }

    private companion object {
        const val TAG = "NotificationSettings"
    }
}

/** Whether Android lets Stikling post notifications now. */
internal fun notificationsAllowed(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun needsPermission(context: Context) =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

@Composable
internal fun NotificationSettings(
    state: NotificationSettingsUi,
    allowed: Boolean,
    onTurnOn: () -> Unit,
    onTurnOff: () -> Unit,
    onTime: (LocalTime) -> Unit,
    onDays: (NotifyDays) -> Unit,
    onWeekday: (Weekday, Boolean) -> Unit,
    onAllowedChanged: () -> Unit,
) {
    val context = LocalContext.current
    // Set when Android answers no, so the screen says where to allow them instead of asking again.
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onAllowedChanged()
        if (granted) onTurnOn() else refused = true
    }
    val blocked = (state.on && !allowed) || refused && !allowed

    SettingsHeading(R.string.notifications)
    // The switch and what went wrong with it, kept together so a new message is read out
    Column {
        SettingSwitch(R.string.notify_daily, if (state.on) R.string.notify_on_hint else R.string.notify_intro, state.on) { on ->
            when {
                !on -> onTurnOff()
                needsPermission(context) -> ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> onTurnOn()
            }
        }
        Announced {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.needsSync) {
                    Text(
                        stringResource(R.string.notify_needs_sync),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (blocked) {
                    Text(
                        stringResource(R.string.notify_blocked),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
    if (blocked) {
        OutlineButton(
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
            shape = ButtonDefaults.outlinedShape,
        ) { Text(stringResource(R.string.notify_open_settings)) }
    }
    if (!state.on) return

    if (allowed) {
        val sample = stringResource(R.string.notify_sample)
        OutlineButton(
            onClick = {
                if (notificationsAllowed(context)) {
                    try {
                        app.stikling.reminders.ReminderNotification.show(context, sample, test = true)
                    } catch (_: SecurityException) {
                        onAllowedChanged()
                    }
                } else onAllowedChanged()
            },
            shape = ButtonDefaults.outlinedShape,
        ) { Text(stringResource(R.string.notify_test)) }
    }
    TimeMenu(state.time, onTime)

    val options = buildList {
        add(NotifyDays.EveryDay to R.string.notify_every_day)
        // As on the web: Round days is only offered once there are round days, unless it is already picked.
        if (state.roundDays.isNotEmpty() || state.days == NotifyDays.RoundDays) add(NotifyDays.RoundDays to R.string.notify_round_days)
        add(NotifyDays.Picked to R.string.notify_pick_days)
    }
    OneOf(stringResource(R.string.notify_days), options.map { (days, label) -> days to stringResource(label) }, state.days, onDays)
    val locale = Locale.forLanguageTag(stringResource(R.string.today_language))
    when (state.days) {
        NotifyDays.Picked -> {
            WeekdayChips(state.weekdays, stringResource(R.string.notify_days_group), onWeekday)
            if (state.weekdays.isEmpty()) Hint(stringResource(R.string.notify_no_day_picked))
        }
        NotifyDays.RoundDays -> Hint(
            // Danish short names end with a full stop, and the sentence has its own
            stringResource(R.string.notify_your_round_days, state.roundDays.joinToString(", ") { it.shortName(locale) }.removeSuffix(".")),
        )
        NotifyDays.EveryDay -> Unit
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The quarter hours, as the web's select offers them, in the chosen 12 or 24 hour style. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeMenu(time: LocalTime, onTime: (LocalTime) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val pattern = displayFormats.timePattern
    val format = remember(locale, pattern) { java.text.SimpleDateFormat(pattern, locale) }
    fun label(value: LocalTime): String {
        val calendar = Calendar.getInstance().apply {
            clear()
            set(Calendar.HOUR_OF_DAY, value.hour)
            set(Calendar.MINUTE, value.minute)
        }
        return format.format(calendar.time)
    }
    var open by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val row = with(LocalDensity.current) { 48.dp.roundToPx() }
    // The menu opens at the chosen time, with two earlier ones above it
    LaunchedEffect(open) {
        if (open) scroll.scrollTo(row * maxOf(0, time.hour * 4 + time.minute / 15 - 2))
    }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = label(time),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(R.string.notify_time)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, scrollState = scroll) {
            for (index in 0 until 96) {
                val option = LocalTime(index / 4, index % 4 * 15)
                PickedItem(label(option), option == time) {
                    open = false
                    if (option != time) onTime(option)
                }
            }
        }
    }
}
