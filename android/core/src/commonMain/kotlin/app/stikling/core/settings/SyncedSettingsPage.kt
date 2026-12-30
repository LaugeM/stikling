package app.stikling.core.settings

import app.stikling.core.care.CareKind
import app.stikling.core.care.enumCode
import app.stikling.core.storage.webField
import app.stikling.core.model.Weekday
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.FrostDate
import app.stikling.core.today.FrostDates
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** The person's choices as the Settings page shows them, with the web's defaults for what was never picked. */
data class SyncedSettingsPage(
    val lengths: LengthUnit, val temperatures: TemperatureUnit,
    val photoReminder: Boolean, val goodMonthsLine: Boolean, val stocktakeReminder: Boolean,
    /** Null hides the switch. It waits for the first promise. */
    val promisesOnToday: Boolean?,
    val wateringReminder: Boolean, val outerPotMinutes: Int, val dailyRound: Boolean, val roundDays: List<Weekday>,
    val latitude: Double?, val firstFrost: FrostDate?, val lastFrost: FrostDate?,
    val potWarningCm: String, val cleanWeeks: Int, val quarantineDays: Int, val quarantineNewPlants: Boolean,
    val theme: ThemeMode = ThemeMode.System,
    val textSize: TextSize = TextSize.Normal,
    val keepScreenOn: Boolean = true,
    val highContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val largeButtons: Boolean = false,
    val language: String? = null,
    val everydayNames: EverydayNameLanguage? = null,
    val dates: DateStyle = DateStyle.DayFirst,
    val clock: ClockStyle = ClockStyle.TwentyFourHour,
    val recentChangesDays: Int = 14,
) {
    companion object {
        /** The wait when the outer pot reminder is turned on. */
        const val OUTER_POT_MINUTES = 60
        val outerPotChoices = listOf(15, 30, 60, 120, 180)
        val cleanWeekChoices = listOf(2, 4, 6, 8)
        val quarantineWeekChoices = listOf(1, 2, 3, 4)
    }
}

/** Reads the personal settings and what the page asks the open [collection] about. It never writes. */
class SyncedSettingsLoader(private val store: RecordStore, private val collection: RecordSpace, private val person: WriteContext) {
    init { require(collection.owner == RecordOwner.Collection) }

    suspend fun load(): SyncedSettingsPage {
        val settings = SettingsReader(settings())
        val promises = settings.flag("promisesOnToday") ?: false.takeIf {
            store.list(collection, RecordKinds.promises.name).any { it.data.live() }
        }
        val days = settings.days("roundDays").orEmpty()
        return SyncedSettingsPage(
            settings.choice("lengths", LengthUnit.entries) ?: LengthUnit.Centimetres,
            settings.choice("temperatures", TemperatureUnit.entries) ?: TemperatureUnit.Celsius,
            settings.flag("photoReminder") ?: false, settings.flag("goodMonthsLine") ?: false,
            settings.flag("stocktakeReminder") ?: false, promises, settings.flag("wateringReminder") ?: false,
            (settings.number("emptyOuterPotMinutes") ?: SyncedSettingsPage.OUTER_POT_MINUTES).coerceAtLeast(0),
            settings.flag("dailyRound") ?: false, Weekday.entries.filter { it in days }, settings.latitude,
            FrostDates.read(settings.text("firstFrost")), FrostDates.read(settings.text("lastFrost")),
            settings.potWarningCm, settings.number("cleanWeeks") ?: 4,
            settings.number("quarantineDays") ?: 14, settings.flag("quarantineNewPlants") ?: false,
            settings.choice("theme", ThemeMode.entries) ?: ThemeMode.System,
            settings.choice("textSize", TextSize.entries) ?: TextSize.Normal,
            settings.flag("keepScreenOn") ?: true,
            settings.flag("highContrast") ?: false,
            settings.flag("reduceMotion") ?: false,
            settings.flag("largeButtons") ?: false,
            settings.text("language")?.takeIf { it == "en" || it == "da" },
            settings.choice("everydayNames", EverydayNameLanguage.entries),
            settings.choice("dates", DateStyle.entries) ?: DateStyle.DayFirst,
            settings.choice("clock", ClockStyle.entries) ?: ClockStyle.TwentyFourHour,
            settings.number("recentChangesDays")?.coerceAtLeast(0) ?: 14,
        )
    }

    /**
     * How Water plants asks: `WaterChecks.Effective`. Null when what was picked has no name in this version, and then
     * neither way is the picked one. Care of a kind without a name is no meter reading.
     */
    suspend fun waterCheck(): WaterCheck? {
        val picked = settings().enumCode<WaterCheck>("waterCheck")
        if (picked != null) return WaterCheck.entries.getOrNull(picked)
        val kinds = store.list(collection, RecordKinds.careLogs.name)
            .map { it.data.live() to it.data.enumCode<CareKind>("kind", false) }
        return if ((true to CareKind.MoistureReading.ordinal) in kinds) WaterCheck.Meter else WaterCheck.Soil
    }

    // The same checks as before a write, so the page never shows settings that can't be changed.
    private suspend fun settings(): JsonObject {
        val row = store.latestSettings(person.space, person.zone)
        val _ = SettingsWrites(person, row)
        return row?.data?.takeIf { it.live() } ?: JsonObject(emptyMap())
    }
}

/** The units this person reads lengths and temperatures in. */
suspend fun RecordStore.personalUnits(person: RecordSpace, zone: TimeZone): PlantFormUnits =
    SettingsReader(latestSettings(person, zone)?.data).units

private fun JsonObject.live() = (webField("deletedAt") ?: JsonNull) == JsonNull
