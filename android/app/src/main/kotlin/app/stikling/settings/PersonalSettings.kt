package app.stikling.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.stikling.Announced
import app.stikling.R
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.core.settings.TemperatureUnit
import app.stikling.core.settings.cmFromPotInput
import app.stikling.core.settings.potWarningText
import app.stikling.core.today.RecordWrite
import app.stikling.plantform.Dropdown
import app.stikling.plantform.TextBox
import app.stikling.rooms.Hint
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate

/** The person's settings as they are stored, and the way to change one of them. */
internal class PersonalSettings(
    val ui: PersonalSettingsUi,
    private val change: (PersonalSetting, String?, SettingsWrites.(LocalDate) -> RecordWrite) -> Unit,
) {
    fun choose(setting: PersonalSetting, typed: String? = null, pick: SettingsWrites.(LocalDate) -> RecordWrite) =
        change(setting, typed, pick)
}

@Composable
internal fun UnitSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    val focus = LocalFocusManager.current
    settings.Control(PersonalSetting.Lengths) {
        OneOf(
            stringResource(R.string.synced_settings_lengths),
            listOf(
                LengthUnit.Centimetres to stringResource(R.string.synced_settings_lengths_centimetres),
                LengthUnit.Inches to stringResource(R.string.synced_settings_lengths_inches),
            ),
            page.lengths,
        ) { unit ->
            // A pot width that is being typed is in the old unit, so it is saved first
            focus.clearFocus()
            settings.choose(PersonalSetting.Lengths) { setLengths(unit) }
        }
    }
    settings.Control(PersonalSetting.Temperatures) {
        OneOf(
            stringResource(R.string.synced_settings_temperature),
            listOf(
                TemperatureUnit.Celsius to stringResource(R.string.synced_settings_temperature_celsius),
                TemperatureUnit.Fahrenheit to stringResource(R.string.synced_settings_temperature_fahrenheit),
            ),
            page.temperatures,
        ) { unit -> settings.choose(PersonalSetting.Temperatures) { setTemperatures(unit) } }
    }
}

@Composable
internal fun TodaySettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    SettingsHeading(R.string.today)
    settings.Flag(PersonalSetting.PhotoReminder, R.string.synced_settings_photo_reminder,
        R.string.synced_settings_photo_reminder_hint, page.photoReminder) { setPhotoReminder(it) }
    settings.Flag(PersonalSetting.GoodMonthsLine, R.string.synced_settings_good_months_line,
        R.string.synced_settings_good_months_line_hint, page.goodMonthsLine) { setGoodMonthsLine(it) }
    settings.Flag(PersonalSetting.StocktakeReminder, R.string.synced_settings_stocktake_reminder,
        R.string.synced_settings_stocktake_reminder_hint, page.stocktakeReminder) { setStocktakeReminder(it) }
    page.promisesOnToday?.let { on ->
        settings.Flag(PersonalSetting.PromisesOnToday, R.string.synced_settings_promises_on_today,
            R.string.synced_settings_promises_on_today_hint, on) { setPromisesOnToday(it) }
    }
    settings.Flag(PersonalSetting.WateringReminder, R.string.synced_settings_watering_reminder,
        R.string.synced_settings_watering_reminder_hint, page.wateringReminder) { setWateringReminder(it) }
    settings.Control(PersonalSetting.OuterPot) {
        val minutes = page.outerPotMinutes
        SettingSwitch(R.string.synced_settings_empty_outer_pot, R.string.synced_settings_empty_outer_pot_hint, minutes > 0) { on ->
            settings.choose(PersonalSetting.OuterPot) {
                setEmptyOuterPotMinutes(if (on) SyncedSettingsPage.OUTER_POT_MINUTES else 0)
            }
        }
        // A wait picked on the web that isn't one of these is still shown
        if (minutes > 0) Dropdown(
            stringResource(R.string.synced_settings_empty_outer_pot_wait), minutes.toString(),
            (SyncedSettingsPage.outerPotChoices + minutes).distinct().sorted().map { it.toString() to wait(it) },
        ) { picked ->
            val wait = picked?.toIntOrNull()
            if (wait != null && wait != minutes) settings.choose(PersonalSetting.OuterPot) { setEmptyOuterPotMinutes(wait) }
        }
    }
    settings.Flag(PersonalSetting.DailyRound, R.string.synced_settings_daily_round,
        R.string.synced_settings_daily_round_hint, page.dailyRound) { setDailyRound(it) }
    settings.Control(PersonalSetting.RoundDays) {
        Text(stringResource(R.string.notify_round_days), style = MaterialTheme.typography.labelLarge)
        WeekdayChips(page.roundDays) { day, picked ->
            settings.choose(PersonalSetting.RoundDays) { setRoundDay(day, picked) }
        }
        Hint(stringResource(R.string.synced_settings_round_days_hint))
    }
}

@Composable
private fun wait(minutes: Int): String = when (minutes) {
    15 -> stringResource(R.string.synced_settings_minutes_15)
    30 -> stringResource(R.string.synced_settings_minutes_30)
    60 -> stringResource(R.string.synced_settings_hours_1)
    120 -> stringResource(R.string.synced_settings_hours_2)
    180 -> stringResource(R.string.synced_settings_hours_3)
    else -> "$minutes min"
}

@Composable
internal fun PlantSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    SettingsHeading(R.string.plants)
    settings.Control(PersonalSetting.PotWarning) {
        Text(stringResource(R.string.synced_settings_pot_up_warn), style = MaterialTheme.typography.labelLarge)
        PotWarning(settings, page)
        Hint(stringResource(R.string.synced_settings_pot_up_warn_hint))
    }
}

/**
 * Saved when the person is done with the box: with the keyboard's button, by going to something else or by leaving. What was
 * typed stays until it is saved.
 */
@Composable
private fun PotWarning(settings: PersonalSettings, page: SyncedSettingsPage) {
    val danish = stringResource(R.string.today_language) == "da"
    val stored = page.potWarningText().let { if (danish) it.replace('.', ',') else it }
    // Null while the box shows what is stored
    var typed by rememberSaveable(page.lengths) {
        mutableStateOf(settings.ui.trouble?.takeIf { it.setting == PersonalSetting.PotWarning }?.typed)
    }
    var sent by rememberSaveable { mutableStateOf<String?>(null) }
    var savesBefore by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(settings.ui.potSaves) {
        if (sent != null && settings.ui.potSaves != savesBefore) {
            if (typed == sent) typed = null
            sent = null
        }
    }
    val activity = LocalActivity.current
    val save by rememberUpdatedState {
        val text = typed
        // Turning the phone also takes the box off the screen, in the middle of a number
        if (text != null && activity?.isChangingConfigurations != true) {
            val cm = page.cmFromPotInput(text.replace(',', '.'))
            if (cm == null) typed = null
            else {
                sent = text
                savesBefore = settings.ui.potSaves
                settings.choose(PersonalSetting.PotWarning, text) { setPotUpWarnCm(cm) }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { save() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { save() }
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    // A page that opens or is turned gives focus to its first text field, and would jump down to this one
    var typing by rememberSaveable { mutableStateOf(false) }
    var canFocus by remember { mutableStateOf(typing) }
    val window = LocalWindowInfo.current
    LaunchedEffect(window) {
        snapshotFlow { window.isWindowFocused }.first { it }
        repeat(2) { withFrameNanos {} }
        canFocus = true
    }
    val unit = if (page.lengths == LengthUnit.Inches) stringResource(R.string.plant_form_unit_inch) else "cm"
    TextBox(
        typed ?: stored, { typed = it }, stringResource(R.string.synced_settings_pot_up_warn_box, unit),
        Modifier.focusProperties { this.canFocus = canFocus }.onFocusChanged {
            if (focused && !it.hasFocus) save()
            focused = it.hasFocus
            typing = it.hasFocus
        },
        keyboard = KeyboardType.Decimal, done = { focus.clearFocus() },
    )
}

@Composable
internal fun PestSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    SettingsHeading(R.string.synced_settings_section_pests)
    settings.Control(PersonalSetting.CleanWeeks) {
        OneOf(stringResource(R.string.synced_settings_clean_weeks), SyncedSettingsPage.cleanWeekChoices.map { it to weeks(it) },
            page.cleanWeeks) { weeks -> settings.choose(PersonalSetting.CleanWeeks) { setCleanWeeks(weeks) } }
        Hint(stringResource(R.string.synced_settings_clean_weeks_hint))
    }
    settings.Control(PersonalSetting.QuarantineLength) {
        OneOf(stringResource(R.string.synced_settings_quarantine_length),
            SyncedSettingsPage.quarantineWeekChoices.map { it * 7 to weeks(it) },
            page.quarantineDays) { days -> settings.choose(PersonalSetting.QuarantineLength) { setQuarantineDays(days) } }
        Hint(stringResource(R.string.synced_settings_quarantine_length_hint))
    }
    settings.Flag(PersonalSetting.QuarantineNewPlants, R.string.synced_settings_quarantine_new,
        R.string.synced_settings_quarantine_new_hint, page.quarantineNewPlants) { setQuarantineNewPlants(it) }
}

@Composable
private fun weeks(count: Int) = pluralStringResource(R.plurals.today_weeks, count, count)

/** Says that the settings can't be shown, and so not changed either. */
@Composable
internal fun UnreadableSettings() {
    Announced {
        Text(stringResource(R.string.synced_settings_unreadable), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PersonalSettings.Flag(
    setting: PersonalSetting, label: Int, hint: Int, on: Boolean, change: SettingsWrites.(Boolean) -> RecordWrite,
) = Control(setting) {
    SettingSwitch(label, hint, on) { picked -> choose(setting) { change(picked) } }
}

/** A control, and under it what went wrong with it, kept together so a new message is read out. */
@Composable
private fun PersonalSettings.Control(setting: PersonalSetting, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        content()
        SettingNotSaved(ui.trouble?.takeIf { it.setting == setting })
    }
}

@Composable
internal fun SettingNotSaved(trouble: SettingTrouble?) {
    Announced {
        if (trouble != null) Text(
            stringResource(if (trouble.needsSync) R.string.synced_settings_needs_sync else R.string.round_save_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
