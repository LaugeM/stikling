package app.stikling.core.settings

import app.stikling.core.care.CareKind
import app.stikling.core.care.enumCode
import app.stikling.core.measurements.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Personal choices from the web settings page. A null promise switch is hidden, not switched off. */
data class SyncedSettingsPage(
    val lengths: LengthUnit, val temperatures: TemperatureUnit, val dates: DateStyle,
    val photoReminder: Boolean, val goodMonthsLine: Boolean, val stocktakeReminder: Boolean, val promisesOnToday: Boolean?,
    val wateringReminder: Boolean, val outerPotMinutes: Int, val dailyRound: Boolean, val roundDays: List<Weekday>,
    val potWarningCm: String, val cleanWeeks: Int, val quarantineDays: Int, val quarantineNewPlants: Boolean,
    /** Null means a newer numeric method was explicitly chosen. Neither button is then selected. */
    val waterCheck: WaterCheck?, val easyDay: LocalDate?, val today: LocalDate,
    /** These signed enum values have no chip in this version, but must survive edits to another day. */
    val unnamedRoundDays: List<Int> = emptyList(),
) {
    val showOuterPotWait get() = outerPotMinutes > 0
    val isEasyToday get() = easyDay == today

    companion object {
        val lengthChoices = LengthUnit.entries
        val temperatureChoices = TemperatureUnit.entries
        val dateChoices = DateStyle.entries
        val outerPotChoices = listOf(15, 30, 60, 120, 180)
        val dayChoices = Weekday.entries
        val cleanWeekChoices = listOf(2, 4, 6, 8)
        val quarantineWeekChoices = listOf(1, 2, 3, 4)
        val waterChoices = listOf(WaterCheck.Meter, WaterCheck.Soil)
    }
}

/** Reads the personal settings and the open collection without touching either namespace. */
class SyncedSettingsLoader(private val store: RecordStore, private val collection: RecordSpace, private val person: WriteContext) {
    init { require(collection.owner == RecordOwner.Collection) }

    suspend fun load(today: LocalDate): SyncedSettingsPage {
        val row = store.find(RecordKey(person.space, RecordKinds.settings.name, SETTINGS_ID))
        // Reuse the same ownership and format checks that protect writes. Constructing this never writes.
        SettingsWrites(person, row)
        val settings = row?.data?.takeIf { it.live() } ?: JsonObject(emptyMap())
        val promises = settings.flag("promisesOnToday") ?: false.takeIf {
            store.list(collection, RecordKinds.promises.name).any { it.data.live() }
        }
        val chosenCheck = settings.enumCode<WaterCheck>("waterCheck")
        val water = if (chosenCheck != null) WaterCheck.entries.getOrNull(chosenCheck) else {
            val logs = store.list(collection, RecordKinds.careLogs.name)
            if (logs.any { it.data.live() && it.data.enumCode<CareKind>("kind", false) == CareKind.MoistureReading.ordinal })
                WaterCheck.Meter else WaterCheck.Soil
        }
        val dayCodes = (settings.present("roundDays") as? JsonArray).orEmpty().map { value ->
            // Use the shared strict web enum reader for each member of this array as well.
            requireNotNull(JsonObject(mapOf("day" to value)).enumCode<Weekday>("day", false))
        }
        return SyncedSettingsPage(
            settings.preference("lengths", LengthUnit.entries) ?: LengthUnit.Centimetres,
            settings.preference("temperatures", TemperatureUnit.entries) ?: TemperatureUnit.Celsius,
            settings.preference("dates", DateStyle.entries) ?: DateStyle.DayFirst,
            settings.flag("photoReminder") ?: false, settings.flag("goodMonthsLine") ?: false,
            settings.flag("stocktakeReminder") ?: false, promises, settings.flag("wateringReminder") ?: false,
            (settings.number("emptyOuterPotMinutes") ?: 60).coerceAtLeast(0), settings.flag("dailyRound") ?: false,
            dayCodes.mapNotNull { Weekday.entries.getOrNull(it) }, storedDecimal(settings.present("potUpWarnCm")) ?: "5", settings.number("cleanWeeks") ?: 4,
            settings.number("quarantineDays") ?: 14, settings.flag("quarantineNewPlants") ?: false, water,
            settings.present("easyDay")?.jsonPrimitive?.content?.let(LocalDate::parse), today,
            dayCodes.filterNot { it in Weekday.entries.indices },
        )
    }

    private fun JsonObject.present(name: String) = webField(name)?.takeUnless { it == JsonNull }
    private fun JsonObject.live() = present("deletedAt") == null
    private fun JsonObject.flag(name: String) = present(name)?.jsonPrimitive?.boolean
    private fun JsonObject.number(name: String) = present(name)?.jsonPrimitive?.content?.toInt()
    private fun <T : Enum<T>> JsonObject.preference(name: String, choices: List<T>): T? {
        val value = present(name) as? JsonPrimitive ?: return null
        return if (value.isString) DotNetEnum.parse(value.content, choices) else null
    }
}

/** Page actions call the existing personal writers. The caller applies each write once. */
class SyncedSettingsActions(private val writes: SettingsWrites, private val page: SyncedSettingsPage) {
    fun lengths(value: LengthUnit) = writes.setLengths(value)
    fun temperatures(value: TemperatureUnit) = writes.setTemperatures(value)
    fun dates(value: DateStyle) = writes.setDates(value)
    fun photoReminder(on: Boolean) = writes.setPhotoReminder(on)
    fun goodMonthsLine(on: Boolean) = writes.setGoodMonthsLine(on)
    fun stocktakeReminder(on: Boolean) = writes.setStocktakeReminder(on)
    fun promisesOnToday(on: Boolean) = if (page.promisesOnToday != null) writes.setPromisesOnToday(on) else null
    fun wateringReminder(on: Boolean) = writes.setWateringReminder(on)
    fun outerPot(on: Boolean) = writes.setEmptyOuterPotMinutes(if (on) 60 else 0)
    fun outerPotWait(text: String) = text.trim().toIntOrNull()?.takeIf { page.showOuterPotWait && it > 0 }
        ?.let(writes::setEmptyOuterPotMinutes)
    fun dailyRound(on: Boolean) = writes.setDailyRound(on)

    /** The day chips also work when Daily round is off. Remove one occurrence, just as the web page does. */
    fun roundDay(day: Weekday): RecordWrite {
        val picked = page.roundDays.toMutableList().apply { if (!remove(day)) add(day) }
        val change = writes.setRoundDays(picked)
        if (page.unnamedRoundDays.isEmpty()) return change

        // The existing writer accepts Kotlin weekdays only. Keep its ownership checks, original
        // field spelling and timestamps; extend just the weekday array for newer web enum numbers.
        val codes = (picked.map { it.ordinal } + page.unnamedRoundDays).distinct().sorted()
        val days = JsonArray(codes.map { code ->
            Weekday.entries.getOrNull(code)?.let { JsonPrimitive(it.name) } ?: JsonPrimitive(code)
        })
        return when (change) {
            is RecordWrite.New -> RecordWrite.New(change.record.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("roundDays")), days))))
            is RecordWrite.Edit -> {
                val set = change.edits.filterIsInstance<JsonEdit.Set>().singleOrNull {
                    (it.path.singleOrNull() as? JsonStep.Field)?.name.equals("roundDays", ignoreCase = true)
                }
                // A stale snapshot must be reloaded, not patched under an invented member name.
                requireNotNull(set) { "Reload the round days before changing the selection." }
                change.copy(edits = change.edits.map { if (it === set) set.copy(value = days) else it })
            }
        }
    }

    /** The length input passes centimetres here. A blank or invalid edit leaves the previous value. */
    fun potWarningCm(typed: String?) = typed?.trim()?.takeIf { it.isNotEmpty() }?.let {
        runCatching { storedDecimal(JsonPrimitive(it)) }.getOrNull()?.let { _ -> writes.setPotUpWarnCm(it) }
    }
    fun cleanWeeks(weeks: Int) = writes.setCleanWeeks(weeks.also { require(it in SyncedSettingsPage.cleanWeekChoices) })
    fun quarantineWeeks(weeks: Int) = writes.setQuarantineDays(7 * weeks.also { require(it in SyncedSettingsPage.quarantineWeekChoices) })
    fun quarantineNewPlants(on: Boolean) = writes.setQuarantineNewPlants(on)

    /** These two controls live on Water plants and Today, not in Settings. */
    fun waterCheck(value: WaterCheck, role: CollectionRole) =
        if (role != CollectionRole.Viewer && value != page.waterCheck) writes.setWaterCheck(value) else null
    fun easyDay(on: Boolean, away: Boolean, hasPlantsOrBatches: Boolean) =
        if (!away && hasPlantsOrBatches && on != page.isEasyToday) writes.setEasyDay(if (on) page.today else null) else null
}

/** Order of the scoped controls from Settings. Water check and Easy day belong to other pages. */
enum class SyncedSettingsField {
    Lengths, Temperatures, Dates, PhotoReminder, GoodMonthsLine, StocktakeReminder, PromisesOnToday,
    WateringReminder, OuterPot, OuterPotWait, DailyRound, RoundDays, PotWarningCm, CleanWeeks,
    QuarantineLength, QuarantineNewPlants,
}

fun SyncedSettingsPage.visibleSettings(): List<SyncedSettingsField> = SyncedSettingsField.entries.filter {
    when (it) {
        SyncedSettingsField.PromisesOnToday -> promisesOnToday != null
        SyncedSettingsField.OuterPotWait -> showOuterPotWait
        else -> true
    }
}
