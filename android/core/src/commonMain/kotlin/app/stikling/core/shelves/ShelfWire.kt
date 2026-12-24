package app.stikling.core.shelves

import app.stikling.core.storage.webField
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.plantform.PotsTakenName
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

// Utf8Parser consumes the whole quoted value. Unlike JVM Double parsing, it does not
// skip surrounding spaces, accept a hexadecimal mantissa or ignore a type suffix.
private val floating = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")
private val integer = Regex("""[+-]?[0-9]+""")
private val namedFloats = setOf("NaN", "Infinity", "-Infinity")

private fun JsonObject.checkDoubles(vararg keys: String) {
    for (key in keys) webField(key)?.let { token ->
        require(token is JsonPrimitive && token != JsonNull &&
            (floating.matches(token.content) || token.isString && token.content in namedFloats)) { "Unreadable $key." }
    }
}

internal fun JsonObject.checkPosition() = checkDoubles("x", "y")
internal fun JsonObject.requiredGuid(key: String) = if (webField(key) == null) null else requireNotNull(idAt(key))

private fun JsonObject.checkInts(vararg keys: String) {
    for (key in keys) webField(key)?.let { token ->
        require(token is JsonPrimitive && token != JsonNull && integer.matches(token.content) &&
            token.content.toIntOrNull() != null) { "Unreadable $key." }
    }
}

private fun JsonObject.checkBools(vararg keys: String) {
    for (key in keys) if (webField(key) != null) requireNotNull(bool(key))
}

// A strict enum converter allows future Int32 values, but not unknown free-text names.
private fun <T : Enum<T>> JsonObject.checkEnum(key: String, choices: List<T>) {
    webField(key)?.let { token ->
        require(token is JsonPrimitive && token != JsonNull &&
            (DotNetEnum.parse(token.content, choices, true) != null || token.content.trim().toIntOrNull() != null)) {
            "Unreadable $key."
        }
    }
}

internal fun JsonObject.checkShelfPhoto(context: WriteContext) {
    instant("createdAt", context); instant("updatedAt", context); instant("takenAt", context)
    idAt("createdBy"); idAt("receivedHistoryId"); requiredGuid("subjectId")
    text("description"); checkInts("width", "height"); checkBools("isReference", "hiddenFromPublicPage")
    webField("frame")?.takeUnless { it == JsonNull }?.let {
        require(it is JsonObject); it.checkDoubles("x", "y", "zoom")
    }
}

internal fun JsonObject.checkShelfSubject(type: SubjectType, context: WriteContext) {
    instant("createdAt", context); instant("updatedAt", context)
    checkBools("parentIsGuess", "hiddenFromPublicPage")
    checkEnum("medium", GrowingMedium.entries)
    if (type == SubjectType.Plant) {
        checkBools("eatsIt", "livesElsewhere", "waterInOuterPot", "wateringReminder", "favourite")
        checkEnum("origin", PlantOriginName.entries); checkEnum("status", PlantStatus.entries)
        checkEnum("potsTaken", PotsTakenName.entries)
    } else {
        checkEnum("type", PropagationType.entries); checkEnum("stage", PropagationStage.entries)
        dayAt("startedOn"); checkInts("initialCount", "pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount")
    }
}
