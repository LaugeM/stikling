package app.stikling.core.settings

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.webField
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.Weekday
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.*

private val strings = setOf("language", "firstFrost", "lastFrost")
private val flags = setOf("photoReminder", "stocktakeReminder", "goodMonthsLine", "googlePhotos", "errorReportsOff",
    "dailyRound", "wateringReminder", "quarantineNewPlants", "calendarFeed", "highContrast", "reduceMotion", "largeButtons")
private val nullableFlags = setOf("keepScreenOn", "promisesOnToday")
private val numbers = setOf("recentChangesDays", "yearHiddenFor", "backListLength", "cleanWeeks", "quarantineDays",
    "emptyOuterPotMinutes", "ghostOpacity")
private val nullableEnums = mapOf("lengths" to LengthUnit.entries.map { it.name },
    "temperatures" to TemperatureUnit.entries.map { it.name }, "dates" to DateStyle.entries.map { it.name },
    "clock" to ClockStyle.entries.map { it.name }, "textSize" to TextSize.entries.map { it.name })
private val enumNames = mapOf("theme" to ThemeMode.entries.map { it.name }, "notifyOn" to NotifyDays.entries.map { it.name },
    "waterCheck" to WaterCheck.entries.map { it.name }, "everydayNames" to EverydayNameLanguage.entries.map { it.name })
private val weekdays = Weekday.entries.map { it.name }

private fun asString(e: JsonElement) = requireNotNull((e as? JsonPrimitive)?.takeIf { it.isString }?.content)
// The web reader accepts leading signs on quoted numbers, but not whitespace, suffixes or non-ASCII digits.
private val webInteger = Regex("""[+-]?[0-9]+""")
internal val webFloat = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")
private fun webInt(text: String): Int? = text.takeIf(webInteger::matches)?.toIntOrNull()
private fun asInt(e: JsonElement) = requireNotNull((e as? JsonPrimitive)?.content?.let(::webInt))
private fun asDouble(e: JsonElement): Double {
    val p = e as? JsonPrimitive ?: throw IllegalArgumentException("Expected a latitude.")
    return when (p.content) {
        "NaN" -> Double.NaN
        "Infinity" -> Double.POSITIVE_INFINITY
        "-Infinity" -> Double.NEGATIVE_INFINITY
        else -> requireNotNull(p.content.takeIf(webFloat::matches)?.toDoubleOrNull())
    }
}

// Both web enum readers combine comma-separated names by their underlying integer values.
// Only the tolerant nullable reader is case-sensitive and checks that the result is defined.
private fun parsedEnum(text: String, names: List<String>, ignoreCase: Boolean): Int? {
    val name = text.trim()
    webInt(name)?.let { return it }
    var combined = 0
    for (part in name.split(',')) {
        val n = names.indexOfFirst { it.equals(part.trim(), ignoreCase) }
        if (n < 0) return null
        combined = combined or n
    }
    return combined
}

private fun enumIndex(e: JsonElement, names: List<String>): Int {
    val p = e as? JsonPrimitive ?: throw IllegalArgumentException("Expected an enum.")
    return requireNotNull(if (p.isString) parsedEnum(p.content, names, true) else webInt(p.content)) {
        "Unknown enum value."
    }
}

private fun enumValue(e: JsonElement, names: List<String>) = JsonPrimitive(enumIndex(e, names))

// The wire value may omit seconds or the leading zero. Compare times, not their spelling.
private val clockText = Regex("""([0-9]+):([0-9]+)(?::([0-9]+)(?:\.([0-9]{1,7}))?)?""")
private fun asClock(text: String): JsonPrimitive {
    require(text.length in 3..16)
    val part = requireNotNull(clockText.matchEntire(text)) { "Invalid notification time." }.groupValues
    return JsonPrimitive(LocalTime(part[1].toInt(), part[2].toInt(), part[3].ifEmpty { "0" }.toInt(),
        part[4].padEnd(9, '0').toInt()).toString())
}

/** The stored value in one form, whatever way it was written. Throws when the web can't read it. */
internal fun canonical(field: String, e: JsonElement): JsonElement {
    if (e == JsonNull) {
        require(field !in flags && field != "theme" && field != "notifyOn")
        return e
    }
    return when {
        field in flags || field in nullableFlags -> {
            require(e is JsonPrimitive && !e.isString && e.booleanOrNull != null)
            e
        }
        field in strings -> JsonPrimitive(asString(e))
        field in numbers -> JsonPrimitive(asInt(e))
        field == "potUpWarnCm" -> JsonPrimitive(requireNotNull(storedDecimal(e)))
        field == "latitude" -> JsonPrimitive(asDouble(e))
        field in enumNames -> enumValue(e, enumNames.getValue(field))
        field in nullableEnums -> {
            val names = nullableEnums.getValue(field)
            val t = (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val n = t?.let { parsedEnum(it, names, false) }
            if (n != null && n in names.indices) JsonPrimitive(n) else JsonNull
        }
        field == "notifyWeekdays" || field == "roundDays" -> JsonArray(e.jsonArray.map { enumValue(it, weekdays) })
        field == "calendarLeaveOut" -> {
            require(e is JsonArray && e.all { it == JsonNull || (it is JsonPrimitive && it.isString) })
            e
        }
        field == "easyDay" -> asString(e).let {
            require(it.length == 10 && LocalDate.parse(it).year in 1..9999)
            e
        }
        field == "notifyAt" -> asClock(asString(e))
        else -> e
    }
}

/** Weekdays by number. A newer web app can have saved one this version has no name for. */
internal fun storedDays(value: JsonElement?): List<Int> = (value as? JsonArray).orEmpty().map { enumIndex(it, weekdays) }

/** The days as they are stored: in order and by name, or by number for one that has no name here. Null for none. */
internal fun dayNumbers(value: List<Int>): JsonElement =
    if (value.isEmpty()) JsonNull else JsonArray(value.distinct().sorted().map { number ->
        Weekday.entries.getOrNull(number)?.let { JsonPrimitive(it.name) } ?: JsonPrimitive(number)
    })

internal fun sameSetting(name: String, old: JsonElement, wanted: JsonElement): Boolean =
    canonical(name, old) == canonical(name, wanted)

private val knownKeys = (flags + nullableFlags + strings + numbers + enumNames.keys + nullableEnums.keys +
    listOf("potUpWarnCm", "latitude", "roundDays", "notifyWeekdays", "calendarLeaveOut", "easyDay", "notifyAt",
        "id", "createdAt", "updatedAt", "deletedAt")).associateBy(DotNetText::ignoreCaseKey)

/** Check every recognized occurrence before returning a write. Unknown fields belong to other versions. */
internal fun validateSettings(row: JsonObject, c: WriteContext) {
    for ((key, raw) in row) {
        val known = knownKeys[DotNetText.ignoreCaseKey(key)] ?: continue
        when (known) {
            "id" -> require(guid(asString(raw)) != null)
            "createdAt", "updatedAt", "deletedAt" -> if (known != "deletedAt" || raw != JsonNull)
                require(timestamp(asString(raw), c.zone) != null)
            else -> canonical(known, raw)
        }
    }
    requireNotNull(row.webField("id"))
}
