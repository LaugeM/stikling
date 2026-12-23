package app.stikling.core.settings

import app.stikling.core.care.CareKind
import app.stikling.core.care.enumCode
import app.stikling.core.measurements.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.Weekday
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.latestSettings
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
    val potWarningCm: String, val cleanWeeks: Int, val quarantineDays: Int, val quarantineNewPlants: Boolean,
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
        val settings = settings()
        val promises = settings.flag("promisesOnToday") ?: false.takeIf {
            store.list(collection, RecordKinds.promises.name).any { it.data.live() }
        }
        val days = storedDays(settings.present("roundDays"))
        return SyncedSettingsPage(
            settings.preference("lengths", LengthUnit.entries) ?: LengthUnit.Centimetres,
            settings.preference("temperatures", TemperatureUnit.entries) ?: TemperatureUnit.Celsius,
            settings.flag("photoReminder") ?: false, settings.flag("goodMonthsLine") ?: false,
            settings.flag("stocktakeReminder") ?: false, promises, settings.flag("wateringReminder") ?: false,
            (settings.number("emptyOuterPotMinutes") ?: SyncedSettingsPage.OUTER_POT_MINUTES).coerceAtLeast(0),
            settings.flag("dailyRound") ?: false, Weekday.entries.filter { it.ordinal in days },
            storedDecimal(settings.present("potUpWarnCm")) ?: "5", settings.number("cleanWeeks") ?: 4,
            settings.number("quarantineDays") ?: 14, settings.flag("quarantineNewPlants") ?: false,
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

/** The units in a live settings record. Anything else than inches and Fahrenheit is centimetres and Celsius. */
internal fun unitsIn(settings: JsonObject) = PlantFormUnits(
    settings.preference("lengths", LengthUnit.entries) == LengthUnit.Inches,
    settings.preference("temperatures", TemperatureUnit.entries) == TemperatureUnit.Fahrenheit,
)

/** The units this person reads lengths and temperatures in. */
suspend fun RecordStore.personalUnits(person: RecordSpace, zone: TimeZone): PlantFormUnits =
    latestSettings(person, zone)?.data?.takeIf { it.live() }?.let(::unitsIn) ?: PlantFormUnits()

private fun JsonObject.present(name: String) = webField(name)?.takeUnless { it == JsonNull }
private fun JsonObject.live() = present("deletedAt") == null
private fun JsonObject.flag(name: String) = present(name)?.jsonPrimitive?.boolean
private fun JsonObject.number(name: String) = present(name)?.jsonPrimitive?.content?.toInt()
private fun <T : Enum<T>> JsonObject.preference(name: String, choices: List<T>): T? {
    val value = present(name) as? JsonPrimitive ?: return null
    return if (value.isString) DotNetEnum.parse(value.content, choices) else null
}
