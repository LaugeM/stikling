package app.stikling.core.settings

import app.stikling.core.care.CareKind
import app.stikling.core.measurements.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Personal choices from the web settings page. A null promise switch is hidden, not switched off. */
data class SyncedSettingsPage(
    val lengths: LengthUnit, val temperatures: TemperatureUnit, val dates: DateStyle,
    val photoReminder: Boolean, val goodMonthsLine: Boolean, val stocktakeReminder: Boolean, val promisesOnToday: Boolean?,
    val wateringReminder: Boolean, val outerPotMinutes: Int, val dailyRound: Boolean, val roundDays: List<Weekday>,
    val potWarningCm: String, val cleanWeeks: Int, val quarantineDays: Int, val quarantineNewPlants: Boolean,
    val waterCheck: WaterCheck, val easyDay: LocalDate?, val today: LocalDate,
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
        val water = settings.preference("waterCheck", WaterCheck.entries, tolerant = false) ?: run {
            val logs = store.list(collection, RecordKinds.careLogs.name)
            if (logs.any { it.data.live() && it.data.preference("kind", CareKind.entries, tolerant = false) == CareKind.MoistureReading })
                WaterCheck.Meter else WaterCheck.Soil
        }
        val picked = (settings.present("roundDays") as? JsonArray).orEmpty().map {
            requireNotNull(DotNetEnum.parse(it.jsonPrimitive.content, Weekday.entries, ignoreCase = true)) { "Unsupported round day." }
        }
        return SyncedSettingsPage(
            settings.preference("lengths", LengthUnit.entries) ?: LengthUnit.Centimetres,
            settings.preference("temperatures", TemperatureUnit.entries) ?: TemperatureUnit.Celsius,
            settings.preference("dates", DateStyle.entries) ?: DateStyle.DayFirst,
            settings.flag("photoReminder") ?: false, settings.flag("goodMonthsLine") ?: false,
            settings.flag("stocktakeReminder") ?: false, promises, settings.flag("wateringReminder") ?: false,
            (settings.number("emptyOuterPotMinutes") ?: 60).coerceAtLeast(0), settings.flag("dailyRound") ?: false,
            picked, storedDecimal(settings.present("potUpWarnCm")) ?: "5", settings.number("cleanWeeks") ?: 4,
            settings.number("quarantineDays") ?: 14, settings.flag("quarantineNewPlants") ?: false, water,
            settings.present("easyDay")?.jsonPrimitive?.content?.let(LocalDate::parse), today,
        )
    }

    private fun JsonObject.present(name: String) = webField(name)?.takeUnless { it == JsonNull }
    private fun JsonObject.live() = present("deletedAt") == null
    private fun JsonObject.flag(name: String) = present(name)?.jsonPrimitive?.boolean
    private fun JsonObject.number(name: String) = present(name)?.jsonPrimitive?.content?.toInt()
    private fun <T : Enum<T>> JsonObject.preference(name: String, choices: List<T>, tolerant: Boolean = true): T? {
        val value = present(name) ?: return null
        if (tolerant && (value !is JsonPrimitive || !value.isString)) return null
        val parsed = DotNetEnum.parse(value.jsonPrimitive.content, choices, ignoreCase = !tolerant)
        if (!tolerant) requireNotNull(parsed) { "Unsupported value in " + name }
        return parsed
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
    fun roundDay(day: Weekday) = writes.setRoundDays(page.roundDays.toMutableList().apply { if (!remove(day)) add(day) })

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
