package app.stikling.core.propagations

import app.stikling.core.plantform.updatedPast
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.care.WateringForm
import app.stikling.core.model.*
import app.stikling.core.plantform.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class PotUpRequest(
    val count: Int,
    val date: LocalDate,
    val nickname: String? = null,
    val placeId: String? = null,
    val medium: GrowingMedium = GrowingMedium.Soil,
    val potId: String? = null,
    val soilMixId: String? = null,
    val onePot: Boolean = false,
    val intoPlantId: String? = null,
    val plantIds: List<String>? = null,
    val soilBatchId: String? = null,
)

private enum class KeepVerdict { Keep, Pass, Undecided }

private fun reference(value: String?) = JsonPrimitive(value?.let { requireNotNull(guid(it)) })

private val plantNames = newPlantFormDefaults().keys + listOf("createdAt", "updatedAt", "deletedAt") - "id"

/** Pass the current collection's records. Apply the returned writes in order in one transaction. */
class PotUpWrites(private val context: WriteContext, private val role: CollectionRole) {
    private val reader = RecordReader(context.zone)
    private val today = context.now.toLocalDateTime(context.zone).date
    private val history = PotUpHistory(context)
    private val stamp = JsonPrimitive(formStamp(context.now))

    init {
        require(context.space.owner == RecordOwner.Collection)
    }

    fun addNote(batch: RawRecord, text: String, day: LocalDate? = null, comesBackOn: LocalDate? = null,
        picked: List<JsonObject> = emptyList()): RecordWrite.New {
        require(!row(batch, "propagations").batchPresent("deletedAt"))
        val note = requireNotNull(formText(text))
        require(day == null || day in MIN_DAY..today)
        require(comesBackOn == null || comesBackOn > today)
        val fields = buildJsonObject { put("kind", "Note"); put("createdBy", JsonPrimitive(context.createdBy)) }
        require(HelperSync.maySend("timeline", fields.toString(), context.createdBy.orEmpty(), role))
        return history.note(batch.key.id, note, day, comesBackOn, picked)
    }

    /** Supply the same plant ids and their current history when retrying an interrupted save. */
    fun potUp(
        record: RawRecord, request: PotUpRequest, plants: List<RawRecord>, photos: List<RawRecord>,
        propagationCareLogs: List<RawRecord>, timeline: List<RawRecord>,
    ): List<RecordWrite> {
        require(role == CollectionRole.Editor)
        val data = row(record, "propagations")
        require(!data.batchPresent("deletedAt"))
        val batch = requireNotNull(reader.decode<Propagation>(data))
        val counted = count(record, data, batch, request)
        val byId = plants.associateBy { it.key.id }
        require(byId.size == plants.size)
        val live = plants.mapNotNull { raw ->
            val plant = row(raw, "plants")
            if (plant.batchPresent("deletedAt")) null else raw.key.id to plant
        }.toMap()
        val target = request.intoPlantId?.let { id ->
            val key = requireNotNull(guid(id))
            val plant = requireNotNull(live[key])
            require(reader.decode<Plant>(plant)?.inCollection == true)
            byId.getValue(key)
        }
        val single = request.onePot || target != null
        val size = if (single) 1 else request.count
        require(request.plantIds == null || request.plantIds.size >= size)
        val ids = List(size) { i -> requireNotNull(guid(request.plantIds?.get(i) ?: context.newId())) }
        require(ids.distinct().size == ids.size)
        val parent = live[data.id("parentPlantId")]
        val cover = cover(batch.id, data.id("coverPhotoId"), request.date, photos)
        val children = ids.mapIndexed { i, id ->
            require(id != target?.key?.id && id != data.id("parentPlantId"))
            if (id in byId) require(live[id]?.batchId("fromPropagationId") == batch.id)
            val child = newPlant(id, batch, data, parent, request, i, single, cover)
            // A retry writes over the plant that is stored, so its time has to pass that one's
            val previous = byId[id] ?: return@mapIndexed child
            child.edit(listOf(set("updatedAt", JsonPrimitive(updatedPast(previous.data, context)))))
        }
        require(timeline.all { it.key.space == context.space && it.key.kind == "timeline" })
        val created = if (ids.none { it in byId }) emptySet() else timeline.mapNotNull { raw ->
            val entry = raw.data
            if (!entry.batchPresent("deletedAt") && entry.value("kind", TimelineKind.Created) == TimelineKind.Created)
                entry.id("subjectId") else null
        }.toSet()
        val watering = lastWatering(batch.id, propagationCareLogs)
        val names = children.map { displayName(it.data) }
        return buildList {
            for (child in children) {
                val id = child.key.id
                val previous = byId[id]
                // A retry replaces the original plant fields but keeps extensions from newer clients.
                add(if (previous == null) RecordWrite.New(child) else edit(previous, child.data))
                if (previous == null || id !in created) add(history.created(id, batch.id, request.date))
            }
            add(counted)
            if (watering != null) for (id in ids) add(carriedWatering(id, watering))
            if (target != null) addAll(join(children.single(), names.single(), target, request, byId, live))
            add(history.counted(batch, request, names, ids.singleOrNull()))
        }
    }

    private fun row(record: RawRecord, kind: String): JsonObject {
        require(record.key.space == context.space && record.key.kind == kind)
        return read(record)
    }

    /** The record under the names used here, the way the web reads it. */
    private fun read(record: RawRecord): JsonObject = when (record.key.kind) {
        "propagations" -> record.data.asBatchRead()
        "plants" -> PlantRecordRules.choicesAsRead(record.data.inAnyCase(plantNames))
        else -> record.data
    }

    private fun count(record: RawRecord, data: JsonObject, batch: Propagation, request: PotUpRequest): RecordWrite.Edit {
        require(batch.isActive && request.date in batch.startedOn..today)
        val used = listOf(batch.pottedUpCount, batch.failedCount, batch.givenAwayCount, batch.splitOffCount)
        require(used.all { it >= 0 } && request.count > 0 && used.sumOf { it.toLong() } + request.count <= batch.initialCount)
        val done = request.count == batch.remainingCount
        validateBatch(data, batch, done, today)
        return update(record, buildJsonObject {
            put("pottedUpCount", batch.pottedUpCount + request.count)
            if (done) {
                put("stage", "Done")
                if (batch.finishedOn == null) put("finishedOn", request.date.toString())
                for (key in listOf("dormantSince", "attention", "attentionLater"))
                    if (data.hasValue(key)) put(key, JsonNull)
            }
        })
    }

    private fun cover(id: String, chosen: String?, day: LocalDate, photos: List<RawRecord>): String? {
        val own = photos.mapNotNull {
            val data = row(it, "photos")
            // A GUID only identifies a subject within its kind. An identically numbered pot/plant
            // is not this propagation, even if the batch happens to point at its photo as a cover.
            if (it.isLiveForLinks() && data.id("id") == it.key.id && data.id("subjectId") == id &&
                data.value("subjectType", SubjectType.Plant) == SubjectType.Propagation) reader.decode<Photo>(data) else null
        }.filterNot { it.isReference }
        if (chosen != null && own.any { it.id == chosen }) return chosen
        return own.filter { it.takenAt.toLocalDateTime(context.zone).date <= day }.maxByOrNull { it.takenAt }?.id
    }

    private fun lastWatering(id: String, logs: List<RawRecord>): LocalDate? {
        val latest = logs.mapNotNull {
            val data = row(it, "propagationCareLogs")
            if (data.id("propagationId") == id && !data.batchPresent("deletedAt")) reader.decode<PropagationCareLog>(data) else null
        }.filter { it.kind == PropagationCareKind.Watered || it.kind == PropagationCareKind.ChangedWater }
            .maxWithOrNull(compareBy<PropagationCareLog> { it.occurredOn }.thenBy { it.createdAt })
        return latest?.takeIf { it.kind == PropagationCareKind.Watered }?.occurredOn
    }

    private fun carriedWatering(id: String, day: LocalDate): RecordWrite.New {
        require(day <= today)
        // The carried log never includes feed, even when the new pot has a reservoir.
        val write = RoundWrites.water(Plant(id), WateringForm.TopWatered, day, TodayData(), emptyList(), context)
            .single() as RecordWrite.New
        return RecordWrite.New(write.record.edit(listOf(set("createdAt", stamp), set("updatedAt", stamp))))
    }

    private fun newPlant(
        id: String, batch: Propagation, data: JsonObject, parent: JsonObject?, request: PotUpRequest,
        index: Int, single: Boolean, cover: String?,
    ): RawRecord {
        val number = batch.pottedUpCount + index + 1
        val numbered = request.count != 1 || batch.pottedUpCount != 0
        val nick = formText(request.nickname)?.let { if (numbered && !single) "$it $number" else it }
        val code = collectionNumber(data)?.let { if (numbered) it + number else it }
        val plant = newPlantFormDefaults().toMutableMap()
        plant["id"] = JsonPrimitive(id)
        plant["nickname"] = JsonPrimitive(nick)
        plant["collectionNumber"] = JsonPrimitive(code)
        for (key in listOf("genus", "species", "cultivar", "nameNote", "source", "parentIsGuess",
            "verdictReason", "verdictRating")) data[key]?.let { plant[key] = it }
        for (key in listOf("sellerId", "parentPlantId")) plant[key] = reference(data[key].string)
        val verdict = data["verdict"].string?.let { DotNetEnum.parse(it, KeepVerdict.entries) }
        plant["verdict"] = JsonPrimitive(verdict?.name)
        plant["nameQualifier"] = JsonPrimitive(batch.nameQualifier?.name)
        plant["origin"] = JsonPrimitive(if (batch.type == PropagationType.Seed) "GrownFromSeed" else "Propagated")
        plant["acquiredOn"] = JsonPrimitive(request.date.toString())
        plant["placeId"] = reference(request.placeId)
        plant["medium"] = JsonPrimitive(request.medium.name)
        plant["innerPotId"] = reference(request.potId)
        if (request.medium == GrowingMedium.Soil) {
            plant["soilMixId"] = reference(request.soilMixId)
            plant["soilBatchId"] = reference(request.soilBatchId)
        }
        plant["fromPropagationId"] = JsonPrimitive(batch.id)
        plant["coverPhotoId"] = JsonPrimitive(cover)
        if (single && request.count > 1) plant["count"] = JsonPrimitive(request.count)
        if (parent != null) {
            for (key in listOf("likesLight", "likesWater", "likesHumidity", "growingSeason", "restHow",
                "lowestTemperature", "eatsIt")) parent[key]?.let { plant[key] = it }
            plant["goodMonths"] = goodMonths(parent["goodMonths"] as? JsonObject)
        }
        plant["createdAt"] = stamp
        plant["updatedAt"] = stamp
        val fields = JsonObject(plant)
        validatePlant(fields, today)
        return RawRecord.read(context.space, "plants", fields.toString())
    }

    private fun join(
        child: RawRecord, name: String, target: RawRecord, request: PotUpRequest,
        byId: Map<String, RawRecord>, live: Map<String, JsonObject>,
    ): List<RecordWrite> = buildList {
        val id = child.key.id
        val into = target.key.id
        val data = live.getValue(into)
        val pot = requireNotNull(reader.decode<Plant>(data))
        val first = requireNotNull(reader.decode<Plant>(child.data))
        val changes = buildJsonObject {
            put("pottedWithPlantId", into)
            put("pottedWithSince", request.date.toString())
            put("medium", pot.medium.name)
            put("waterInOuterPot", pot.waterInOuterPot)
            for (field in listOf("innerPotId", "outerPotId", "soilMixId", "soilBatchId", "placeId"))
                put(field, reference(data[field].string))
            put("outerPotWatering", data["outerPotWatering"] ?: JsonNull)
            put("reservoirFillCm", data["reservoirFillCm"] ?: JsonNull)
            if (first.growingSeason?.name !in listOf("Summer", "Winter")) put("restHow", JsonNull)
            if (!child.data.hasValue("parentPlantId")) put("parentIsGuess", false)
            if (WateringForms.of(first, emptyMap()) != WateringForms.of(pot, emptyMap())) put("wateringSince", today.toString())
        }
        add(updatePlant(child, changes))
        history.changes(id, request, data, pot.medium)?.let { add(it) }
        for ((other, fields) in live) {
            if (other != into && other != id && fields.id("pottedWithPlantId") == id)
                add(updatePlant(byId.getValue(other), buildJsonObject { put("pottedWithPlantId", into) }))
        }
        val total = (data.int("count") ?: 1) + request.count
        add(updatePlant(target, buildJsonObject { put("count", total) }))
        add(history.together(id, into, request.date, displayName(data)))
        add(history.joined(into, id, request.date, name, total))
    }

    private fun updatePlant(record: RawRecord, fields: JsonObject): RecordWrite.Edit {
        validatePlant(JsonObject(read(record) + fields), today)
        return update(record, fields)
    }

    private fun update(record: RawRecord, fields: JsonObject): RecordWrite.Edit {
        val data = read(record)
        return edit(record, buildJsonObject {
            for ((key, value) in fields) put(key, value)
            if ((timestamp(data["createdAt"].string, context.zone) ?: formEpoch) == formEpoch) put("createdAt", stamp)
            put("updatedAt", updatedPast(record.data, context))
        })
    }

    private fun edit(record: RawRecord, fields: JsonObject): RecordWrite.Edit {
        val original = read(record)
        return RecordWrite.Edit(record.key, fields.filter { (key, value) -> key != "id" && original[key] != value }
            .flatMap { (key, value) -> record.data.setEdits(key, value) })
    }

    private fun set(key: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(key)), value)
}
