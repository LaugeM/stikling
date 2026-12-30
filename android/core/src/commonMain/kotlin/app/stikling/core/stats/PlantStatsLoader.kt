package app.stikling.core.stats

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.storage.webField
import app.stikling.core.measurements.text
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.bool
import app.stikling.core.model.*
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.timestamp
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** A read-only adapter for the two pages. No permission to write or fetch pictures is needed. */
class PlantStatsLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    private suspend fun records(kind: String) = store.list(space, kind).map { it.data }
    suspend fun results(): ResultsPage = results(
        records(RecordKinds.propagations.name), records(RecordKinds.places.name),
        records(RecordKinds.propagationCareLogs.name), records(RecordKinds.timeline.name), zone,
    )
    suspend fun year(requested: Int?, today: LocalDate, language: String, diedLabels: Set<String>): YearPage =
        readYear(requested ?: today.year, today, language, diedLabels, records(RecordKinds.timeline.name))

    /** Today only uses the deck. The timeline is for the private list of losses, never a title-card input. */
    suspend fun yearPreview(season: Int, today: LocalDate, language: String): YearPage? =
        readYear(season, today, language, emptySet(), emptyList()).takeIf { it.cards.size >= 2 }

    private suspend fun readYear(season: Int, today: LocalDate, language: String, diedLabels: Set<String>,
        timeline: List<JsonObject>): YearPage = year(season, today, language, diedLabels, records(RecordKinds.plants.name),
        records(RecordKinds.propagations.name), records(RecordKinds.photos.name), timeline, zone)

}

internal fun JsonObject.date(field: String) = text(field)?.let(LocalDate::parse)
internal fun JsonObject.at(field: String, zone: TimeZone): Instant =
    if (webField(field) == null) MIN_INSTANT else requireNotNull(timestamp(text(field),zone)) { "Invalid $field." }
internal fun JsonObject.integer(field: String, default: Int? = null): Int? {
    val value = webField(field) ?: return default
    if (value == JsonNull && default == null) return null
    val spelling = (value as? JsonPrimitive)?.content
    require(spelling != null && Regex("[+-]?[0-9]+").matches(spelling)) { "Cannot read $field." }
    return spelling.toInt()
}

internal inline fun <reified E : Enum<E>> enumCode(value: JsonElement?, default: Int): Int {
    if (value == null) return default
    val raw = (value as? JsonPrimitive)?.content ?: error("Expected an enum.")
    return DotNetEnum.parse(raw, enumValues<E>().asList(), true)?.ordinal
        ?: raw.trim().takeIf { it.matches(Regex("[+-]?[0-9]+")) }?.toInt()
        ?: throw IllegalArgumentException("Unrecognised enum: $raw")
}

internal inline fun <reified E : Enum<E>> JsonObject.optionalEnum(field: String): E? =
    (webField(field) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { DotNetEnum.parse(it, enumValues<E>().asList()) }

internal fun JsonObject.id() = requireNotNull(idAt("id"))
internal fun JsonObject.gone(zone: TimeZone) = text("deletedAt")?.let { requireNotNull(timestamp(it, zone)); true } == true

// The form's rooting aid enum is private. These are the six ordinal values read from the same C# enum.
internal enum class Aid { RootingPowder, RootingGel, Cinnamon, WillowWater, HumidityDome, HeatMat }

internal data class Batch(val id:String, val medium:Int, val type:Int, val stage:Int,
    val genus:String?, val place:String?, val aids:List<Int>, val drying:Int?, val start:LocalDate,
    val root:LocalDate?, val first:LocalDate?, val finish:LocalDate?, val past:Int, val failed:Int,
    val left:Int, val name:String) {
    val days get() = root?.let { start.daysUntil(it).coerceAtLeast(0) }
    val growth get() = if (stage == 0 || stage == 1) left else 0
    val succeeded get() = past + if (stage == 2) left else 0
    val dryGroup get() = when { (drying ?: 0) <= 0 -> 0; drying!! < 24 -> 1; else -> 2 }
}

internal fun JsonObject.readBatch(language:String):Batch {
    val type = enumCode<PropagationType>(webField("type"),0)
    val rawAids = webField("rootingAids")
    // StoredJson.WithoutNulls defaults a null list to [] and drops null members, not valid aids beside them.
    val aids = if (rawAids == null || rawAids == JsonNull) emptyList()
        else rawAids.jsonArray.filterNot { it == JsonNull }.map { enumCode<Aid>(it,0) }
    val potted = integer("pottedUpCount",0)!!; val failed = integer("failedCount",0)!!
    val id = id()
    val name = Propagation(id, nickname=text("nickname"), genus=text("genus"), species=text("species"), cultivar=text("cultivar"),
        nameQualifier=optionalEnum<NameQualifier>("nameQualifier"), nameNote=text("nameNote"),
        type=PropagationType.entries.getOrNull(type) ?: PropagationType.Other).displayName(language)
    return Batch(id,enumCode<GrowingMedium>(webField("medium"),6),type,enumCode<PropagationStage>(webField("stage"),0),
        text("genus"),idAt("placeId"),aids,integer("driedForHours"),date("startedOn") ?: MIN_DAY,
        date("rootedOn"),listOfNotNull(date("firstRootOn"),date("firstGerminatedOn")).minOrNull(),date("finishedOn"),potted,failed,
        (integer("initialCount",1)!! - potted - failed - integer("givenAwayCount",0)!! - integer("splitOffCount",0)!!).coerceAtLeast(0),name)
}

internal data class Event(val subject:String?,val subjectType:Int,val kind:Int,val at:Instant,val createdAt:Instant,val known:TimelineEvent?,
    val reason:OutcomeFailure?,val units:Int?,val text:String?) {
    val failed get() = if (known != null) known == TimelineEvent.Failed else
        kind == TimelineKind.Change.ordinal && subjectType == SubjectType.Propagation.ordinal &&
        text?.substringBefore('\n')?.let { Regex("""^\d+ failed(: .+)?$""").matches(it) } == true
}

internal fun JsonObject.event(zone: TimeZone) = Event(idAt("subjectId"),enumCode<SubjectType>(webField("subjectType"),0),
    enumCode<TimelineKind>(webField("kind"),0),at("occurredAt",zone),at("createdAt",zone),optionalEnum("event"),optionalEnum("failReason"),integer("count"),text("text"))
