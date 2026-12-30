package app.stikling.core.plantform

import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** A room lookup may return an existing id without writing anything. */
data class PlaceFormResult(val id: String?, val existed: Boolean?, val writes: List<RecordWrite.New>)

/** These actions make collection records and are only available to editors and the local owner. */
object PlaceFormWrites {
    /** The same typed room or spot, as the web's RoomName.Same compares it. */
    fun sameName(a: String?, b: String?) = formTextKey(formPlace(a)) == formTextKey(formPlace(b))

    fun addPlace(name: String?, roomId: String?, places: Places, role: CollectionRole, ctx: WriteContext): PlaceFormResult {
        require(role == CollectionRole.Editor && ctx.space.owner == app.stikling.core.storage.RecordOwner.Collection) { "role" }
        val clean = requireNotNull(formPlace(name)) { "name" }
        require(roomId != null || '/' !in clean) { "name" }
        val parent = roomId?.let { requireNotNull(places.find(it)) { "roomId" }.id }
        val candidates = if (parent == null) places.currentRooms else places.spotsIn(parent)
        val match = candidates.firstOrNull { sameName(it.name, clean) }
        if (match != null) return PlaceFormResult(match.id, true, emptyList())
        val created = newPlace(clean, parent, ctx)
        return PlaceFormResult(created.record.key.id, false, listOf(created))
    }

    fun placeId(text: String?, current: String?, places: Places, role: CollectionRole, ctx: WriteContext): PlaceFormResult {
        require(role == CollectionRole.Editor && ctx.space.owner == app.stikling.core.storage.RecordOwner.Collection) { "role" }
        val clean = formPlace(text) ?: return PlaceFormResult(null, null, emptyList())
        val kept = places.find(current)
        if (kept != null && (kept.leftOn != null || places.find(kept.roomId)?.leftOn != null) &&
            sameName(if (kept.roomId == null) kept.name else formPlace(places.find(kept.roomId)?.name.orEmpty() + "/" + kept.name), clean)) return PlaceFormResult(kept.id, null, emptyList())

        val writes = mutableListOf<RecordWrite.New>()
        fun add(name: String, parent: String?) = newPlace(name, parent, ctx).also(writes::add).record.key.id
        val roomName = clean.substringBefore(" / ")
        val room = places.currentRooms.firstOrNull { sameName(it.name, roomName) }?.id ?: add(roomName, null)
        val spot = clean.substringAfter(" / ", "")
        val id = if (spot.isEmpty()) room else places.spotsIn(room).firstOrNull { sameName(it.name, spot) }?.id ?: add(spot, room)
        return PlaceFormResult(id, null, writes)
    }

    private fun newPlace(name: String, parent: String?, ctx: WriteContext): RecordWrite.New {
        val stamp = formStamp(ctx.now)
        val json = buildJsonObject {
            put("name", name)
            put("roomId", parent?.let(::JsonPrimitive) ?: JsonNull)
            put("mergedIntoId", JsonNull)
            put("outdoors", false)
            put("frostFree", false)
            put("notes", JsonNull); put("windows", JsonArray(emptyList()))
            listOf("sunHours", "fromWindow", "inTheWay", "leftOn", "roundOrder", "map")
                .forEach { put(it, JsonNull) }
            put("id", ctx.newId())
            put("createdAt", stamp)
            put("updatedAt", stamp)
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.places.name, json.toString()))
    }
}
