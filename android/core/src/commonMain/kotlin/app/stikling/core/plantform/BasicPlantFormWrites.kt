package app.stikling.core.plantform

import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** A new nickname-only plant, with an optional place and no photos. Creation uses an unused id. */
object BasicPlantFormWrites {
    private val defaults = newPlantFormDefaults()
    private val basic = setOf("nickname", "placeId", "id", "createdAt", "updatedAt", "deletedAt")
    private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
    private fun checkRole(role: CollectionRole, ctx: WriteContext) {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection) { "role" }
    }
    fun createFirst(name: String?, placeId: String?, extensions: JsonObject, role: CollectionRole,
                    ctx: WriteContext): List<RecordWrite> {
        checkRole(role, ctx)
        require(name != null && formText(name) != null) { "name" }
        require(extensions.keys.none { it in defaults }) { "extension" }
        val stamp = JsonPrimitive(formStamp(ctx.now))
        val id = ctx.newId()
        val data = LinkedHashMap(defaults)
        data["nickname"] = JsonPrimitive(name)
        data["placeId"] = text(placeId)
        data["id"] = JsonPrimitive(id)
        data["createdAt"] = stamp
        data["updatedAt"] = stamp
        data.putAll(extensions)
        return listOf(RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.plants.name, JsonObject(data).toString())),
            history(id, "Created", "AddedToCollection", "Added to collection", emptyList(), ctx))
    }

    /** Refuses advanced records instead of skipping their full form's normalization and history. */
    fun editBasic(before: RawRecord, name: String?, placeId: String?, placeName: (String) -> String?,
                  role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        checkRole(role, ctx)
        require(before.key.space == ctx.space && before.key.kind == RecordKinds.plants.name) { "record" }
        val data = before.data
        require(data["deletedAt"].let { it == null || it == JsonNull }) { "deleted" }
        require(defaults.all { (key, value) -> key in basic || key !in data || data[key] == value }) { "advancedForm" }
        require(name != null && formText(name) != null) { "name" }
        val previousText = (data["updatedAt"] as? JsonPrimitive)?.contentOrNull

        val changes = mutableListOf<JsonEdit>()
        fun change(key: String, value: JsonElement) {
            changes += JsonEdit.Set(listOf(JsonStep.Field(key)), value)
        }
        if (name != (data["nickname"] as? JsonPrimitive)?.contentOrNull) change("nickname", JsonPrimitive(name))
        val old = (data["placeId"] as? JsonPrimitive)?.contentOrNull
        if (old != placeId) change("placeId", text(placeId))
        if ((timestamp((data["createdAt"] as? JsonPrimitive)?.contentOrNull, ctx.zone) ?: formEpoch) == formEpoch) change("createdAt", JsonPrimitive(formStamp(ctx.now)))
        change("updatedAt", JsonPrimitive(formUpdated(previousText, ctx)))
        val writes = mutableListOf<RecordWrite>(RecordWrite.Edit(before.key, changes))
        if (old == placeId) return writes
        val from = old?.let(placeName)
        val to = placeId?.let(placeName)
        if (placeId != null && (to == null || formTextKey(from) == formTextKey(to))) return writes
        val entry = when {
            to == null && from == null -> history(before.key.id, "Change", "RemovedFromRoom", "Removed from its room", emptyList(), ctx)
            to == null -> history(before.key.id, "Change", "RemovedFrom", "Removed from " + from, listOf(requireNotNull(from)), ctx)
            old == null -> history(before.key.id, "Change", "PlacedIn", "Placed in " + to, listOf(to), ctx)
            from == null -> history(before.key.id, "Change", "MovedTo", "Moved to " + to, listOf(to), ctx)
            else -> history(before.key.id, "Change", "MovedFromTo", "Moved from " + from + " to " + to, listOf(from, to), ctx)
        }
        return writes + entry
    }

    private fun history(id: String, kind: String, line: String, english: String, args: List<String>, ctx: WriteContext): RecordWrite.New {
        val stamp = formStamp(ctx.now)
        val row = buildJsonObject {
            put("createdBy", text(ctx.createdBy)); put("subjectType", "Plant"); put("subjectId", id)
            put("occurredAt", stamp); put("kind", kind); put("text", english)
            put("lines", JsonArray(listOf(buildJsonObject {
                put("key", line); put("args", JsonArray(args.map { arg -> buildJsonObject {
                    put("text", arg); listOf("enum", "enums", "number", "day").forEach { put(it, JsonNull) }
                } }))
            })))
            listOf("event", "failReason", "count", "price").forEach { put(it, JsonNull) }
            put("photoIds", JsonArray(emptyList()))
            listOf("relatedType", "relatedId", "pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn", "mentions")
                .forEach { put(it, JsonNull) }
            put("edits", JsonArray(emptyList())); put("id", ctx.newId()); put("createdAt", stamp)
            put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.timeline.name, row.toString()))
    }
}
