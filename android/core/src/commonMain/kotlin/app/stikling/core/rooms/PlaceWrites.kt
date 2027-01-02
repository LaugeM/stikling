package app.stikling.core.rooms

import app.stikling.core.model.DotNetEnum
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.storage.webField
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.model.placeForList
import app.stikling.core.model.placeFields
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.plantform.formPlace
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formTextKey
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why a room or spot could not be changed. */
enum class PlaceRefusal { Role, NeedsName, Slash, Gone, NotEmpty, Unreadable }

/** [isSpot] and [name] say which words the refusal is told in. */
class PlaceRefused(val reason: PlaceRefusal, val isSpot: Boolean = false, val name: String = "") :
    Exception(reason.name)

/** A room or spot that already has the name asked for. */
data class PlaceTwin(val id: String, val name: String)

/** What adding a room or spot led to. [name] is the whole name of a place that was there already. */
data class PlaceAdded(val id: String, val existed: Boolean, val name: String, val writes: List<RawRecord>)

/**
 * Adds, renames, edits and removes rooms and spots as `RoomService` does. It is given every stored place record,
 * the deleted ones too, and answers with the records to save, all of them or none. Only editors and the owner of the
 * local collection may. An edit changes only the fields it names, so fields this version doesn't know stay.
 *
 * Nothing here ever writes a plant or a propagation. A merge is followed from the place that was merged, and only
 * a room or spot with nothing in it can be removed.
 */
class PlaceWrites(
    stored: List<RawRecord>, private val role: CollectionRole, private val ctx: WriteContext,
    /** A deleted place that comes back, as a form read it. It is saved whole with whatever else is changed. */
    back: RawRecord? = null,
) {
    private val records = if (back == null) stored else stored.filter { it.key != back.key } + back

    // The records as they are after the edits so far, and the ids of the ones edited, in the order first written
    private val working = records.associateByTo(mutableMapOf()) { it.key.id }
    private val written = linkedSetOf<String>()
    private var unreadable = false
    private val models = records.mapNotNull { raw ->
        try {
            RecordReader(ctx.zone).placeForList(raw.data)
        } catch (e: IllegalArgumentException) {
            unreadable = true
            null
        }
    }
    private val places = Places(models)

    init {
        if (back != null) save(back.key.id)
    }

    /**
     * The changes for a form that has the place [opened] open. When the place was deleted meanwhile this throws AskFirst,
     * until the person has said in [answers] that it may come back.
     */
    fun onto(opened: RawRecord, answers: EditAnswers): PlaceWrites {
        allowed()
        if (places.find(opened.key.id) != null) return this
        val stored = working[opened.key.id]
        // One that was put together with a place that is gone too has nowhere to go on, so it is like any deleted one
        val own = stored?.takeIf { it.data.webField("mergedIntoId").string != null }
            ?.let { it.edit(it.data.setEdits("mergedIntoId", JsonNull)) } ?: stored
        return PlaceWrites(records, role, ctx, EditBase.of(own, opened, answers, ctx).row)
    }

    /** The name to save for a form that read [opened] and has [name] in it. Throws AskFirst when the place got another one meanwhile. */
    fun nameOver(opened: RawRecord, name: String, answers: EditAnswers): String {
        val stored = find(opened.key.id).name
        return merged("name", read(opened).name, formPlace(name).orEmpty(), stored, answers) ?: stored
    }

    fun isNamed(id: String, name: String) = find(id).name == name

    /** [setNotes] for a form that read [opened]. Throws AskFirst when the note was changed meanwhile too. */
    fun setNotes(opened: RawRecord, text: String?, answers: EditAnswers): List<RawRecord> {
        val id = opened.key.id
        return setNotes(id, merged("notes", PlaceDetails.of(opened.data).notes, placeNote(text), details(find(id).id).notes, answers))
    }

    private fun merged(field: String, opened: String?, typed: String?, stored: String?, answers: EditAnswers): String? {
        fun part(value: String?) = JsonObject(mapOf(field to JsonPrimitive(value)))
        return EditShape().merge(part(opened), part(typed), part(stored), answers)[field].string
    }

    private fun read(raw: RawRecord): Place = checkNotNull(RecordReader(ctx.zone).placeForList(raw.data))

    /** `RoomService.AddPlaceAsync`: a room, or a spot in the room with [roomId]. */
    fun add(name: String?, roomId: String?): PlaceAdded {
        allowed()
        validName(name, isSpot = roomId != null)
        allReadable()
        if (roomId != null && places.find(roomId) == null) throw PlaceRefused(PlaceRefusal.Gone)
        val result = PlaceFormWrites.addPlace(name, roomId, places, role, ctx)
        val id = checkNotNull(result.id)
        val existed = result.existed == true
        val found = if (existed) places.nameOf(id).orEmpty() else formPlace(name).orEmpty()
        return PlaceAdded(id, existed, found, result.writes.map { it.record })
    }

    /**
     * `RoomService.MergesWithAsync`: the place a rename to [name] would put this one into, or null when the name is
     * free, is the place's own or can't be used. Putting two places together can't be undone, so it is asked first.
     */
    fun mergesWith(id: String, name: String?): PlaceTwin? {
        allReadable()
        val place = places.find(id) ?: return null
        val clean = formPlace(name) ?: return null
        if (place.roomId == null && '/' in clean) return null
        val twin = twinOf(place, clean) ?: return null
        return if (twin.id == place.id) null else PlaceTwin(twin.id, twin.name)
    }

    /** `RoomService.RenameAsync`. When the name is another place's, the two become one. */
    fun rename(id: String, name: String?): List<RawRecord> {
        allowed()
        val place = find(id)
        val clean = validName(name, place.roomId != null)
        allReadable()
        val existing = twinOf(place, clean)
        if (existing == null || existing.id == place.id) {
            save(place.id, "name" to JsonPrimitive(clean))
            return result()
        }

        // A spot in both rooms becomes one spot too. The others follow the room they were in.
        if (place.roomId == null) {
            for (spot in places.spotsIn(place.id)) {
                spotNamed(existing.id, spot.name)?.let { merge(spot, it) }
            }
        }
        merge(place, existing)
        return result()
    }

    fun setOutdoors(id: String, on: Boolean): List<RawRecord> = flag(id, "outdoors", on) { it.outdoors }

    fun setFrostFree(id: String, on: Boolean): List<RawRecord> = flag(id, "frostFree", on) { it.frostFree }

    fun setNotes(id: String, text: String?): List<RawRecord> {
        allowed()
        val place = find(id)
        val notes = placeNote(text)
        if (details(place.id).notes != notes) save(place.id, "notes" to (notes?.let(::JsonPrimitive) ?: JsonNull))
        return result()
    }

    /** A chip changes only the chosen direction, against the room as it is when the write runs. */
    fun setWindow(id: String, direction: WindowDirection, on: Boolean): List<RawRecord> {
        allowed()
        val place = find(id)
        val field = working.getValue(place.id).data.webField("windows")
        val raw = when (field) {
            null, JsonNull -> emptyList()
            is JsonArray -> field.toList()
            else -> throw PlaceRefused(PlaceRefusal.Unreadable)
        }
        fun known(element: JsonElement) = (element as? JsonPrimitive)?.takeIf { it.isString }?.let {
            DotNetEnum.parse(it.content, WindowDirection.entries)
        }
        if (raw.any { known(it) == direction } == on) return result()
        val updated = raw.toMutableList()
        if (on) {
            val index = raw.indexOfFirst { (known(it)?.ordinal ?: -1) > direction.ordinal }
            updated.add(if (index < 0) raw.size else index, JsonPrimitive(direction.name))
        } else {
            updated.removeAll { known(it) == direction }
        }
        save(place.id, "windows" to JsonArray(updated))
        return result()
    }

    fun setWindows(id: String, windows: Collection<WindowDirection>): List<RawRecord> {
        allowed()
        val place = find(id)
        val set = windows.distinct().sorted()
        if (details(place.id).windows.sorted() != set) save(place.id, "windows" to names(set))
        return result()
    }

    /** Only the questions the person edited are compared. An explicit answer can equal its first-seen value. */
    fun setLightCheck(
        id: String, opened: JsonObject, typed: PlaceDetails, answers: EditAnswers, edited: Set<String>,
    ): List<RawRecord> {
        allowed()
        val place = findExact(id)
        val newer = lightCheckFields(working.getValue(place.id).data)
        val original = lightCheckFields(opened)
        val mine = original.toMutableMap()
        if ("sunHours" in edited) mine["sunHours"] = name(typed.sunHours)
        if ("fromWindow" in edited) mine["fromWindow"] = name(typed.fromWindow)
        if ("inTheWay" in edited) mine["inTheWay"] = name(typed.inTheWay)
        val kept = EditShape(explicitUnits = edited).merge(original, JsonObject(mine), newer, answers)
        val changes = kept.filter { (field, value) -> newer[field] != value }
        if (changes.isNotEmpty()) save(place.id, *changes.toList().toTypedArray())
        return result()
    }

    fun setLightCheck(id: String, sun: SunHours?, distance: WindowDistance?, shade: Shade?): List<RawRecord> =
        setLightCheck(id) { it.copy(sunHours = sun, fromWindow = distance, inTheWay = shade) }

    /** The light check with what [answer] changes in it as it is stored. The other answers stay. */
    fun setLightCheck(id: String, answer: (PlaceDetails) -> PlaceDetails): List<RawRecord> {
        allowed()
        val place = find(id)
        val stored = details(place.id)
        val now = answer(stored)
        val changes = buildList<Pair<String, JsonElement>> {
            if (now.sunHours != stored.sunHours) add("sunHours" to name(now.sunHours))
            if (now.fromWindow != stored.fromWindow) add("fromWindow" to name(now.fromWindow))
            if (now.inTheWay != stored.inTheWay) add("inTheWay" to name(now.inTheWay))
        }
        if (changes.isNotEmpty()) save(place.id, *changes.toTypedArray())
        return result()
    }

    /**
     * `RoomService.SetRoundOrderAsync`: the order plants and propagations are visited in when going round a room.
     * Null goes back to the usual order. Only a room has one.
     */
    fun setRoundOrder(roomId: String, order: List<String>?): List<RawRecord> {
        allowed()
        val room = places.find(roomId)?.takeIf { it.roomId == null } ?: throw PlaceRefused(PlaceRefusal.Gone)
        val kept = order?.distinct()?.takeIf { it.isNotEmpty() }
        if (room.roundOrder.orEmpty() != kept.orEmpty()) {
            save(room.id, "roundOrder" to (kept?.let { ids -> JsonArray(ids.map(::JsonPrimitive)) } ?: JsonNull))
        }
        return result()
    }

    /** Never apply a draft to a room that was merged, retired, or reordered on another device. */
    fun saveWalkingOrder(roomId: String, opened: List<String>?, mine: List<String>?, answers: EditAnswers): List<RawRecord> {
        allowed()
        val room = findExact(roomId)
        if (room.roomId != null || room.leftOn != null) throw PlaceRefused(PlaceRefusal.Gone)
        fun field(order: List<String>?) = JsonObject(mapOf("roundOrder" to
            (order?.takeIf { it.isNotEmpty() }?.let { ids -> JsonArray(ids.map(::JsonPrimitive)) } ?: JsonNull)))
        val kept = EditShape().merge(field(opened), field(mine), field(room.roundOrder), answers)["roundOrder"]
        return setRoundOrder(room.id, (kept as? JsonArray)?.map { (it as JsonPrimitive).content })
    }

    /**
     * `RoomService.RemoveAsync`. A room goes together with its empty spots. Anything still in it, or in a spot of
     * it, refuses. [plants] and [propagations] are every stored record of the two kinds. Only their place and
     * whether they are deleted is read, so a record that can't be read otherwise still counts.
     */
    fun remove(id: String, plants: List<RawRecord>, propagations: List<RawRecord>): List<RawRecord> {
        allowed()
        // The confirmation names one room or spot, not one it was later merged into.
        val place = findExact(id)
        allReadable()
        val held = (plants + propagations).any { record ->
            val data = record.data
            val deleted = data.webField("deletedAt")
            (deleted == null || deleted === JsonNull) && places.isIn(guid(data.webField("placeId").string), place.id)
        }
        if (held) throw PlaceRefused(PlaceRefusal.NotEmpty, place.roomId != null, place.name)
        if (place.roomId == null) places.spotsIn(place.id).forEach { delete(it.id) }
        delete(place.id)
        return result()
    }

    private fun allowed() {
        if (role != CollectionRole.Editor) throw PlaceRefused(PlaceRefusal.Role)
    }

    // What is found by name or counted would be wrong with a place that can't be read
    private fun allReadable() {
        if (unreadable) throw PlaceRefused(PlaceRefusal.Unreadable)
    }

    private fun find(id: String) = places.find(id) ?: throw PlaceRefused(PlaceRefusal.Gone)

    /** Typed answers and removal confirmations belong to the id the person saw, never to a later merge target. */
    private fun findExact(id: String) = find(id).takeIf { it.id.equals(id, ignoreCase = true) }
        ?: throw PlaceRefused(PlaceRefusal.Gone)

    private fun validName(name: String?, isSpot: Boolean): String {
        val clean = formPlace(name) ?: throw PlaceRefused(PlaceRefusal.NeedsName, isSpot)
        // A spot can have one, since the first / is the one that splits a place in two
        if (!isSpot && '/' in clean) throw PlaceRefused(PlaceRefusal.Slash)
        return clean
    }

    private fun same(a: String, b: String) = formTextKey(formPlace(a)) == formTextKey(formPlace(b))

    private fun spotNamed(roomId: String, name: String) = places.spotsIn(roomId).firstOrNull { same(it.name, name) }

    // The other place that already has the name: a room with it, or a spot with it in the same room
    private fun twinOf(place: Place, name: String): Place? =
        if (place.roomId == null) places.currentRooms.firstOrNull { same(it.name, name) }
        else places.roomOf(place.id)?.let { spotNamed(it.id, name) }

    private fun details(id: String) = PlaceDetails.of(working.getValue(id).data)

    private fun flag(id: String, field: String, on: Boolean, now: (Place) -> Boolean): List<RawRecord> {
        allowed()
        val place = find(id)
        if (now(place) != on) save(place.id, field to JsonPrimitive(on))
        return result()
    }

    /** `RoomService.MergeAsync`: what a person wrote on [from] moves to [into], and [from] points at it. */
    private fun merge(from: Place, into: Place) {
        val kept = details(into.id)
        val other = details(from.id)
        val changes = mutableListOf<Pair<String, JsonElement>>()

        val notes = when {
            kept.notes.isNullOrEmpty() -> other.notes
            other.notes.isNullOrEmpty() -> kept.notes
            placeNote(kept.notes) == placeNote(other.notes) -> kept.notes
            else -> kept.notes + "\n\n" + other.notes
        }
        if (notes != kept.notes) changes += "notes" to (notes?.let(::JsonPrimitive) ?: JsonNull)
        // The labels we can show are not the complete stored answers. A merge must not
        // erase a destination's newer values or discard them while copying a source.
        val own = working.getValue(into.id).data
        val theirs = working.getValue(from.id).data
        val windows = own.webField("windows")
        val incoming = theirs.webField("windows") as? JsonArray
        if ((windows == null || windows == JsonNull || windows is JsonArray && windows.all { it == JsonNull })
            && incoming != null && incoming.any { it != JsonNull }) changes += "windows" to incoming
        val ownLight = lightCheckFields(own)
        val theirLight = lightCheckFields(theirs)
        if (ownLight.values.all { it == JsonNull } && theirLight.values.any { it != JsonNull }) {
            changes += theirLight.toList()
        }
        PlaceMaps.merged(
            placeFields(working.getValue(into.id).data)["map"] as? JsonObject, into.roomId != null,
            placeFields(working.getValue(from.id).data)["map"] as? JsonObject, from.roomId != null,
        )?.let { changes += "map" to it }

        if (changes.isNotEmpty()) save(into.id, *changes.toTypedArray())
        save(from.id, "mergedIntoId" to JsonPrimitive(into.id))
        delete(from.id)
    }

    private fun save(id: String, vararg changes: Pair<String, JsonElement>) {
        val record = working.getValue(id)
        val stamp = "updatedAt" to JsonPrimitive(stampAfter(record))
        edit(id, changes.toList() + stamp)
    }

    private fun delete(id: String) {
        val stamp = JsonPrimitive(stampAfter(working.getValue(id)))
        edit(id, listOf("updatedAt" to stamp, "deletedAt" to stamp))
    }

    private fun edit(id: String, changes: List<Pair<String, JsonElement>>) {
        val record = working.getValue(id)
        working[id] = record.editToSave(changes.flatMap { (field, value) -> record.data.setEdits(field, value) })
        written += id
    }

    private fun result() = written.map { working.getValue(it) }

    // Entity.TouchUpdatedAt: one tick past the stored text when the clock is behind it, the clock when it is more than a day ahead
    private fun stampAfter(record: RawRecord): String = formStamp(nextUpdatedPast(record.data, ctx.now, ctx.zone))

    private fun name(value: Enum<*>?): JsonElement = value?.let { JsonPrimitive(it.name) } ?: JsonNull

    private fun names(values: List<WindowDirection>) = JsonArray(values.map { JsonPrimitive(it.name) })
}
