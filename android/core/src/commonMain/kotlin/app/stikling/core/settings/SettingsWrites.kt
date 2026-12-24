package app.stikling.core.settings

import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.plantform.formEpoch
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formUpdated
import app.stikling.core.reminders.DailyReminder
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.firstSettings
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.FrostDates
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.math.floor

enum class ThemeMode { System, Light, Dark }
enum class LengthUnit { Centimetres, Inches }
enum class TemperatureUnit { Celsius, Fahrenheit }
enum class DateStyle { DayFirst, MonthFirst, YearFirst }
enum class ClockStyle { TwentyFourHour, TwelveHour }
enum class TextSize { Normal, Larger, Largest }
enum class WaterCheck { Meter, Soil }
enum class EverydayNameLanguage { English, Danish }
enum class Frost(internal val field: String) { First("firstFrost"), Last("lastFrost") }

/**
 * Each setter returns one personal record write. Pass what `latestSettings` finds in the active
 * person's space, whatever its id, or null if no row is stored. With no row the first write holds only
 * the setting that was changed, so a later sign-in moves that and nothing else. The web reads a
 * missing setting as its default. Nothing is written until the caller applies the result.
 * Settings are not collection content: a viewer or a helper can still update their own preferences.
 */
class SettingsWrites(private val context: WriteContext, private val stored: RawRecord?) {
    private val live: RawRecord?

    init {
        val person = context.createdBy
        require(context.space.owner == RecordOwner.Person)
        require(if (person == null) context.space == MainSpaces.person else
            guid(person) != null && guid(context.space.id) == guid(person)) { "Settings belong to the active person." }
        stored?.let {
            require(it.key.space == context.space && it.key.kind == "settings")
            validateSettings(it.data, context)
        }
        live = stored?.takeIf { (it.data.webField("deletedAt") ?: JsonNull) == JsonNull }
    }

    fun setTheme(value: ThemeMode): RecordWrite = write("theme", JsonPrimitive(value.name))
    fun setLengths(value: LengthUnit): RecordWrite = write("lengths", JsonPrimitive(value.name))
    fun setTemperatures(value: TemperatureUnit): RecordWrite = write("temperatures", JsonPrimitive(value.name))
    fun setDates(value: DateStyle): RecordWrite = write("dates", JsonPrimitive(value.name))
    fun setClock(value: ClockStyle): RecordWrite = write("clock", JsonPrimitive(value.name))
    fun setTextSize(value: TextSize): RecordWrite = write("textSize", JsonPrimitive(value.name))
    fun setHighContrast(value: Boolean): RecordWrite = write("highContrast", JsonPrimitive(value))
    fun setReduceMotion(value: Boolean): RecordWrite = write("reduceMotion", JsonPrimitive(value))
    fun setLargeButtons(value: Boolean): RecordWrite = write("largeButtons", JsonPrimitive(value))
    fun setKeepScreenOn(value: Boolean): RecordWrite = write("keepScreenOn", JsonPrimitive(value))
    fun setPhotoReminder(value: Boolean): RecordWrite = write("photoReminder", JsonPrimitive(value))
    fun setStocktakeReminder(value: Boolean): RecordWrite = write("stocktakeReminder", JsonPrimitive(value))
    fun setPromisesOnToday(value: Boolean): RecordWrite = write("promisesOnToday", JsonPrimitive(value))
    fun setGoodMonthsLine(value: Boolean): RecordWrite = write("goodMonthsLine", JsonPrimitive(value))
    fun setGooglePhotos(value: Boolean): RecordWrite = write("googlePhotos", JsonPrimitive(value))
    fun setDailyRound(value: Boolean): RecordWrite = write("dailyRound", JsonPrimitive(value))
    fun setWateringReminder(value: Boolean): RecordWrite = write("wateringReminder", JsonPrimitive(value))
    fun setQuarantineNewPlants(value: Boolean): RecordWrite = write("quarantineNewPlants", JsonPrimitive(value))
    fun setCalendarFeed(value: Boolean): RecordWrite = write("calendarFeed", JsonPrimitive(value))
    fun setFirstFrost(value: String?): RecordWrite = write("firstFrost", JsonPrimitive(value))
    fun setLastFrost(value: String?): RecordWrite = write("lastFrost", JsonPrimitive(value))

    /** Changes the month and keeps the day stored now, or takes the month's last. Null is no date. */
    fun setFrostMonth(frost: Frost, month: Int?): RecordWrite =
        write(frost.field, JsonPrimitive(month?.let { FrostDates.store(it, stored(frost)?.day ?: 1) }))

    /** Changes the day in the month stored now, or in the one that was [shown] when that is gone. */
    fun setFrostDay(frost: Frost, day: Int, shown: Int): RecordWrite =
        write(frost.field, JsonPrimitive(FrostDates.store(stored(frost)?.month ?: shown, day)))

    private fun stored(frost: Frost) = FrostDates.read((live?.data?.webField(frost.field) as? JsonPrimitive)?.contentOrNull)

    fun setRoundDays(value: Collection<Weekday>): RecordWrite = write("roundDays", days(value))

    /** Picks or drops one day against what is stored, so two quick taps both count. A day without a name here stays. */
    fun setRoundDay(day: Weekday, picked: Boolean): RecordWrite {
        val others = storedDays(live?.data?.webField("roundDays")).filterNot { it == day.ordinal }
        return write("roundDays", dayNumbers(if (picked) others + day.ordinal else others))
    }
    fun setNotifyAt(value: LocalTime): RecordWrite = write("notifyAt", JsonPrimitive(DailyReminder.stored(value)))
    fun setNotifyOn(value: NotifyDays): RecordWrite = write("notifyOn", JsonPrimitive(value.name))
    fun setNotifyWeekdays(value: Collection<Weekday>): RecordWrite = write("notifyWeekdays", days(value))
    fun setRecentChangesDays(value: Int): RecordWrite = write("recentChangesDays", JsonPrimitive(value.coerceAtLeast(0)))
    fun setCleanWeeks(value: Int): RecordWrite = write("cleanWeeks", JsonPrimitive(value.coerceIn(1, 52)))
    fun setQuarantineDays(value: Int): RecordWrite = write("quarantineDays", JsonPrimitive(value.coerceIn(1, 365)))
    fun setPotUpWarnCm(value: String): RecordWrite = write("potUpWarnCm", potWidth(value))
    fun setLatitude(value: Double?): RecordWrite = write("latitude", latitude(value))
    fun setEmptyOuterPotMinutes(value: Int): RecordWrite = write("emptyOuterPotMinutes", JsonPrimitive(value.coerceIn(0, 1440)))
    fun setCalendarPartShown(key: String, shown: Boolean): RecordWrite {
        val previous = live?.data?.webField("calendarLeaveOut")
        val left = (previous as? JsonArray).orEmpty().filterNot { it == JsonPrimitive(key) }.toMutableList()
        if (!shown) left.add(JsonPrimitive(key))
        return write("calendarLeaveOut", if (left.isEmpty()) JsonNull else JsonArray(left))
    }
    fun setBackListLength(value: Int): RecordWrite = write("backListLength", JsonPrimitive(value.also { require(it == 0 || it == 3 || it == 5 || it == 10) }))
    fun setGhostOpacity(value: Int): RecordWrite = write("ghostOpacity", JsonPrimitive(value.coerceIn(10, 70)))
    fun setWaterCheck(value: WaterCheck): RecordWrite = write("waterCheck", JsonPrimitive(value.name))
    fun setEverydayNames(value: EverydayNameLanguage): RecordWrite = write("everydayNames", JsonPrimitive(value.name))
    fun setLanguage(value: String): RecordWrite = write("language", JsonPrimitive(value))
    fun hideYear(value: Int): RecordWrite = write("yearHiddenFor", JsonPrimitive(value))
    fun setEasyDay(value: LocalDate?): RecordWrite = write("easyDay", JsonPrimitive(value?.also { require(it.year in 1..9999) }?.toString()))

    // Sync reads the exact wire name; the typed web model reads the last alias. Beat both.
    private fun updated(row: RawRecord?): String {
        val data = row?.data
        val last = data?.webField("updatedAt")?.jsonPrimitive?.content
        val exact = data?.get("updatedAt")?.jsonPrimitive?.content
        val previous = listOfNotNull(last, exact).maxByOrNull { timestamp(it, context.zone) ?: formEpoch }
        return formUpdated(previous, context)
    }

    private fun write(field: String, value: JsonElement): RecordWrite {
        val row = live
        if (row == null) {
            // A deleted row keeps its id, and the new stamp has to be past its deletion.
            val stamp = updated(stored)
            val fresh = firstSettings(stored?.key?.id ?: SETTINGS_ID, stamp, field, value)
            return RecordWrite.New(RawRecord.read(context.space, "settings", fresh.toString()))
        }

        val data = row.data
        val edits = buildList {
            fun set(name: String, v: JsonElement) {
                val key = data.keys.lastOrNull { it.equals(name, ignoreCase = true) } ?: name
                add(JsonEdit.Set(listOf(JsonStep.Field(key)), v))
            }
            val old = data.webField(field)
            // A typed setter that leaves the value unchanged preserves its original spelling or numeric form.
            if (old == null || !sameSetting(field, old, value)) set(field, value)
            val prevCreated = data.webField("createdAt")?.jsonPrimitive?.content
            if (prevCreated == null || timestamp(prevCreated, context.zone) == formEpoch) {
                set("createdAt", JsonPrimitive(formStamp(context.now)))
            }
            addAll(data.setEdits("updatedAt", JsonPrimitive(updated(row))))
        }
        return RecordWrite.Edit(row.key, edits)
    }

    private fun days(value: Collection<Weekday>): JsonElement = dayNumbers(value.map { it.ordinal })

    private fun latitude(input: Double?): JsonElement {
        if (input == null || input.isNaN()) return JsonNull
        val bounded = input.coerceIn(-90.0, 90.0)
        val scaled = abs(bounded) * 100
        val integral = floor(scaled)
        val rounded = (integral + (if (scaled - integral >= 0.5) 1 else 0)) / 100 *
            (if (bounded < 0 || bounded.toBits() == (-0.0).toBits()) -1 else 1)
        return if (rounded == 0.0 && rounded.toBits() == (-0.0).toBits()) wireJson.parseToJsonElement("-0")
            else if (rounded == rounded.toInt().toDouble()) JsonPrimitive(rounded.toInt()) else JsonPrimitive(rounded)
    }

    /** The input is invariant decimal text so a boundary never passes through binary floating point. */
    private fun potWidth(input: String): JsonElement {
        val value = requireNotNull(storedDecimal(JsonPrimitive(input)))
        return when {
            value.startsWith('-') || compareDecimal(value, "1") < 0 -> JsonPrimitive(1)
            compareDecimal(value, "20") > 0 -> JsonPrimitive(20)
            else -> runCatching { app.stikling.core.measurements.MeasurementAmount.readStored(JsonPrimitive(input)).json }
                .getOrElse { wireJson.parseToJsonElement(value) }
        }
    }
}
