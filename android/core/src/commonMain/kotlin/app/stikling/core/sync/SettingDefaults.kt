package app.stikling.core.sync

import app.stikling.core.settings.sameSetting
import app.stikling.core.storage.webField
import app.stikling.core.storage.isWebField
import app.stikling.core.model.inAnyCase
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
 * Whether [local] is a record as the web app saves it, with every field its version knew. Every
 * version of the web app writes `deletedAt`, also when it is null. This app leaves it out of the
 * settings it creates, so the answer is right for an older web version with fewer fields and for a
 * phone where many settings were picked.
 */
internal fun holdsEverySetting(local: JsonObject): Boolean = local.webField("deletedAt") != null

/**
 * The settings in [local] that were picked by the person and go on top of [theirs]. In a sparse
 * record that is every field, also one with the default value. In a record from the web app or a
 * backup a default can't be told from a field nobody touched, so [theirs] is kept there, as in
 * SyncService.Merge. The same goes for a field this version doesn't know that both have. A field
 * that an older web version left out was never picked there.
 */
internal fun pickedSettings(local: JsonObject, theirs: JsonObject): Map<String, JsonElement> {
    val whole = holdsEverySetting(local)
    val effective = local.inAnyCase(settingDefaults.keys)
    return buildMap {
        for ((name, value) in effective) {
            if (SyncRules.keptWhenDeleted.any { it.isWebField(name) }) continue
            val default = settingDefaults[name]
            if (whole) {
                if (default == null && theirs.webField(name) != null) continue
                if (default == value) continue
                if (default is JsonPrimitive && default.isString &&
                    runCatching { sameSetting(name, value, default) }.getOrDefault(false)) continue
            }
            put(name, value)
        }
    }
}

/** The first settings record made on this device. It holds only what was picked. */
internal fun firstSettings(id: String, stamp: String, name: String, value: JsonElement) = JsonObject(
    mapOf("id" to JsonPrimitive(id), name to value, "createdAt" to JsonPrimitive(stamp), "updatedAt" to JsonPrimitive(stamp)),
)
