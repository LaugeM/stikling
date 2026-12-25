package app.stikling.core.propagations

import app.stikling.core.storage.isWebField
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.instant
import app.stikling.core.measurements.text as webText
import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.TodayStrings
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** The service receives an already deserialized timeline entry, even when its propagation is missing. */
internal fun validateRemovalEntry(row: JsonObject, c: WriteContext) {
    fun array(obj: JsonObject, field: String, check: (JsonElement) -> Unit) {
        val token = obj.webField(field)?.takeUnless { it == JsonNull } ?: return
        require(token is JsonArray) { "Cannot read $field." }
        token.forEach(check)
    }
    fun date(obj: JsonObject, field: String) {
        obj.webText(field)?.let { require(it.length == 10 && LocalDate.parse(it).year in 1..9999) }
    }
    for (field in listOf("createdAt", "updatedAt", "occurredAt")) row.instant(field, c)
    if (row.webField("deletedAt")?.let { it != JsonNull } == true) row.instant("deletedAt", c)
    for (field in listOf("createdBy", "subjectId", "relatedId", "pestCaseId", "pestTreatmentId")) row.idAt(field)
    require(row.webField("subjectId") != JsonNull)
    row.webField("subjectType")?.let { outcomeEnum<SubjectType>(it) }
    row.webField("relatedType")?.takeUnless { it == JsonNull }?.let { outcomeEnum<SubjectType>(it) }
    row.webField("kind")?.let { outcomeEnum<TimelineKind>(it) }
    row.webText("text")
    row.webField("count")?.takeUnless { it == JsonNull }?.let {
        require(it is JsonPrimitive && it.content.toIntOrNull() != null)
    }
    storedDecimal(row.webField("price"))
    array(row,"photoIds") { requireNotNull(guid(it.string)) }
    date(row,"comesBackOn"); date(row,"cameBackDoneOn")
    array(row,"mentions") { if (it != JsonNull) {
        require(it is JsonObject); it.webField("kind")?.let { value -> outcomeEnum<SubjectType>(value) }
        it.idAt("id"); require(it.webField("id") != JsonNull); it.webText("name")
    } }
    array(row,"edits") { if (it != JsonNull) {
        require(it is JsonObject); it.instant("occurredAt", c); it.instant("replacedAt", c); it.webText("text")
    } }
    array(row,"lines") { line -> if (line != JsonNull) {
        require(line is JsonObject); line.webText("key")
        array(line,"args") { a -> if (a != JsonNull) {
            require(a is JsonObject); a.webText("text"); a.webText("enum"); date(a,"day")
            storedDecimal(a.webField("number"))
            array(a,"enums") { token -> require(token == JsonNull || token.string != null) }
        } }
    } }
}

// .NET invariant casing deliberately leaves U+0130 and U+0131 alone.
private fun lowerBotanical(text: String) = text.split('\u0130').joinToString("\u0130", transform = DotNetText::lower)

/** The name embedded inside the English split history is the name the source had in the caller's UI culture. */
internal fun sourceNameForSplit(data: JsonObject, language: String): String {
    formText(data.webText("nickname"))?.let { return it }
    val g = formText(data.webText("genus"))
    val s = formText(data.webText("species"))
    val botanical = if ((g.orEmpty() + s.orEmpty()).all { it.code < 128 }) WishWrites.displayName(data) else {
        val qualifier = data.webText("nameQualifier")
        val species = s?.takeUnless { qualifier == "Sp" || qualifier == "Unknown" }?.let(::lowerBotanical)
        listOfNotNull(
            g?.let { (if (it.first() == '\u0131') it.first() else it.first().uppercaseChar()) + lowerBotanical(it.drop(1)) },
            when { qualifier == "Cf" && species != null -> "cf."; qualifier == "Aff" && species != null -> "aff."
                qualifier == "Sp" && g != null -> "sp."; else -> null },
            species,
            formText(data.webText("cultivar"))?.trim('\'','"')?.takeIf(String::isNotEmpty)?.let { "'$it'" },
            formText(data.webText("nameNote"))
        ).joinToString(" ").ifEmpty { null }
    }
    return botanical ?: TodayStrings.format(language,
        if (data.webText("nameQualifier") == "Unknown") "Propagations.NameUnknown" else "UnnamedPropagation")
}

/** Keep extension fields and casing in an existing reminder; only actually changed leaves are replaced. */
internal fun renewedReminder(old: JsonObject?, since: String, from: String): JsonObject {
    val result = old.orEmpty().toMutableMap()
    for ((field, value) in listOf("flagSince" to since, "from" to from)) {
        if (old?.webText(field) == value) continue
        val names = old?.keys.orEmpty().filter { it.isWebField(field) }
        names.dropLast(1).forEach(result::remove)
        result[names.lastOrNull() ?: field] = JsonPrimitive(value)
    }
    return JsonObject(result)
}
