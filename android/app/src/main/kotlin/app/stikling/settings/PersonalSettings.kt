package app.stikling.settings

import app.stikling.core.model.displayNameOrder
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.stikling.Announced
import app.stikling.R
import app.stikling.core.settings.Frost
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.core.settings.ThemeMode
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.TemperatureUnit
import app.stikling.core.settings.cities
import app.stikling.core.settings.cmFromPotInput
import app.stikling.core.settings.latitudeFromInput
import app.stikling.core.settings.latitudeText
import app.stikling.core.settings.potWarningText
import app.stikling.core.today.FrostDate
import app.stikling.core.today.FrostDates
import app.stikling.core.today.RecordWrite
import app.stikling.largeText
import app.stikling.plantform.Dropdown
import app.stikling.plantform.PickField
import app.stikling.plantform.PickSheet
import app.stikling.plantform.TextBox
import app.stikling.rooms.Hint
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate

/** The person's settings as they are stored, and the way to change one of them. */
internal class PersonalSettings(
    val ui: PersonalSettingsUi,
    private val change: (PersonalSetting, String?, SettingsWrites.(LocalDate) -> RecordWrite) -> Unit,
    val forget: (PersonalSetting) -> Unit,
) {
    fun choose(setting: PersonalSetting, typed: String? = null, pick: SettingsWrites.(LocalDate) -> RecordWrite) =
        change(setting, typed, pick)
}

@Composable
internal fun UnitSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    val focus = LocalFocusManager.current
    settings.Control(PersonalSetting.ThemeMode) {
        OneOf(
            stringResource(R.string.appearance_theme0),
            listOf(
                ThemeMode.System to stringResource(R.string.appearance_theme1),
                ThemeMode.Light to stringResource(R.string.appearance_theme2),
                ThemeMode.Dark to stringResource(R.string.appearance_theme3),
            ),
            page.theme,
        ) { choice -> settings.choose(PersonalSetting.ThemeMode) { setTheme(choice) } }
    }
    settings.Control(PersonalSetting.TextSize) {
        OneOf(
            stringResource(R.string.appearance_textsize0),
            listOf(
                TextSize.Normal to stringResource(R.string.appearance_textsize1),
                TextSize.Larger to stringResource(R.string.appearance_textsize2),
                TextSize.Largest to stringResource(R.string.appearance_textsize3),
            ),
            page.textSize,
        ) { choice -> settings.choose(PersonalSetting.TextSize) { setTextSize(choice) } }
    }
    DisplaySettings(settings, page)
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
            if (wait != null) settings.choose(PersonalSetting.OuterPot) { setEmptyOuterPotMinutes(wait) }
        }
    }
    settings.Flag(PersonalSetting.DailyRound, R.string.synced_settings_daily_round,
        R.string.synced_settings_daily_round_hint, page.dailyRound) { setDailyRound(it) }
    settings.Flag(PersonalSetting.KeepScreenOn, R.string.screen_awake,
        R.string.screen_awake_hint, page.keepScreenOn) { setKeepScreenOn(it) }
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

/** Where the person lives: a city or a latitude for the daylight, and when frost comes and goes. */
@Composable
internal fun WhereSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    SettingsHeading(R.string.synced_settings_section_where)
    settings.Control(PersonalSetting.Latitude) {
        Text(stringResource(R.string.synced_settings_daylight_where), style = MaterialTheme.typography.labelLarge)
        LatitudeSetting(settings, page)
        Hint(stringResource(R.string.synced_settings_latitude_hint))
        Hint(stringResource(R.string.synced_settings_daylight_hint))
    }
    settings.Control(PersonalSetting.FirstFrost) {
        FrostSetting(stringResource(R.string.synced_settings_first_frost), page.firstFrost) { change ->
            settings.choose(PersonalSetting.FirstFrost) { change(Frost.First) }
        }
    }
    settings.Control(PersonalSetting.LastFrost) {
        FrostSetting(stringResource(R.string.synced_settings_last_frost), page.lastFrost) { change ->
            settings.choose(PersonalSetting.LastFrost) { change(Frost.Last) }
        }
        Hint(stringResource(R.string.synced_settings_frost_hint))
    }
}

@Composable
private fun LatitudeSetting(settings: PersonalSettings, page: SyncedSettingsPage) {
    val focus = LocalFocusManager.current
    // A latitude that is being typed is saved first, so the later choice is the one that counts
    fun pick(latitude: Double?) {
        focus.clearFocus()
        settings.choose(PersonalSetting.Latitude) { setLatitude(latitude) }
    }
    val language = stringResource(R.string.today_language)
    val names = remember(language) {
        val order = displayNameOrder(language)
        cities.map { it.name to it.name }.sortedWith(compareBy<Pair<String, String>, String>(order) { it.second })
    }
    val picked = cities.firstOrNull { it.latitude == page.latitude }?.name
    val label = stringResource(R.string.synced_settings_pick_city)
    val none = stringResource(R.string.synced_settings_daylight_not_set)
    var open by rememberSaveable { mutableStateOf(false) }
    PickField(label, picked ?: none) { open = true }
    if (open) PickSheet(label, none, names, picked, { open = false }) { name ->
        pick(cities.firstOrNull { it.name == name }?.latitude)
        open = false
    }
    // A minus sign isn't on every phone's number keyboard, so this one gets the ordinary one
    NumberSetting(settings, PersonalSetting.Latitude, stringResource(R.string.synced_settings_latitude), page.latitudeText(),
        show = { it }, read = { text -> text.trim().takeIf { it.isEmpty() || latitudeFromInput(it) != null } },
        keyboard = KeyboardType.Text) { typed -> setLatitude(latitudeFromInput(typed)) }
    if (page.latitude != null) TextButton({ pick(null) }) { Text(stringResource(R.string.synced_settings_latitude_clear)) }
}

/** A month and a day without a year. There is no day to pick before a month is. */
@Composable
private fun FrostSetting(label: String, date: FrostDate?, choose: (SettingsWrites.(Frost) -> RecordWrite) -> Unit) {
    val locale = Locale.forLanguageTag(stringResource(R.string.today_language))
    val months = listOf<Pair<String?, String>>(null to stringResource(R.string.synced_settings_frost_not_set)) +
        (1..12).map { it.toString() to Month.of(it).getDisplayName(TextStyle.FULL_STANDALONE, locale) }
    // Both dates have a month and a day, so each says which date it is for
    val monthLabel = "$label, ${stringResource(R.string.synced_settings_frost_month).lowercase(locale)}"
    val dayLabel = "$label, ${stringResource(R.string.synced_settings_frost_day).lowercase(locale)}"
    val month = @Composable { modifier: Modifier ->
        Dropdown(monthLabel, date?.month?.toString(), months, modifier) { picked -> choose { setFrostMonth(it, picked?.toInt()) } }
    }
    val day = @Composable { modifier: Modifier ->
        if (date != null) Dropdown(dayLabel, date.day.toString(), (1..FrostDates.daysIn(date.month)).map { it.toString() to it.toString() },
            modifier) { picked -> if (picked != null) choose { setFrostDay(it, picked.toInt(), date.month) } }
    }
    if (largeText()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        month(Modifier)
        day(Modifier)
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        month(Modifier.weight(1f))
        day(Modifier.weight(1f))
    }
}

@Composable
internal fun PlantSettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    SettingsHeading(R.string.plants)
    PlantDisplaySettings(settings, page)
    settings.Control(PersonalSetting.PotWarning) {
        Text(stringResource(R.string.synced_settings_pot_up_warn), style = MaterialTheme.typography.labelLarge)
        val unit = if (page.lengths == LengthUnit.Inches) stringResource(R.string.plant_form_unit_inch) else "cm"
        NumberSetting(settings, PersonalSetting.PotWarning, stringResource(R.string.synced_settings_pot_up_warn_box, unit),
            page.potWarningCm, show = { cm -> page.copy(potWarningCm = cm).potWarningText() }, read = page::cmFromPotInput,
            unit = page.lengths) { cm -> setPotUpWarnCm(cm) }
        Hint(stringResource(R.string.synced_settings_pot_up_warn_hint))
    }
}

/**
 * A number, saved when the person is done with the box: with the keyboard's button, by going to something else or by
 * leaving. What was typed stays until it is saved. The box shows a value as [show] writes it, with a full stop, and [read]
 * gives the value for what was typed, or null for nothing to save.
 */
@Composable
private fun NumberSetting(
    settings: PersonalSettings, setting: PersonalSetting, label: String, stored: String, show: (String) -> String,
    read: (String) -> String?, unit: LengthUnit? = null, keyboard: KeyboardType = KeyboardType.Decimal,
    save: SettingsWrites.(String) -> RecordWrite,
) {
    val danish = stringResource(R.string.today_language) == "da"
    fun shown(value: String) = show(value).let { if (danish) it.replace('.', ',') else it }
    val notSaved = settings.ui.troubles[setting]?.typed
    val saves = settings.ui.saves[setting] ?: 0
    // Null while nothing is typed
    var typed by rememberSaveable(unit) { mutableStateOf(notSaved?.let(::shown)) }
    var sent by rememberSaveable(unit) { mutableStateOf(typed) }
    var savesBefore by rememberSaveable(unit) { mutableIntStateOf(saves) }
    var storedThen by rememberSaveable(unit) { mutableStateOf(stored) }
    // The system can stop the app before a save shows here, and then the count starts over. Another stored value than
    // when it was sent means that it was saved, or that another device has changed it since
    LaunchedEffect(stored) {
        if (sent != null && stored != storedThen) {
            if (typed == sent) typed = null
            sent = null
        }
    }
    LaunchedEffect(saves) {
        if (saves > savesBefore && sent != null) {
            if (typed == sent) typed = null
            sent = null
        }
        savesBefore = saves
    }
    val activity = LocalActivity.current
    val done by rememberUpdatedState {
        val text = typed ?: notSaved?.let(::shown)
        // Turning the phone also takes the box off the screen, in the middle of a number
        if (text != null && activity?.isChangingConfigurations != true) {
            // The exact value, when the box still shows the one that wasn't saved
            val value = notSaved?.takeIf { text == shown(it) } ?: read(text.replace(',', '.'))
            if (value == null) {
                typed = null
                settings.forget(setting)
            } else {
                sent = text
                storedThen = stored
                savesBefore = saves
                settings.choose(setting, value) { save(value) }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { done() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { done() }
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    // A page that opens or is turned gives focus to its first text field, and would jump down to it
    var typing by rememberSaveable { mutableStateOf(false) }
    var canFocus by remember { mutableStateOf(typing) }
    val window = LocalWindowInfo.current
    LaunchedEffect(window) {
        snapshotFlow { window.isWindowFocused }.first { it }
        repeat(2) { withFrameNanos {} }
        canFocus = true
    }
    TextBox(
        typed ?: shown(notSaved ?: stored), { typed = it }, label,
        Modifier.focusProperties { this.canFocus = canFocus }.onFocusChanged {
            if (focused && !it.hasFocus) done()
            focused = it.hasFocus
            typing = it.hasFocus
        },
        correct = false, keyboard = keyboard, done = { focus.clearFocus() },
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
internal fun PersonalSettings.Flag(
    setting: PersonalSetting, label: Int, hint: Int, on: Boolean, change: SettingsWrites.(Boolean) -> RecordWrite,
) = Control(setting) {
    SettingSwitch(label, hint, on) { picked -> choose(setting) { change(picked) } }
}

/** A control, and under it what went wrong with it, kept together so a new message is read out. */
@Composable
internal fun PersonalSettings.Control(setting: PersonalSetting, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        content()
        SettingNotSaved(ui.troubles[setting])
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
