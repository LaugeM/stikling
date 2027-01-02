package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.care.enumNumber
import app.stikling.core.care.tolerantValue
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.model.displayNameOrder
import app.stikling.core.rooms.Room
import app.stikling.core.plantform.formText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.stock.storedDecimal
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class MoveRoom(val id: String, val name: String, val plants: Int, val propagations: Int) {
    val hasThings get() = plants + propagations > 0
    val choices get() = if (hasThings) listOf(RoomMove.GoesTo, RoomMove.CameAlong, RoomMove.PlaceLater)
        else listOf(RoomMove.CameAlong, RoomMove.LeftBehind)
    val default get() = if (hasThings) RoomMove.PlaceLater else RoomMove.LeftBehind
}

data class MoveSubjectKey(val type: SubjectType, val id: String)
data class WaitingSubject(val key: MoveSubjectKey, val name: String, val spot: String?, val placeId: String)
data class WaitingRoom(val id: String, val name: String, val subjects: List<WaitingSubject>)

// These are disposable read/planning views, not records to save. The existing writers
// return field edits for the original storage keys; nothing here writes a normalized row back.
internal data class MoveRows(val rooms: List<RawRecord>, val plants: List<RawRecord>, val cuttings: List<RawRecord>) {
    fun checkKeys() {
        for (rows in listOf(rooms, plants, cuttings))
            require(rows.all { it.key.id == it.data.idAt("id") }) { "Record identity changed." }
    }
}

/** Only facts that can change which room/subject receives a move or appears in its tally. */
const val NO_MOVE_ROOM = "@none"
data class MoveScope(val name:String?, val facts:List<List<String>>)

class MovingHousePage internal constructor(
    val space: RecordSpace, val language: String, val today: LocalDate,
    val rooms: List<MoveRoom>, val waiting: List<WaitingRoom>, internal val source: MoveRows,
    val moveScopes:Map<String,MoveScope>,
) {
    val initialChoices get() = rooms.map { RoomPlan(it.id, it.default) }
    val placementView get() = when {
        waiting.isEmpty() -> PlacementView.AllPlaced
        rooms.isEmpty() -> PlacementView.NeedsCurrentRoom
        else -> PlacementView.PickRooms
    }
}
enum class PlacementView { AllPlaced, NeedsCurrentRoom, PickRooms }

/** One restricted local read of each collection. On save, reload under the caller's write/pull lock. */
class MovingHousePageLoader(private val list: suspend (RecordSpace, String) -> List<RawRecord>) {
    constructor(store: RecordStore) : this(store::list)

    suspend fun load(c: WriteContext, role: CollectionRole, language: String): MovingHousePage {
        require(role == CollectionRole.Editor && c.space.owner == RecordOwner.Collection) { "Editing access required." }
        suspend fun read(kind: String) = list(c.space, kind).scoped(c, kind).map { planningView(it, c) }
        val rows = MoveRows(read("places"), read("plants"), read("propagations"))
        val roomRows = rows.rooms.map(::asWebRow).scoped(c, "places")
        val dir = roomDirectory(c, roomRows)
        val order = displayNameOrder(language.substringBefore('-').equals("da", true))
        val former = dir.rooms.filter { it.leftOn != null }.associateBy { it.id }
        val currentIds=dir.currentRooms.mapTo(mutableSetOf()) { it.id }
        val facts=mutableMapOf<String,MutableList<List<String>>>()
        fun fact(room:String,vararg words:String) { facts.getOrPut(room){ mutableListOf() }.add(words.toList()) }
        for (room in dir.currentRooms) {
            fact(room.id,"room",room.id,room.name)
            for (spot in dir.spotsIn(room.id)) fact(room.id,"spot",spot.id,spot.name,spot.leftOn?.toString().orEmpty())
        }
        val countedPlants = mutableListOf<Plant>()
        val countedCuttings = mutableListOf<Propagation>()
        val groups = mutableMapOf<String, MutableList<WaitingSubject>>()
        for ((type, records) in listOf(SubjectType.Plant to rows.plants, SubjectType.Propagation to rows.cuttings)) {
            val seen = mutableSetOf<String>()
            for (record in records) {
                val d = record.data
                val id = requireNotNull(d.idAt("id"))
                require(seen.add(id)) { "Duplicate subject identity." }
                if (!record.live(c)) continue
                val isPlant = type == SubjectType.Plant
                // The record may not appear in the final list. A malformed known value must not
                // turn a failed read into an apparently complete list that permits a partial save.
                d.instant("createdAt", c)
                d.instant("updatedAt", c)
                val name = subjectName(d, id, type, language)
                val pottedWith = if (isPlant) d.idAt("pottedWithPlantId") else null
                val elsewhere = if (isPlant) {
                    require(d.webField("livesElsewhere") != JsonNull)
                    d.bool("livesElsewhere") ?: false
                } else false
                val eligible = if (isPlant)
                    d.enumNumber("status", PlantStatus.entries, PlantStatus.Active.ordinal, false) == PlantStatus.Active.ordinal &&
                        !elsewhere && pottedWith == null
                else d.enumNumber("stage", PropagationStage.entries, PropagationStage.Started.ordinal, false) !in
                    listOf(PropagationStage.Done.ordinal, PropagationStage.Failed.ordinal)
                val place = dir.find(d.idAt("placeId"))
                val currentRoom = dir.roomOf(place?.id)?.id?.takeIf { it in currentIds }
                // All eligible subjects get a move log, including those not in a current room.
                // A non-moving subject matters here only if it contributes to a displayed room count.
                if (eligible || currentRoom!=null && !elsewhere)
                    fact(currentRoom ?: NO_MOVE_ROOM,type.name,id,place?.id.orEmpty(),eligible.toString())
                if (place == null) continue
                if (!elsewhere) {
                    if (isPlant) countedPlants += Plant(id, placeId = place.id)
                    else countedCuttings += Propagation(id, placeId = place.id)
                }
                val previous = dir.roomOf(place.id)?.id ?: continue
                if (eligible && previous in former) groups.getOrPut(previous) { mutableListOf() }.add(
                    WaitingSubject(MoveSubjectKey(type, id), name,
                        place.name.takeIf { place.roomId != null }, place.id)
                )
            }
        }
        // Reuse Room's tally including spots and aliases. Start ties in service order, not RoomReader's collation.
        val counted = Room.list(dir, countedPlants, countedCuttings, language).associateBy { it.id }
        val current = dir.currentRooms.map { room ->
            val count = counted.getValue(room.id)
            MoveRoom(room.id, room.name, count.allPlants, count.allPropagations)
        }.sortedWith { a, b -> order.compare(a.name, b.name) }
        val waiting = former.values.mapNotNull { room ->
            groups[room.id]?.let { subjects ->
                val byName = Comparator<WaitingSubject> { a, b -> order.compare(a.name, b.name) }
                val (plants, cuttings) = subjects.partition { it.key.type == SubjectType.Plant }
                WaitingRoom(room.id, room.name, plants.sortedWith(byName) + cuttings.sortedWith(byName))
            }
        }
        return MovingHousePage(c.space, language, c.now.toLocalDateTime(c.zone).date, current, waiting, rows,
            facts.mapValues { (id,items) -> MoveScope(dir.find(id)?.name,items) })
    }

    private fun subjectName(d: JsonObject, id: String, type: SubjectType, language: String): String {
        fun part(name: String) = formText(d.text(name))
        val qualifier = d.tolerantValue("nameQualifier", NameQualifier.entries)
        val subject: Subject = if (type == SubjectType.Plant)
            Plant(id, part("nickname"), part("genus"), part("species"), part("cultivar"), qualifier, part("nameNote"))
        else Propagation(id, part("nickname"), part("genus"), part("species"), part("cultivar"), qualifier, part("nameNote"))
        return subject.displayName(language)
    }

    private fun asWebRow(row: RawRecord): RawRecord {
        val id = requireNotNull(row.data.idAt("id"))
        if (row.key.id == id) return row
        // A read follows the last spelling like System.Text.Json. Never use a substituted key for a write.
        val d = JsonObject(row.data + ("id" to JsonPrimitive(id)))
        return RawRecord.read(row.key.space, row.key.kind, d.toString())
    }
}

private val plantDecimals = setOf("pricepaid", "soldprice", "reservoirfillcm", "lowesttemperature")
private val cuttingDecimals = setOf("cormsizemm")

/** The schema's property names are ASCII. Extensions need not be, and must never become
 * aliases for known fields in a disposable view given to the existing move planners.
 * These planners also require exact decimal input, so decode stored amounts with the
 * web reader's rounding first. All edits still apply to the caller's original rows.
 */
private fun planningView(row: RawRecord, c: WriteContext): RawRecord {
    val ascii = JsonObject(row.data.filterKeys { key -> key.all { it.code < 128 } })
    val fields = when (row.key.kind) {
        "plants" -> plantDecimals
        "propagations" -> cuttingDecimals
        else -> emptySet()
    }
    val view = if (fields.isEmpty() || ascii.text("deletedAt") != null) ascii else JsonObject(ascii.mapValues { (key, value) ->
        if (key.lowercase() !in fields || value == JsonNull) value
        else Json.parseToJsonElement(requireNotNull(storedDecimal(value)))
    })
    return if (view == row.data) row else RawRecord.read(row.key.space, row.key.kind, view.toString())
}
