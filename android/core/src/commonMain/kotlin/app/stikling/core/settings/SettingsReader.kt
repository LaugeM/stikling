package app.stikling.core.settings

import app.stikling.core.storage.webField
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.reminders.DailyReminder
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.*

/**
 * Reads the settings one by one, in every form the web reads them in. One that can't be read counts as never picked and
 * leaves the others as they are. Every screen that follows a setting reads it here, so they never disagree.
 */
class SettingsReader(stored: JsonObject?) {
    private val data = stored?.takeIf { (it.webField("deletedAt") ?: JsonNull) == JsonNull } ?: JsonObject(emptyMap())

    /** Whether something read so far is stored in a form this version doesn't know. */
    var unreadable = false
        private set

    private fun value(name: String): JsonElement? {
        val stored = data.webField(name)?.takeUnless { it == JsonNull } ?: return null
        return try {
            canonical(name, stored).takeUnless { it == JsonNull }
        } catch (_: IllegalArgumentException) {
            unreadable = true
            null
        }
    }

    fun flag(name: String): Boolean? = value(name)?.jsonPrimitive?.boolean
    fun number(name: String): Int? = value(name)?.jsonPrimitive?.int
    fun text(name: String): String? = value(name)?.jsonPrimitive?.content

    /** Null also for a number that has no name in this version. */
    fun <T : Enum<T>> choice(name: String, choices: List<T>): T? = number(name)?.let(choices::getOrNull)

    /** In the order they are stored. A day without a name here is left out. */
    fun days(name: String): List<Weekday>? = value(name)?.jsonArray?.mapNotNull { Weekday.entries.getOrNull(it.jsonPrimitive.int) }

    /** Same offered language codes and matching rules as AppLanguages.Resolve. */
    val language: String? get() = text("language")?.trim()?.lowercase()?.takeIf { it == "en" || it == "da" }

    val calendarLeaveOut: Set<String> get() = value("calendarLeaveOut")?.jsonArray
        ?.map { it.jsonPrimitive.content }?.toSet().orEmpty()

    val latitude: Double? get() = value("latitude")?.jsonPrimitive?.double?.takeIf { it.isFinite() }

    /** How many centimetres wider a new pot can be before the form says so, as an exact decimal: `PotSizeChange.WarnLimit`. */
    val potWarningCm: String get() = text("potUpWarnCm") ?: "5"

    /** Anything else than inches and Fahrenheit is centimetres and Celsius. */
    val units: PlantFormUnits
        get() = PlantFormUnits(
            choice("lengths", LengthUnit.entries) == LengthUnit.Inches,
            choice("temperatures", TemperatureUnit.entries) == TemperatureUnit.Fahrenheit,
        )

    /** What Today, the rounds, the widget and the notification follow. */
    fun today() = UserSettings(
        easyDay = text("easyDay")?.let(LocalDate::parse),
        photoReminder = flag("photoReminder") ?: false,
        goodMonthsLine = flag("goodMonthsLine") ?: false,
        stocktakeReminder = flag("stocktakeReminder") ?: false,
        firstFrost = text("firstFrost"),
        lastFrost = text("lastFrost"),
        dailyRound = flag("dailyRound") ?: false,
        wateringReminder = flag("wateringReminder") ?: false,
        backListLength = number("backListLength"),
        roundDays = days("roundDays"),
        cleanWeeks = number("cleanWeeks"),
        latitude = latitude,
        emptyOuterPotMinutes = number("emptyOuterPotMinutes"),
        promisesOnToday = flag("promisesOnToday"),
        notifyAt = text("notifyAt")?.let { DailyReminder.stored(LocalTime.parse(it)) },
        notifyOn = choice("notifyOn", NotifyDays.entries) ?: NotifyDays.EveryDay,
        notifyWeekdays = days("notifyWeekdays"),
        language = language,
        yearHiddenFor = number("yearHiddenFor"),
        dateStyle = choice("dates", DateStyle.entries) ?: DateStyle.DayFirst,
    )
}
