package app.stikling.core.propagations

import app.stikling.core.care.TimelineKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.plantform.PlantLine
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Duration.Companion.seconds

/** The editable batch's key is supplied by the caller and is retained when a partial create is retried. */
class PropagationFormWrites(private val ctx: WriteContext, private val role: CollectionRole) {
    private val today get() = ctx.now.toLocalDateTime(ctx.zone).date

    /** Save the form and return only those first, photo and parent entries still missing. */
    fun create(batchId: String, fields: JsonObject, photos: List<PlantLogPhoto> = emptyList(),
               existing: RawRecord? = null, parents: List<RawRecord> = emptyList(), timeline: List<RawRecord> = emptyList()): List<RecordWrite> {
        authorize(ctx, role, "propagations")
        val key = id(batchId)
        existing?.let { require(it.key.id == key && it.key.space == ctx.space && it.key.kind == "propagations" && it.data.idAt("id") == key && it.live(ctx)) }
        val pictures = photos.map { it.copy(id = id(it.id)) }
        val data = PropagationFormRow.read(fields, existing?.data, key, today).toMutableMap()
        if (pictures.isNotEmpty() && data["coverPhotoId"] == JsonNull)
            data["coverPhotoId"] = JsonPrimitive(pictures.maxBy { it.takenAt.instant }.id)
        val parent = data["parentPlantId"].string
        val hasParent = parent != null && parents.scoped(ctx, "plants").any { it.key.id == parent && it.live(ctx) }
        val history = if (existing == null) emptyList() else timeline.scoped(ctx, "timeline")
        fun entries(key: String) = history.filter { it.data.idAt("subjectId") == key && it.live(ctx) }.map { it.data }
        fun kind(row: JsonObject): TimelineKind {
            val value = row.webField("kind") ?: return TimelineKind.Created
            val p = value as? JsonPrimitive ?: throw IllegalArgumentException("Invalid timeline kind.")
            val parsed = if (p.isString) DotNetEnum.parse(p.content, TimelineKind.entries, ignoreCase=true)
                else p.intOrNull?.let(TimelineKind.entries::getOrNull)
            return requireNotNull(parsed) { "Invalid timeline kind." }
        }
        val own = entries(key)
        val created = own.map(::kind).contains(TimelineKind.Created)
        val shown = own.flatMap {
            val raw = it.webField("photoIds") ?: JsonArray(emptyList())
            require(raw is JsonArray)
            raw.map { e -> requireNotNull(guid(e.string)) }
        }.toSet()
        val taken = hasParent && entries(parent).map { kind(it) to it.idAt("relatedId") }.any { it.first == TimelineKind.Propagated && it.second == key }
        val day = LocalDate.parse(data.getValue("startedOn").jsonPrimitive.content)
        val at = if (day == today) ctx.now else day.atTime(12, 0).toInstant(ctx.zone)
        val moment = PlantLogMoment(at, ctx.zone.offsetAt(at))
        val first = pictures.map { it.takenAt }.filter { it.instant.toLocalDateTime(ctx.zone).date == day }.minByOrNull { it.instant }
        val start = if (first == null || first.instant >= at) moment else {
            val previous = first.copy(instant = first.instant - 1.seconds)
            if (previous.instant < day.atTime(0,0).toInstant(ctx.zone)) first else previous
        }
        val groups = pictures.groupBy { it.takenAt.instant.toLocalDateTime(ctx.zone).date }.values
        val body = JsonObject(data)
        val ext = PropagationFormRow.unknown(fields)
        return buildList {
            if (existing == null) {
                val row = buildJsonObject {
                    for ((k,v) in body) put(k,v)
                    put("inPlantMedium", inPlant(body)); put("id",key); put("createdAt", formStamp(ctx.now)); put("updatedAt", formStamp(ctx.now)); put("deletedAt",JsonNull)
                    for ((k,v) in ext) put(k,v)
                }
                add(RecordWrite.New(RawRecord.read(ctx.space,"propagations",row.toString())))
            } else {
                val before = PropagationFormRow.read(JsonObject(emptyMap()), existing.data, key, today, original = true)
                add(edit(existing, JsonObject((body.filter { (k,v) -> !PropagationFormRow.equal(k,v,before[k]) } + ext + derived(before,body))), ctx))
            }
            if (!created) add(historyEntry(key,start,"Created",batchLine(body,true)))
            val writer = PlantLogWrites(ctx, role)
            for (group in groups) if (!group.all { it.id in shown })
                addAll(writer.addPhotos(key,group,subjectType = SubjectType.Propagation))
            if (hasParent && !taken) add(historyEntry(parent,moment,"Propagated",batchLine(body,false), key))
        }
    }

    private fun inPlant(data: JsonObject) = data["medium"].string in listOf("Soil","OrchidBark","Leca","Pon")

    private fun derived(before: JsonObject, after: JsonObject): Map<String,JsonElement> =
        if (inPlant(before) == inPlant(after)) emptyMap() else mapOf("inPlantMedium" to JsonPrimitive(inPlant(after)))

    data class Edited(val writes: List<RecordWrite>, val entryId: String?)

    /** Always stamp the form; only meaningful changes add history. Identification gets its own entry. */
    fun update(existing: RawRecord, fields: JsonObject, lookups: PlantLookups = PlantLookups()): Edited {
        authorize(ctx,role,"propagations")
        require(existing.key.space == ctx.space && existing.key.kind == "propagations" && existing.live(ctx))
        val key = existing.key.id
        require(existing.data.idAt("id") == key)
        val before = PropagationFormRow.read(JsonObject(emptyMap()),existing.data,key,today,original=true)
        val after = PropagationFormRow.read(fields,existing.data,key,today,update=true)
        val changes = PropagationFormHistory.changes(before,after,lookups)
        var last: String? = null
        val writes = buildList {
            add(edit(existing,JsonObject(after.filter { (k,v) -> !PropagationFormRow.equal(k,before[k],v) } + PropagationFormRow.unknown(fields) + derived(before,after)),ctx))
            fun addEntry(lines: List<PlantLine>, event: String? = null) {
                val new = FullPlantFormWrites.entry(key,PlantLogMoment(ctx.now),"Change",lines,ctx,event=event).record
                add(RecordWrite.New(RawRecord.read(ctx.space,"timeline",
                    JsonObject(new.data + ("subjectType" to JsonPrimitive("Propagation"))).toString())))
                last = new.key.id
            }
            if (changes.isNotEmpty()) addEntry(changes)
            if (before["nameQualifier"].string != null && after["nameQualifier"] == JsonNull) {
                val hasBotanical = listOf("genus","species","cultivar","nameNote").any { !after[it].string.isNullOrBlank() }
                val named = JsonObject(after + mapOf("id" to JsonPrimitive(key)) +
                    (if (hasBotanical) mapOf("nickname" to JsonNull) else emptyMap()))
                val name = displayName(named)
                addEntry(listOf(PlantLine("IdentifiedAs","Identified as $name",PropagationFormHistory.text(name))),"Identified")
            }
        }
        return Edited(writes,last)
    }

    private fun historyEntry(key: String, at: PlantLogMoment, kind: String, line: PlantLine, related: String? = null): RecordWrite.New {
        val row = FullPlantFormWrites.entry(key,at,kind,listOf(line),ctx).record
        val edits = if (related == null) mapOf("subjectType" to JsonPrimitive("Propagation")) else
            mapOf("relatedType" to JsonPrimitive("Propagation"), "relatedId" to JsonPrimitive(related))
        return RecordWrite.New(RawRecord.read(ctx.space,"timeline", JsonObject(row.data + edits).toString()))
    }

    private fun batchLine(body: JsonObject, started: Boolean): PlantLine {
        val count = body.getValue("initialCount").jsonPrimitive.int
        val type = body.getValue("type").jsonPrimitive.content
        val medium = body.getValue("medium").jsonPrimitive.content
        val words = PropagationFormHistory.words
        val label = count.toString() + "× " + (words[type] ?: type).lowercase() + " in " + (words[medium] ?: medium)
        val key = if (started) "Started" else "BatchOf"
        val english = when {
            body["type"].string == null || body["medium"].string == null -> key
            started -> "Started " + label
            else -> label
        }
        return PlantLine(key, english,
            PropagationFormHistory.number(JsonPrimitive(count)), PropagationFormHistory.en("PropagationType",type),
            PropagationFormHistory.en("GrowingMedium",medium))
    }
}
