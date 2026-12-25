package app.stikling.core.pests

import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal val firstDay = LocalDate(1, 1, 1)

internal fun JsonObject.day(name: String): LocalDate? = text(name)?.let {
    require(it.length == 10 && it[4] == '-' && it[7] == '-') { "Cannot read $name." }
    LocalDate.parse(it).also { day -> require(day.year in 1..9999) }
}

// A missing non-nullable DateOnly gets its CLR default. A present null cannot be deserialized.
internal fun JsonObject.requiredDay(name: String): LocalDate =
    if (webField(name) == null) firstDay else requireNotNull(day(name)) { "Cannot read $name." }

private val stepKeys = listOf("id", "daysAfter", "what", "recipeId", "notes")

// A validation view has no reason to allocate ids; a newly written step without an id needs one.
internal fun planSteps(value: JsonElement?, newId: (() -> String)? = null): JsonElement {
    if (value == null) return JsonArray(emptyList())
    if (value == JsonNull) return JsonNull
    require(value is JsonArray) { "Cannot read planSteps." }
    return JsonArray(value.map { step ->
        if (step == JsonNull) return@map JsonNull
        require(step is JsonObject) { "Cannot read a plan step." }
        val stepId = if (step.webField("id") != null) requireNotNull(step.idAt("id")) { "A step id cannot be null." }
            else newId?.let { id(it()) }
        val days = step.webField("daysAfter")?.let {
            requireNotNull((it as? JsonPrimitive)?.content?.toIntOrNull()) { "Cannot read daysAfter." }
        } ?: 0
        buildJsonObject {
            if (stepId != null) put("id", stepId)
            put("daysAfter", days); put("what", ProblemWrites.str(step.text("what")))
            put("recipeId", ProblemWrites.str(step.idAt("recipeId"))); put("notes", ProblemWrites.str(step.text("notes")))
            for ((k,v) in step) if (stepKeys.none { it.isWebField(k) }) put(k,v)
        }
    })
}

internal fun JsonObject.ids(name: String): List<String> {
    val value = webField(name) ?: return emptyList()
    require(value is JsonArray) { "Cannot read $name." }
    return value.map { requireNotNull(guid((it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content)) }
}

// The strict converter accepts numeric future values. The name is only used for comparisons or saved text.
internal fun <T : Enum<T>> JsonObject.enumName(name: String, choices: List<T>): String {
    val token = webField(name) ?: return choices.first().name
    require(token is JsonPrimitive && token != JsonNull)
    DotNetEnum.parse(token.content, choices, ignoreCase = true)?.let { return it.name }
    val raw = DotNetText.trim(token.content)
    raw.toIntOrNull()?.let { return it.toString() }
    // A combination of valid names can yield an as-yet unnamed numeric value.
    require(token.isString)
    val combined = raw.split(',').fold(0) { bits, part ->
        val ordinal = choices.indexOfFirst { it.name.equals(DotNetText.trim(part), ignoreCase = true) }
        require(ordinal >= 0) { "Cannot read $name." }
        bits or ordinal
    }
    return choices.getOrNull(combined)?.name ?: combined.toString()
}

internal fun stringArray(ids: List<String>) = JsonArray(ids.map(::JsonPrimitive))

// CaseWrites already implements the page rules. Give it a typed view, not the unchecked wire spelling.
internal class FoundCase(val row: RawRecord) {
    val data = row.data
    val pest = data.enumName("pest", Pest.entries)
    val status = data.enumName("status", PestCaseStatus.entries)
    val scope = data.enumName("scope", PestScope.entries)
    val started = data.requiredDay("startedOn")
    val found = data.ids("foundOnPlantIds")
    val picked = data.ids("plantIds")

    fun form(plants: List<String> = picked): CaseForm {
        val interval = data.webField("intervalDays")?.let {
            requireNotNull((it as? JsonPrimitive)?.content?.toIntOrNull()) { "Cannot read intervalDays." }
        } ?: 4
        return CaseForm(Pest.entries.find { it.name == pest } ?: Pest.Other, started,
            PestCaseStatus.entries.find { it.name == status } ?: PestCaseStatus.Resolved, data.day("resolvedOn"),
            PestScope.entries.find { it.name == scope } ?: PestScope.Everywhere, data.idAt("placeId"),
            plants, found, interval, null)
    }

    fun view(): RawRecord {
        val form = form()
        return RawRecord.read(row.key.space, row.key.kind, buildJsonObject {
            put("id", row.key.id); put("pest", form.pest.name); put("scope", form.scope.name)
            put("status", form.status.name); put("startedOn", started.toString())
            put("plantIds", stringArray(picked)); put("foundOnPlantIds", stringArray(found))
            data.day("planStartedOn")?.let { put("planStartedOn", it.toString()) }
            data.day("planStoppedOn")?.let { put("planStoppedOn", it.toString()) }
        }.toString())
    }
}

// A typed PestCase is serialized in declaration order. Unknown extension fields come after the entity fields.
internal val caseKeys = listOf("pest", "startedOn", "status", "resolvedOn", "treatingAgainOn", "scope",
    "placeId", "plantIds", "foundOnPlantIds", "intervalDays", "notes", "planId", "planName", "planSteps",
    "planRepeatAfterDays", "planStartedOn", "planStoppedOn")
internal val baseKeys = listOf("id", "createdAt", "updatedAt", "deletedAt")

internal fun caseValue(d: JsonObject, key: String): JsonElement {
    val v = d.webField(key)
    fun wireEnum(name: String): JsonPrimitive = name.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(name)
    return when (key) {
        "pest" -> wireEnum(d.enumName(key, Pest.entries))
        "scope" -> wireEnum(d.enumName(key, PestScope.entries))
        "status" -> wireEnum(d.enumName(key, PestCaseStatus.entries))
        "startedOn" -> JsonPrimitive(d.requiredDay(key).toString())
        "resolvedOn", "treatingAgainOn", "planStartedOn", "planStoppedOn" -> ProblemWrites.str(d.day(key)?.toString())
        "plantIds", "foundOnPlantIds" -> stringArray(d.ids(key))
        "placeId", "planId" -> ProblemWrites.str(d.idAt(key))
        "intervalDays", "planRepeatAfterDays" -> when {
            v == null && key == "intervalDays" -> JsonPrimitive(4)
            (v == null || v == JsonNull) && key == "planRepeatAfterDays" -> JsonNull
            else -> JsonPrimitive(requireNotNull((v as? JsonPrimitive)?.content?.toIntOrNull()) { "Cannot read $key." })
        }
        "planSteps" -> planSteps(v)
        else -> ProblemWrites.str(d.text(key))
    }
}
