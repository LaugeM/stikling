package app.stikling.core.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val offFromTheStart = listOf(
    "photoReminder", "goodMonthsLine", "stocktakeReminder", "googlePhotos", "errorReportsOff",
    "dailyRound", "wateringReminder", "quarantineNewPlants", "calendarFeed", "highContrast",
    "reduceMotion", "largeButtons",
)

private val emptyFromTheStart = listOf(
    "language", "easyDay", "promisesOnToday", "firstFrost", "lastFrost", "everydayNames",
    "recentChangesDays", "yearHiddenFor", "backListLength", "waterCheck", "roundDays", "cleanWeeks",
    "latitude", "quarantineDays", "potUpWarnCm", "emptyOuterPotMinutes", "calendarLeaveOut",
    "notifyAt", "notifyWeekdays", "ghostOpacity", "lengths", "temperatures", "dates", "clock",
    "textSize", "keepScreenOn",
)

/** What each field of UserSettings in Stikling.Core starts as. The golden vectors fail when one is missing here. */
internal val settingDefaults: Map<String, JsonElement> =
    offFromTheStart.associateWith { JsonPrimitive(false) } +
        emptyFromTheStart.associateWith { JsonNull } +
        mapOf("theme" to JsonPrimitive("System"), "notifyOn" to JsonPrimitive("EveryDay"))

/**
 * Whether [local] is a record as the web app saves it, with every field in it. The web app has
 * written these two since its first version, and this app writes neither on its own.
 */
internal fun holdsEverySetting(local: JsonObject): Boolean = "theme" in local && "photoReminder" in local

/**
 * Whether a field of a record with every setting was changed here, as SyncService.Merge decides it. A
 * field this version doesn't know has no default to compare with, so the one in [theirs] is kept.
 */
internal fun settingChanged(name: String, value: JsonElement, theirs: JsonObject): Boolean =
    settingDefaults[name]?.let { it != value } ?: (name !in theirs)
