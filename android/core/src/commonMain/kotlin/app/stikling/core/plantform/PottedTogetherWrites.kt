package app.stikling.core.plantform

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayStrings
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The plant service's potted-together operations as pure writes. The caller supplies the stored
 * plants and applies the returned writes in order. Only an editor of the collection may write.
 */
object PottedTogetherWrites {
    /** `PlantService.PotTogetherAsync`, including the writes made by `UpdateAsync`. */
    fun potTogether(
        plant: RawRecord,
        into: RawRecord,
        plants: List<RawRecord>,
        date: LocalDate,
        role: CollectionRole,
        ctx: WriteContext,
        lookups: PlantLookups = PlantLookups(),
    ): List<RecordWrite> {
        val session = Session(listOf(plant, into) + plants, role, ctx)
        session.permit(plant)
        session.validateAll()
        require(date <= session.today()) { "date" }
        require(plant.key.id != into.key.id) { "self" }
        val source = session.plant(plant.key.id) ?: plant
        val target = session.plant(into.key.id) ?: into
        require(!session.deleted(source) && !session.deleted(target)) { "deleted" }
        require(PlantRecordRules.readable(source.data) && PlantRecordRules.readable(target.data)) { "record" }
        val targetRow = PlantRow(target.data)
        require(targetRow.inCollection) { "target" }
        require(PlantRow(source.data).inCollection) { "source" }

        val after = LinkedHashMap<String, JsonElement>(source.data)
        after["pottedWithPlantId"] = JsonPrimitive(target.key.id)
        after["pottedWithSince"] = JsonPrimitive(date.toString())
        after["medium"] = JsonPrimitive(targetRow.medium.name)
        after["innerPotId"] = idJson(targetRow, "innerPotId")
        after["outerPotId"] = idJson(targetRow, "outerPotId")
        after["waterInOuterPot"] = JsonPrimitive(targetRow.flag("waterInOuterPot"))
        after["outerPotWatering"] = stringJson(targetRow.text("outerPotWatering"))
        after["reservoirFillCm"] = target.data["reservoirFillCm"]?.takeIf { it != JsonNull }
            ?: source.data["reservoirFillCm"] ?: PlantRow.defaults["reservoirFillCm"] ?: JsonNull
        after["soilMixId"] = idJson(targetRow, "soilMixId")
        after["soilBatchId"] = idJson(targetRow, "soilBatchId")
        after["placeId"] = idJson(targetRow, "placeId")
        session.update(source, after, potTogetherLookups(lookups))

        // The repository lists live plants by id. These saves do not run UpdateAsync.
        val children = session.livePlants().filter { other ->
            other.key.id != source.key.id && other.key.id != target.key.id &&
                PlantRow(other.data).id("pottedWithPlantId") == source.key.id
        }
        for (child in children) {
            session.save(child, mapOf("pottedWithPlantId" to JsonPrimitive(target.key.id)))
        }

        val savedSource = session.plant(source.key.id) ?: source
        val savedTarget = session.plant(target.key.id) ?: target
        val count = PlantRow(savedTarget.data).howMany + PlantRow(savedSource.data).howMany
        session.save(savedTarget, mapOf("count" to countJson(count)))

        val at = session.moment(date)
        val sourceName = displayName(PlantRow((session.plant(source.key.id) ?: savedSource).data))
        val targetName = displayName(PlantRow((session.plant(target.key.id) ?: savedTarget).data))
        session.entry(
            source.key.id, at,
            listOf(PlantLine("PottedTogetherWith", "Potted together with $targetName", textArg(targetName))),
            target.key.id,
        )
        val targetCount = PlantRow(session.plant(target.key.id)?.data ?: savedTarget.data).howMany
        session.entry(
            target.key.id, at,
            listOf(PlantLine("PottedInWithIt", "$sourceName potted in with it, $targetCount in the pot now",
                textArg(sourceName), numberArg(targetCount))),
            source.key.id,
        )
        return session.writes
    }

    /** `PlantService.TakeOutAsync`. A null inner pot is different from a pot id, but not from an omitted one. */
    fun takeOut(
        plant: RawRecord,
        plants: List<RawRecord>,
        date: LocalDate,
        role: CollectionRole,
        ctx: WriteContext,
        innerPotId: String? = null,
        lookups: PlantLookups = PlantLookups(),
    ): List<RecordWrite> {
        val session = Session(listOf(plant) + plants, role, ctx)
        session.permit(plant)
        session.validateAll()
        require(date <= session.today()) { "date" }
        val inner = canonicalId(innerPotId)
        takeOutCurrent(session, plant.key.id, date, inner, takeOutLookups(lookups))
        return session.writes
    }

    /** `PlantService.DeleteAsync`. The id form also covers a plant that is no longer stored. */
    fun delete(plantId: String, plants: List<RawRecord>, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        val id = requireNotNull(guid(plantId)) { "record" }
        val session = Session(plants, role, ctx)
        session.permit(session.plant(id))
        session.validateAll()
        val today = session.today()
        val children = session.livePlants().filter { other ->
            other.key.id != id && PlantRow(other.data).id("pottedWithPlantId") == id
        }
        // Refuse a bad date before the first write, rather than leaving a caller with half an action.
        for (child in children) takeOutOtherId(child, today)
        val current = session.plant(id)
        if (current != null && !session.deleted(current) && PlantRow(current.data).text("pottedWithPlantId") != null)
            takeOutOtherId(current, today)

        for (child in children) takeOutCurrent(session, child.key.id, today, null, PlantLookups())
        val mine = session.plant(id)
        if (mine != null && !session.deleted(mine) && PlantRow(mine.data).text("pottedWithPlantId") != null)
            takeOutCurrent(session, id, today, null, PlantLookups())
        session.softDelete(id)
        return session.writes
    }

    private fun takeOutCurrent(
        session: Session,
        plantId: String,
        date: LocalDate,
        innerPotId: String?,
        lookups: PlantLookups,
    ) {
        val source = session.plant(plantId) ?: throw IllegalArgumentException("record")
        require(!session.deleted(source) && PlantRecordRules.readable(source.data)) { "record" }
        val otherId = takeOutOtherId(source, date)
        val other = if (otherId == source.key.id) null
        else session.plant(otherId)?.takeIf { !session.deleted(it) }
        val after = LinkedHashMap<String, JsonElement>(source.data)
        after["pottedWithPlantId"] = JsonNull
        after["pottedWithSince"] = JsonNull
        after["innerPotId"] = stringJson(innerPotId)
        after["outerPotId"] = JsonNull
        after["waterInOuterPot"] = JsonPrimitive(false)
        after["outerPotWatering"] = JsonNull
        session.update(source, after, lookups)

        val at = session.moment(date)
        val savedSource = session.plant(source.key.id) ?: source
        if (other == null) {
            session.entry(source.key.id, at,
                listOf(PlantLine("TakenOutOfSharedPot", "Taken out of the pot it shared")))
            return
        }

        val savedOther = session.plant(other.key.id) ?: other
        val count = maxOf(1, PlantRow(savedOther.data).howMany - PlantRow(savedSource.data).howMany)
        session.save(savedOther, mapOf("count" to countJson(count)))
        val otherAfter = session.plant(other.key.id) ?: savedOther
        val sourceName = displayName(PlantRow(savedSource.data))
        val otherName = displayName(PlantRow(otherAfter.data))
        session.entry(source.key.id, at,
            listOf(PlantLine("TakenOutOfPotOf", "Taken out of $otherName's pot", textArg(otherName))),
            other.key.id)
        val otherCount = PlantRow(otherAfter.data).howMany
        session.entry(other.key.id, at,
            listOf(PlantLine("PlantTakenOut", "$sourceName taken out, $otherCount in the pot now",
                textArg(sourceName), numberArg(otherCount))),
            source.key.id)
    }

    private fun takeOutOtherId(source: RawRecord, date: LocalDate): String {
        val row = PlantRow(source.data)
        val raw = row.text("pottedWithPlantId")
        require(raw != null) { "notPotted" }
        val other = requireNotNull(guid(raw)) { "record" }
        val since = row.day("pottedWithSince")
        require(since == null || date >= since) { "beforePotted" }
        return other
    }

    private fun potTogetherLookups(lookups: PlantLookups) = PlantLookups(
        places = lookups.places,
        lights = emptyList(),
        potName = lookups.potName,
        mixName = lookups.mixName,
        feedName = { null },
        selfWatering = { false },
    )

    private fun takeOutLookups(lookups: PlantLookups) = PlantLookups(
        places = lookups.places,
        lights = emptyList(),
        potName = lookups.potName,
        mixName = { null },
        feedName = { null },
        selfWatering = { false },
    )

    private class Session(
        records: List<RawRecord>,
        private val role: CollectionRole,
        val ctx: WriteContext,
    ) {
        val writes = mutableListOf<RecordWrite>()
        private val state = mutableMapOf<RecordKey, RawRecord>()

        init {
            for (record in records) state[record.key] = plantAsRead(record)
        }

        fun permit(sample: RawRecord?) {
            require(ctx.space.owner == RecordOwner.Collection) { "role" }
            require(HelperSync.maySend(RecordKinds.plants.name, sample?.json ?: "{}", ctx.createdBy.orEmpty(), role)) {
                "role"
            }
        }

        fun validateAll() {
            for (record in state.values) {
                require(record.key.space == ctx.space && record.key.kind == RecordKinds.plants.name) { "record" }
            }
        }

        fun plant(id: String): RawRecord? = state.values.firstOrNull {
            it.key.space == ctx.space && it.key.kind == RecordKinds.plants.name && it.key.id == id
        }

        fun livePlants(): List<RawRecord> = state.values.filter {
            it.key.space == ctx.space && it.key.kind == RecordKinds.plants.name && !deleted(it)
        }.sortedBy { it.key.id }

        fun deleted(record: RawRecord) = record.data["deletedAt"].let { it != null && it != JsonNull }

        fun today(): LocalDate = ctx.now.toLocalDateTime(ctx.zone).date

        fun moment(date: LocalDate): PlantLogMoment {
            if (date == today()) return PlantLogMoment(ctx.now, ctx.zone.offsetAt(ctx.now))
            val instant = date.atTime(12, 0).toInstant(ctx.zone, TransitionHandler.USE_OFFSET_BEFORE)
            return PlantLogMoment(instant, ctx.zone.offsetAt(instant))
        }

        fun update(record: RawRecord, after: MutableMap<String, JsonElement>, lookups: PlantLookups) {
            val current = plant(record.key.id) ?: record
            FullPlantFormWrites.update(current, after, lookups, ctx).forEach(::add)
        }

        /** A direct repository save, without the normalization and history of UpdateAsync. */
        fun save(record: RawRecord, changes: Map<String, JsonElement>) {
            val current = plant(record.key.id) ?: record
            val after = LinkedHashMap<String, JsonElement>(current.data)
            after.putAll(changes)
            require(PlantRecordRules.readable(JsonObject(after))) { "record" }
            require(PlantRecordRules.valid(PlantRow(after), current.key.id, today())) { "invalid" }
            val stored = current.data
            val created = (stored["createdAt"] as? JsonPrimitive)?.contentOrNull
            if ((timestamp(created, ctx.zone) ?: formEpoch) == formEpoch)
                after["createdAt"] = JsonPrimitive(formStamp(ctx.now))
            after["updatedAt"] = JsonPrimitive(updatedPast(stored, ctx))
            val edits = after.filter { (key, value) -> value != (stored[key] ?: PlantRow.defaults[key]) }
                .map { (key, value) -> JsonEdit.Set(listOf(JsonStep.Field(key)), value) }
            add(RecordWrite.Edit(current.key, edits))
        }

        /** IndexedDbEntityRepository.DeleteAsync, which writes no other kind of record. */
        fun softDelete(id: String) {
            val current = plant(id) ?: return
            if (deleted(current)) return
            val stamp = JsonPrimitive(updatedPast(current.data, ctx))
            add(RecordWrite.Edit(current.key, listOf(
                JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), stamp),
                JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), stamp),
            )))
        }

        fun entry(plantId: String, at: PlantLogMoment, lines: List<PlantLine>, relatedId: String? = null) {
            val stamp = formStamp(ctx.now)
            val row = buildJsonObject {
                put("createdBy", JsonPrimitive(ctx.createdBy))
                put("subjectType", "Plant")
                put("subjectId", plantId)
                put("occurredAt", at.wire())
                put("kind", "Change")
                put("text", lines.joinToString("\n") { it.english })
                put("lines", JsonArray(lines.map { it.json() }))
                put("event", JsonNull)
                put("failReason", JsonNull)
                put("count", JsonNull)
                put("price", JsonNull)
                put("photoIds", JsonArray(emptyList()))
                put("relatedType", if (relatedId == null) JsonNull else JsonPrimitive("Plant"))
                put("relatedId", stringJson(relatedId))
                put("pestCaseId", JsonNull)
                put("pestTreatmentId", JsonNull)
                put("comesBackOn", JsonNull)
                put("cameBackDoneOn", JsonNull)
                put("mentions", JsonNull)
                put("edits", JsonArray(emptyList()))
                put("id", ctx.newId())
                put("createdAt", stamp)
                put("updatedAt", stamp)
                put("deletedAt", JsonNull)
            }
            add(RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.timeline.name, row.toString())))
        }

        private fun add(write: RecordWrite) {
            writes += write
            when (write) {
                is RecordWrite.New -> state[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val current = state[write.key] ?: throw IllegalArgumentException("record")
                    state[write.key] = current.edit(write.edits)
                }
            }
        }
    }

    private fun canonicalId(value: String?): String? = value?.let { requireNotNull(guid(it)) { "record" } }

    private fun idJson(row: PlantRow, key: String): JsonElement {
        val raw = row.data[key] ?: return JsonNull
        if (raw == JsonNull) return JsonNull
        val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(text != null) { "record" }
        return JsonPrimitive(requireNotNull(guid(text)) { "record" })
    }

    private fun stringJson(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

    private fun countJson(count: Int): JsonElement = if (count <= 1) JsonNull else JsonPrimitive(count)

    private fun textArg(value: String) = buildJsonObject {
        put("text", value)
        put("enum", JsonNull)
        put("enums", JsonNull)
        put("number", JsonNull)
        put("day", JsonNull)
    }

    private fun numberArg(value: Int) = buildJsonObject {
        put("text", JsonNull)
        put("enum", JsonNull)
        put("enums", JsonNull)
        put("number", value)
        put("day", JsonNull)
    }

    /** Plant.DisplayName, including the two resource fallbacks used when no name is stored. */
    internal fun displayName(plant: PlantRow, danish: Boolean = false): String {
        formText(plant.text("nickname"))?.let { return it }
        val qualifier = plant.tolerant("nameQualifier", SurenessName.entries)
        val genus = formText(plant.text("genus"))?.let {
            it.first().uppercaseChar() + DotNetText.lower(it.drop(1))
        }
        val species = formText(plant.text("species"))?.let(DotNetText::lower)
            ?.takeIf { qualifier != SurenessName.Sp && qualifier != SurenessName.Unknown }
        val cultivar = formText(plant.text("cultivar"))?.trim('\'', '"')?.ifEmpty { null }
        val parts = mutableListOf<String>()
        genus?.let(parts::add)
        if (qualifier == SurenessName.Cf && species != null) parts += "cf."
        else if (qualifier == SurenessName.Aff && species != null) parts += "aff."
        else if (qualifier == SurenessName.Sp && genus != null) parts += "sp."
        species?.let(parts::add)
        cultivar?.let { parts += "'$it'" }
        formText(plant.text("nameNote"))?.let(parts::add)
        if (parts.isNotEmpty()) return parts.joinToString(" ")
        val key = if (qualifier == SurenessName.Unknown) "Plants.NameUnknown" else "NameNone"
        return TodayStrings.format(if (danish) "da" else "en", key)
    }
}
