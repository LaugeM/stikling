package app.stikling.core.pots

import app.stikling.core.care.SubjectType

import app.stikling.core.sync.updatedToPass
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.authoredFirstByCreatedAt
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.offsetAt
import kotlinx.serialization.json.*
import kotlin.time.Instant

// JsonSerializerOptions.Web reads recognised names case-insensitively; the last occurrence wins.
private fun JsonObject.storedKey(key: String) = keys.lastOrNull {
    DotNetText.ignoreCaseKey(it) == DotNetText.ignoreCaseKey(key)
} ?: key

internal fun JsonObject.storedValue(key: String) = get(storedKey(key))

/** A typed container may match a pot that is already stored, so choosing it need not write anything. */
data class ContainerChoice(val potId: String?, val name: String?, val writes: List<RecordWrite>)
data class PotDeletion(val photoIds: List<String>, val writes: List<RecordWrite>)

/** The writes made by PotService. Pass records from one collection, including pot tombstones. */
object PotWrites {
    private val pots = RecordKinds.pots.name

    private fun access(context: WriteContext, role: CollectionRole) {
        require(context.space.owner == RecordOwner.Collection &&
            HelperSync.maySend(pots, "{}", context.createdBy.orEmpty(), role)) { "This role cannot change pots here." }
    }

    private fun scoped(rows: List<RawRecord>, kind: String, context: WriteContext) {
        require(rows.all { it.key.space == context.space && it.key.kind == kind }) { "The collection or record kind does not match." }
        require(rows.map { it.key.id }.distinct().size == rows.size) { "A stored record must occur only once." }
    }

    private fun JsonObject.text(key: String): String? {
        val value = storedValue(key) ?: return null
        if (value == JsonNull) return null
        require(value is JsonPrimitive && value.isString) { "Cannot read $key as text." }
        return value.content
    }

    private fun JsonObject.id(key: String): String? {
        require(key != "subjectId" || storedValue(key) != JsonNull) { "A stored subjectId cannot be null." }
        return text(key)?.let { requireNotNull(guid(it)) { "Cannot read $key as an id." } }
    }
    private fun JsonObject.date(key: String, context: WriteContext): Instant? {
        require(key == "deletedAt" || storedValue(key) != JsonNull) { "A stored $key cannot be null." }
        return text(key)?.let { requireNotNull(timestamp(it, context.zone)) { "Cannot read $key as a timestamp." } }
    }

    private fun JsonObject.forPropagation(): Boolean {
        val value = storedValue("forPropagation") ?: return false
        require(value is JsonPrimitive && !value.isString) { "Cannot read forPropagation." }
        return requireNotNull(value.booleanOrNull) { "Cannot read forPropagation." }
    }

    // ContainerName.Clean uses Char.IsWhiteSpace, including the next-line character.
    private fun clean(text: String?): String? = text?.let {
        buildString {
            var gap = false
            for (ch in it) if (DotNetText.isWhiteSpace(ch)) gap = isNotEmpty() else {
                if (gap) append(' ')
                append(ch)
                gap = false
            }
        }.ifEmpty { null }
    }

    private class Containers(rows: List<RawRecord>, val context: WriteContext) {
        val byId = rows.associateBy { it.key.id }
        private fun live(row: RawRecord) = row.data.date("deletedAt", context) == null && row.data.forPropagation()
        private fun matches(row: RawRecord, nameKey: String) =
            live(row) && clean(row.data.text("name"))?.let(DotNetText::ignoreCaseKey) == nameKey

        fun named(nameKey: String, current: String? = null): RawRecord? {
            current?.let { byId[it] }?.takeIf { matches(it, nameKey) }?.let { return it }
            return authoredFirstByCreatedAt(byId.values.filter { matches(it, nameKey) },
                { it.data.date("createdAt", context) }, { it.key.id }).firstOrNull()
        }
    }

    private fun wireStamp(time: Instant, offset: UtcOffset = UtcOffset.ZERO): String = RecordStamp.text(time, offset).let {
        it.take(19) + it.substring(19, 27).trimEnd('0').trimEnd('.') + it.substring(27)
    }

    private fun make(id: String, name: String, owned: Int, context: WriteContext, at: Instant = context.now): RecordWrite.New {
        val stamp = wireStamp(at)
        val data = buildJsonObject {
            put("group", "Standalone"); put("forPropagation", true); put("name", name); put("material", "Plastic")
            for (key in listOf("colour", "topCm", "bottomCm", "heightCm", "rimMm")) put(key, JsonNull)
            put("owned", owned); put("selfWatering", JsonNull); put("notes", JsonNull); put("coverPhotoId", JsonNull)
            put("id", id); put("createdAt", stamp); put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, pots, data.toString()))
    }

    /** Choose the current match, else a person's match, else the oldest inferred one, else make one. */
    fun chooseContainer(text: String?, currentId: String?, storedPots: List<RawRecord>,
                        context: WriteContext, role: CollectionRole): ContainerChoice {
        access(context, role)
        val name = clean(text) ?: return ContainerChoice(null, null, emptyList())
        scoped(storedPots, pots, context)
        val all = Containers(storedPots, context)
        val current = currentId?.let { requireNotNull(guid(it)) }
        val found = all.named(DotNetText.ignoreCaseKey(name), current)
        if (found != null) return ContainerChoice(found.key.id, found.data.text("name"), emptyList())
        val stable = containerId(name)
        val id = if (stable !in all.byId) stable else requireNotNull(guid(context.newId())).also {
            require(it !in all.byId) { "A replacement id must not be in use." }
        }
        return ContainerChoice(id, name, listOf(make(id, name, 1, context)))
    }

    /** Adopt legacy text without changing a propagation. Only unfinished batches count toward the number owned. */
    fun adoptContainers(propagations: List<RawRecord>, storedPots: List<RawRecord>,
                        context: WriteContext, role: CollectionRole): List<RecordWrite.New> {
        access(context, role)
        scoped(propagations, RecordKinds.propagations.name, context)
        val groups = linkedMapOf<String, Pair<String, MutableList<JsonObject>>>()
        for (row in propagations) {
            val data = row.data
            if (data.date("deletedAt", context) != null || data.id("containerPotId") != null) continue
            val name = clean(data.text("container")) ?: continue
            groups.getOrPut(DotNetText.ignoreCaseKey(name)) { name to mutableListOf() }.second.add(data)
        }
        if (groups.isEmpty()) return emptyList()
        scoped(storedPots, pots, context)
        val all = Containers(storedPots, context)
        return groups.mapNotNull { (key, group) ->
            val (name, batches) = group
            val id = containerId(name)
            if (id in all.byId || all.named(key) != null) null
            else make(id, name, batches.count { isActive(it) == true }.coerceAtLeast(1), context, SyncRules.adoptedAt)
        }
    }

    private fun isActive(row: JsonObject): Boolean? {
        val value = row.storedValue("stage") ?: return true
        if (value !is JsonPrimitive || value == JsonNull) return null
        val stage = DotNetEnum.parse(value.content, PropagationStage.entries, ignoreCase = true)
        // The numeric convention also allows a newer stage: only Done and Failed are inactive.
        if (stage == null && value.content.trim().toIntOrNull() == null) return null
        return stage != PropagationStage.Done && stage != PropagationStage.Failed
    }

    private fun JsonObject.field(key: String, value: String) = JsonEdit.Set(listOf(JsonStep.Field(storedKey(key))), JsonPrimitive(value))

    private fun next(data: JsonObject, context: WriteContext): String {
        data.date("updatedAt", context) // Refuses a time that can't be read
        val raw = updatedToPass(data, now = context.now, zone = context.zone) ?: return wireStamp(context.now)
        val before = requireNotNull(timestamp(raw, context.zone))
        val after = SyncRules.nextUpdatedAt(before, context.now)
        val clock = Instant.fromEpochSeconds(context.now.epochSeconds, context.now.nanosecondsOfSecond / 100 * 100)
        if (after == clock) return wireStamp(clock)
        // DateTimeOffset.AddTicks keeps the offset of the stored value, not the offset of today's clock.
        val offset = Regex("""(?:Z|[+-]\d{2}(?::\d{2})?)$""").find(raw.substringAfter('T', ""))?.value
        return wireStamp(after, when (offset) {
            null -> context.zone.offsetAt(before)
            "Z" -> UtcOffset.ZERO
            else -> UtcOffset.parse(if (offset.length == 3) offset + ":00" else offset)
        })
    }

    fun belongsToPot(photo: RawRecord, potId: String): Boolean =
        photo.data.option<SubjectType>("subjectType") == SubjectType.Pot &&
            photo.data.id("subjectId") == potId

    /** Individual removals in the viewer/form cannot detach a photo kept by received history. */
    fun mayRemovePhoto(photo: RawRecord, potId: String) =
        !photo.isDeleted() && belongsToPot(photo, potId) && photo.data.id("receivedHistoryId") == null

    /** Set the cover selected by the caller. The service does not check the photo's subject. */
    fun setCover(pot: RawRecord, photo: RawRecord, context: WriteContext, role: CollectionRole): RecordWrite.Edit {
        access(context, role)
        scoped(listOf(pot), pots, context)
        scoped(listOf(photo), RecordKinds.photos.name, context)
        val data = pot.data
        require(data.date("deletedAt", context) == null)
        require(!data.forPropagation() || clean(data.text("name")) != null) { "A container needs a name." }
        val owned = data.storedValue("owned")?.let {
            require(it is JsonPrimitive)
            requireNotNull(it.intOrNull) { "Cannot read owned." }
        } ?: 1
        require(owned >= 1)
        validateSizes(data)
        val edits = buildList {
            if (data.id("coverPhotoId") != photo.key.id) add(data.field("coverPhotoId", photo.key.id))
            if ((data.date("createdAt", context) ?: MIN_INSTANT) == MIN_INSTANT) add(data.field("createdAt", wireStamp(context.now)))
            add(data.field("updatedAt", next(data, context)))
        }
        return RecordWrite.Edit(pot.key, edits)
    }

    /** Delete only pot photos in storage order for equal timestamps, even if the pot is gone. */
    fun delete(potId: String, pot: RawRecord?, photos: List<RawRecord>,
               context: WriteContext, role: CollectionRole): PotDeletion {
        access(context, role)
        val id = requireNotNull(guid(potId))
        if (pot != null) {
            scoped(listOf(pot), pots, context)
            require(pot.key.id == id) { "The stored pot does not match the requested id." }
        }
        scoped(photos, RecordKinds.photos.name, context)
        val own = photos.mapNotNull { row ->
            val data = row.data
            if (data.date("deletedAt", context) != null || !belongsToPot(row, id)) null
            else row to (data.date("takenAt", context) ?: MIN_INSTANT)
        }.sortedByDescending { it.second }.map { it.first }
        val rows = if (pot != null && pot.data.date("deletedAt", context) == null) own + pot else own
        return PotDeletion(own.map { it.key.id }, rows.map {
            val stamp = next(it.data, context)
            RecordWrite.Edit(it.key, listOf(it.data.field("updatedAt", stamp), it.data.field("deletedAt", stamp)))
        })
    }
}
