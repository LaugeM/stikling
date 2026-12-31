/** Read-only projections. Edit raw records with JsonEdit so unknown fields survive. */
package app.stikling.core.model

import app.stikling.core.care.AwayStretch
import app.stikling.core.care.CareLog
import app.stikling.core.care.TimelineEntry
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.isWireTimestamp
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.careLogFields
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*
import kotlinx.serialization.json.*

internal const val EMPTY_ID = "00000000-0000-0000-0000-000000000000"
internal val MIN_DAY = LocalDate(1, 1, 1)
internal val MIN_INSTANT = Instant.parse("0001-01-01T00:00:00Z")
const val SETTINGS_ID = "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51"
const val SITTER_SHEET_ID = "b3c8d1e6-7a42-4f09-8e15-2d6a9c4f7b30"

@OptIn(ExperimentalSerializationApi::class)
@PublishedApi
internal val records = Json {
    ignoreUnknownKeys = true
    decodeEnumsCaseInsensitive = true
}

private val intervalNumbers = setOf("every", "fromMonth", "toMonth")
private val intervalNames = intervalNumbers + listOf(
    "id", "kind", "ownKindId", "feedId", "unit", "scope", "onlySemiHydro", "placeId", "tag", "plantIds",
    "startsOn", "notes", "createdAt", "updatedAt", "deletedAt",
)

/** Core reads a care interval's field names in any letter case and its numbers written as text. */
@PublishedApi
internal fun careIntervalFields(stored: JsonObject): JsonObject = JsonObject(
    buildMap {
        for ((key, value) in stored) {
            val name = intervalNames.firstOrNull { it.isWebField(key) } ?: key
            val text = if (name in intervalNumbers) value.string?.toIntOrNull() else null
            put(name, text?.let(::JsonPrimitive) ?: value)
        }
    },
)

private val timelineNames = setOf(
    "createdBy", "subjectType", "subjectId", "occurredAt", "kind", "text", "lines", "event", "failReason", "count",
    "price", "photoIds", "relatedType", "relatedId", "pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn",
    "mentions", "edits", "createdAt", "updatedAt", "deletedAt",
)

private val awayNames = setOf("id", "from", "until", "kind", "deletedAt")

private val placeNames = setOf(
    "name", "roomId", "mergedIntoId", "outdoors", "frostFree", "notes", "windows", "sunHours", "fromWindow", "inTheWay",
    "leftOn", "roundOrder", "map", "createdAt", "updatedAt", "deletedAt",
)

private val lineNames = setOf("key", "args", "text")
private val lineArgNames = setOf("text", "number", "day", "enum", "enums")

/** The history lines of an entry, with their names and their values' names as they are read. */
internal fun historyLines(entry: JsonObject): List<JsonObject> =
    (entry.webField("lines") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { stored ->
        val line = stored.inAnyCase(lineNames)
        val args = line["args"] as? JsonArray ?: return@map line
        JsonObject(line + ("args" to JsonArray(args.map { if (it is JsonObject) it.inAnyCase(lineArgNames) else it })))
    }

/**
 * [names] under the spelling the models have. Core takes a field in any letter case, and the last one wins. A record
 * with nothing to rename is returned as it is.
 */
@PublishedApi
internal fun JsonObject.inAnyCase(names: Set<String>): JsonObject {
    if (keys.none { key -> key !in names && names.any { key.isWebField(it) } }) return this
    return JsonObject(buildMap {
        for ((key, value) in this@inAnyCase) put(names.firstOrNull { key.isWebField(it) } ?: key, value)
    })
}

/** Core's non-null lists keep their default for null; its list converter skips null slots, not other bad values. */
@PublishedApi
internal fun JsonObject.withStoredLists(vararg names: String): JsonObject {
    val replacements = names.mapNotNull { name ->
        when (val value = this[name]) {
            JsonNull -> name to JsonArray(emptyList())
            is JsonArray -> if (JsonNull in value) name to JsonArray(value.filterNot { it == JsonNull }) else null
            else -> null
        }
    }
    return if (replacements.isEmpty()) this else JsonObject(this + replacements)
}

/** The record with the names [T] reads. The web takes a field in any letter case, and so does the app. */
@OptIn(ExperimentalSerializationApi::class)
@PublishedApi
internal inline fun <reified T> asRead(stored: JsonObject): JsonObject {
    val fields = when (T::class) {
        Plant::class -> fieldsInAnyCase(stored, serializer<T>().descriptor).withStoredPlantLists()
        CareInterval::class -> careIntervalFields(stored)
        Plant::class -> fieldsInAnyCase(stored, serializer<T>().descriptor).withStoredPlantTags()
        Place::class -> placeFields(stored)
        CareLog::class -> return careLogFields(stored)
        TimelineEntry::class -> return timelineFields(stored)
        AwayStretch::class -> awayFields(stored)
        Problem::class -> fieldsInAnyCase(stored, serializer<T>().descriptor).withStoredLists("signs")
        PestCase::class -> fieldsInAnyCase(stored, serializer<T>().descriptor).withStoredLists("plantIds", "foundOnPlantIds", "planSteps")
        else -> fieldsInAnyCase(stored, serializer<T>().descriptor)
    }
    return objectsInAnyCase(fields, serializer<T>().descriptor)
}

/** Like StoredJson.WithoutNulls: old null tag lists are empty and nulls between real tags are skipped. */
@PublishedApi
internal fun JsonObject.withStoredPlantTags(): JsonObject = when (val tags = this["tags"]) {
    JsonNull -> JsonObject(this - "tags")
    is JsonArray -> if (JsonNull in tags) JsonObject(this + ("tags" to JsonArray(tags.filterNot { it == JsonNull }))) else this
    else -> this
}

/**
 * The objects inside a record, such as a flag or a line of the history, under the names their models read. The web takes
 * those in any letter case too. A map's keys are data, and are left as they are.
 */
@OptIn(ExperimentalSerializationApi::class)
@PublishedApi
internal fun objectsInAnyCase(fields: JsonObject, type: SerialDescriptor): JsonObject {
    var changed: MutableMap<String, JsonElement>? = null
    for ((name, value) in fields) {
        val at = type.getElementIndex(name)
        if (at == CompositeDecoder.UNKNOWN_NAME) continue
        val read = valueInAnyCase(value, type.getElementDescriptor(at))
        if (read != value) {
            if (changed == null) changed = fields.toMutableMap()
            changed[name] = read
        }
    }
    return changed?.let(::JsonObject) ?: fields
}

@OptIn(ExperimentalSerializationApi::class)
private fun valueInAnyCase(value: JsonElement, type: SerialDescriptor): JsonElement = when {
    type.kind == SerialKind.ENUM && value is JsonPrimitive && type.getElementIndex(value.content) == CompositeDecoder.UNKNOWN_NAME ->
        DotNetEnum.index(value.content, type.elementsCount, true, type::getElementName)
            ?.let { JsonPrimitive(type.getElementName(it)) } ?: value
    type.kind == StructureKind.LIST && value is JsonArray && type.getElementDescriptor(0).kind !is PrimitiveKind ->
        JsonArray(value.map { valueInAnyCase(it, type.getElementDescriptor(0)) })
    type.kind == StructureKind.CLASS && value is JsonObject -> {
        val names = (0 until type.elementsCount).map(type::getElementName).toSet()
        objectsInAnyCase(value.inAnyCase(names), type)
    }
    else -> value
}

/** A history line with its names as the app reads them. */
@PublishedApi
internal fun timelineFields(stored: JsonObject): JsonObject =
    objectsInAnyCase(stored.inAnyCase(timelineNames), TimelineEntry.serializer().descriptor)

/** An away stretch with its names as the app reads them. */
@PublishedApi
internal fun awayFields(stored: JsonObject): JsonObject = stored.inAnyCase(awayNames)

/** A room or spot with its names as the app reads them. */
@PublishedApi
internal fun placeFields(stored: JsonObject): JsonObject = stored.inAnyCase(placeNames)

// The id stays as it is, since the record is kept under it. Deletion and merges are asked about also for a model
// that has no field for them.
@OptIn(ExperimentalSerializationApi::class)
@PublishedApi
internal fun fieldsInAnyCase(stored: JsonObject, type: SerialDescriptor): JsonObject =
    stored.inAnyCase((0 until type.elementsCount).map(type::getElementName).toSet() + "deletedAt" + "mergedIntoId" - "id")

/** These case-list relations are Guid values in Core, although the read model stores their text.
 * Null slots have already been removed. Missing step ids keep the model's older default. */
@PublishedApi
internal fun checkCaseListIds(fields: JsonObject) {
    for (name in listOf("plantIds", "foundOnPlantIds")) {
        (fields[name] as? JsonArray)?.forEach { require(guid(it.string) != null) { "Invalid plant id in $name." } }
    }
    for (step in (fields["planSteps"] as? JsonArray).orEmpty()) {
        (step as? JsonObject)?.get("id")?.let { require(guid(it.string) != null) { "Invalid case step id." } }
    }
}

/** Decode only live records, except for the links left by a merge. */
class RecordReader(private val zone: TimeZone) {
    inline fun <reified T> decode(stored: JsonObject, keepMerges: Boolean = false, keepDeleted: Boolean = false): T? {
        val fields = asRead<T>(stored)
        if (!keepDeleted && fields.hasValue("deletedAt") && !(keepMerges && fields.hasValue("mergedIntoId"))) return null
        if (T::class == PestCase::class) checkCaseListIds(fields)
        return records.decodeFromJsonElement<T>(normalize(fields))
    }

    // Guid fields compare by value. Older timestamps can lack an offset or have more than seven decimals.
    @PublishedApi
    internal fun normalize(fields: JsonObject): JsonObject {
        fun id(value: JsonElement) = guid(value.string)?.takeIf { it != value.string }?.let { JsonPrimitive(it) } ?: value
        return JsonObject(fields.mapValues { (key, value) ->
            when {
                key == "id" || key.endsWith("Id") -> id(value)
                (key.endsWith("Ids") || key == "roundOrder") && value is JsonArray -> JsonArray(value.map(::id))
                key == "planSteps" && value is JsonArray ->
                    JsonArray(value.map { if (it is JsonObject) normalize(it) else it })
                // Decoding reads a timestamp written as Stikling does by itself.
                key.endsWith("At") && value.string?.let(::isWireTimestamp) == false ->
                    timestamp(value.string, zone)?.let { JsonPrimitive(it.toString()) } ?: value
                else -> value
            }
        })
    }
}

/** A recognised value of C#'s JsonStringEnumConverter, including its numeric wire form.
 * A missing field uses the model's default; an unknown value is never replaced with it. */
fun <T : Enum<T>> JsonObject.webChoice(name: String, choices: List<T>, missing: T? = null): T? {
    val value = webField(name) ?: return missing
    return (value as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, choices, ignoreCase = true) }
}

// Only fields using TolerantNullableEnumConverter in Core accept unknown values.
internal abstract class NullableEnumReader<T : Enum<T>>(private val values: List<T>) : KSerializer<T?> {
    override val descriptor = PrimitiveSerialDescriptor("OptionalEnum", PrimitiveKind.STRING).nullable
    override fun deserialize(decoder: Decoder): T? {
        val token = (decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive ?: return null
        if (!token.isString) return null
        return parse(token.content)
    }
    protected open fun parse(text: String): T? = DotNetEnum.parse(text, values)
    override fun serialize(encoder: Encoder, value: T?) = error("Read only")
}

internal object EventReader : NullableEnumReader<TimelineEvent>(TimelineEvent.entries) {
    override fun parse(text: String): TimelineEvent? =
        if (TimelineEvent.Measured.name.equals(DotNetText.trim(text), ignoreCase = true)) TimelineEvent.Measured
        else super.parse(text)
}
internal object QualifierReader : NullableEnumReader<NameQualifier>(NameQualifier.entries)
internal object AnswerReader : NullableEnumReader<StocktakeAnswer>(StocktakeAnswer.entries)
internal object StageReader : NullableEnumReader<FloweringStage>(FloweringStage.entries)
internal object StorageReader : NullableEnumReader<PollenStorage>(PollenStorage.entries)
internal object PromiseOfReader : NullableEnumReader<PromiseOf>(PromiseOf.entries)
internal object PromiseStateReader : NullableEnumReader<PromiseState>(PromiseState.entries)

// Core reads the pattern with its strict converter, which ignores case. Where Core would fail on a name it doesn't
// know, the phone reads null, since it reads the sheet on every load of Today.
internal object VisitsReader : KSerializer<VisitPattern?> {
    override val descriptor = PrimitiveSerialDescriptor("VisitPattern", PrimitiveKind.STRING).nullable
    override fun deserialize(decoder: Decoder): VisitPattern? {
        val token = (decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive ?: return null
        if (!token.isString) return token.content.toIntOrNull()?.let { VisitPattern.entries.getOrNull(it) }
        return VisitPattern.entries.firstOrNull { it.name.equals(token.content, ignoreCase = true) }
    }
    override fun serialize(encoder: Encoder, value: VisitPattern?) = error("Read only")
}

@Serializable
data class HistoryLine(val key: String = "", val args: List<HistoryArg> = emptyList())

/** One value in a history line. Exactly one of the properties is set, as the web writes them. */
@Serializable
data class HistoryArg(
    val text: String? = null,
    val number: JsonElement? = null,
    @SerialName("enum") val enumValue: String? = null,
    @Serializable(with = HistoryEnumsReader::class)
    val enums: List<String>? = null,
    val day: String? = null,
)

/** StoredJson skips null slots in a list of strings. Keep the usual string validation and encoding. */
internal object HistoryEnumsReader : KSerializer<List<String>> by serializer<List<String>>() {
    private val stored = serializer<List<String?>>()
    override fun deserialize(decoder: Decoder) = stored.deserialize(decoder).filterNotNull()
}

@Serializable
data class Attention(val reason: String? = null, val since: LocalDate = MIN_DAY)

@Serializable
data class AttentionLater(val flagSince: LocalDate = MIN_DAY, val from: LooseDate? = null)

@Serializable(with = LooseDateReader::class)
data class LooseDate(val text: String) {
    val start: LocalDate = text.trim().let { value ->
        LocalDate.parse(when (value.length) {
            4 -> "$value-01-01"
            7 -> "$value-01"
            else -> value
        })
    }
}

internal object LooseDateReader : KSerializer<LooseDate> {
    override val descriptor = PrimitiveSerialDescriptor("LooseDate", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder) = LooseDate(decoder.decodeString())
    override fun serialize(encoder: Encoder, value: LooseDate) = error("Read only")
}

sealed interface Subject {
    val id: String
    val nickname: String?
    val genus: String?
    val species: String?
    val cultivar: String?
    val nameQualifier: NameQualifier?
    val nameNote: String?
    val placeId: String?
    val dormantSince: LocalDate?
    val attention: Attention?
    val attentionLater: AttentionLater?
    val isDormant get() = dormantSince != null
}

interface Mergeable {
    val id: String
    val createdAt: Instant
    val deletedAt: Instant?
    val mergedIntoId: String?
    val name: String
}
