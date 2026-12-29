package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.plantform.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

enum class RoomMove { GoesTo, CameAlong, PlaceLater, LeftBehind }
data class RoomPlan(val roomId: String, val move: RoomMove, val newRoom: String? = null)
data class HouseholdResult(val newRooms: Int, val moved: Int, val toPlace: Int, val marked: Int, val writes: List<RecordWrite>)

/** Plans the house move without changing storage. No partial plan escapes when validation fails. */
class HouseholdMove(private val c: WriteContext, private val role: CollectionRole) {
    fun move(day: LocalDate, plan: List<RoomPlan>, rooms: List<RawRecord>, plants: List<RawRecord>,
             propagations: List<RawRecord>): HouseholdResult {
        authorize(c,role,"places"); authorize(c,role,"plants"); authorize(c,role,"propagations")
        require(day.year in 1..9999 && day <= c.now.toLocalDateTime(c.zone).date) { "A move cannot be in the future." }
        val places = rooms.scoped(c,"places").associateBy { it.key.id }.toMutableMap()
        val subjects = plants.scoped(c,"plants") + propagations.scoped(c,"propagations")
        val dir = roomDirectory(c,places.values)
        val current = dir.currentRooms.associateBy { it.id }
        val choices = mutableMapOf<String,RoomPlan>()
        for (choice in plan) {
            val room = id(choice.roomId)
            require(room in current) { "Only current rooms can be chosen." }
            choices[room] = choice
        }
        val staying = dir.currentRooms.filter { choices[it.id]?.move.let { m -> m == null || m == RoomMove.CameAlong } }
        val made = mutableMapOf<String,String>()
        val destination = mutableMapOf<String,String>()
        val writes = mutableListOf<RecordWrite>()
        for ((room,choice) in choices) {
            if (choice.move != RoomMove.GoesTo) continue
            val clean = requireNotNull(formPlace(choice.newRoom))
            val key = requireNotNull(formTextKey(clean))
            destination[room] = made[key] ?: staying.firstOrNull { formTextKey(formPlace(it.name)) == key }?.id ?: run {
                // Use the ordinary room constructor, but exclude rooms that this plan leaves behind.
                val fresh = PlaceFormWrites.addPlace(clean,null,Places(),role,c).writes.single()
                require(fresh.record.key.id !in places) { "A new room id is already in use." }
                writes.add(fresh)
                places[fresh.record.key.id] = fresh.record
                made[key] = fresh.record.key.id
                fresh.record.key.id
            }
        }
        for ((room,choice) in choices) {
            if (choice.move == RoomMove.CameAlong) continue
            for (p in dir.spotsIn(room) + current.getValue(room)) {
                require(formText(p.name) != null && (p.roomId != null || '/' !in p.name)) { "Invalid place name." }
                val record = places.getValue(p.id)
                val entry = edit(record,buildJsonObject { put("leftOn",day.toString()) },c)
                writes.add(entry); places[p.id] = record.edit(entry.edits)
            }
        }
        val after = roomDirectory(c,places.values)
        val moment = PlantLogWrites(c,role).moment(day)
        var moved = 0
        var waiting = 0
        var marked = 0
        for (row in subjects) {
            if (!row.live(c) || !canMove(row,c)) continue
            val plant = row.key.kind == "plants"
            val type = if (plant) SubjectType.Plant else SubjectType.Propagation
            val from = row.data.idAt("placeId")
            val target = dir.roomOf(from)?.id?.let(destination::get)
            if (target != null) moved++
            val changed = buildJsonObject {
                if (target != null && target != from) put("placeId",target)
                if (plant) {
                    val since = row.data.text("wateringSince")?.let(LocalDate::parse)
                    if (since == null || since < day) put("wateringSince",day.toString())
                }
            }
            writes.add(edit(row,changed,c))
            if (target != null) movingLine(from,target,after)?.let { writes.add(movingHistory(type,row.key.id,it,c,moment)) }
            writes.add(movingHistory(type,row.key.id,PlantLine("MovedHouse","Moved house"),c,moment,"MovedHouse"))
            if (after.roomOf(target ?: from)?.leftOn != null) waiting++
            marked++
        }
        return HouseholdResult(made.size,moved,waiting,marked,writes)
    }
}
