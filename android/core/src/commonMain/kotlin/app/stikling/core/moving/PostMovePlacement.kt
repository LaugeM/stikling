package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.*
import app.stikling.core.propagations.validateBatch
import app.stikling.core.sellers.sellerValidationView
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

data class Placement(val type: SubjectType,val id: String,val roomId: String)
data class PlacedSubjects(val count: Int,val writes: List<RecordWrite>)

/** Place plants and propagations after a move. This is not PlantService's skip-if-already-there action. */
class PostMovePlacement(private val c: WriteContext, private val role: CollectionRole) {
    fun place(moves: List<Placement>, rooms: List<RawRecord>, plants: List<RawRecord>, propagations: List<RawRecord>): PlacedSubjects {
        authorize(c,role,"plants"); authorize(c,role,"propagations")
        val dir = roomDirectory(c,rooms.scoped(c,"places"))
        val subjects = (plants.scoped(c,"plants") + propagations.scoped(c,"propagations")).associateBy { it.key }.toMutableMap()
        val resolved = moves.map { move ->
            val to = requireNotNull(dir.find(id(move.roomId)))
            require(to.leftOn == null && dir.find(to.roomId)?.leftOn == null) { "The destination was left behind." }
            move to to
        }
        val writes = mutableListOf<RecordWrite>()
        var count = 0
        for ((move,to) in resolved) {
            val kind = if (move.type == SubjectType.Plant) "plants" else "propagations"
            val key = RecordKey(c.space,kind,id(move.id))
            val row = subjects[key] ?: continue
            if (!row.live(c) || !canMove(row,c)) continue
            val before = row.data.idAt("placeId")
            val fields = buildJsonObject { if (before != to.id) put("placeId",to.id) }
            val change = edit(row,fields,c)
            writes.add(change)
            subjects[key] = row.edit(change.edits)
            val line = movingLine(before,to.id,dir)
            if (line != null) writes.add(movingHistory(move.type,key.id,line,c))
            count++
        }
        return PlacedSubjects(count,writes)
    }
}

private val wholeFields = setOf("count","verdictRating","waterAt","quarantineDays","wateringFeedEvery","dryWeightGrams",
    "wateredWeightGrams","transitionCheckWeeks","initialCount","pottedUpCount","failedCount","givenAwayCount","splitOffCount",
    "waterChangeDays","seedsGerminated","spareCount")
private val decimalFields = setOf("pricePaid","soldPrice","reservoirFillCm","lowestTemperature","cormSizeMm")
// The existing validation helpers take canonical wire keys. Normalize only this throwaway view.
// The write itself uses the original row, including alternate spellings and quoted numbers.
private val subjectKeys = (PlantRow.defaults.keys + listOf("id","createdAt","updatedAt","deletedAt","type","stage","startedOn","rootedOn",
    "firstRootOn","firstLeafOn","firstGerminatedOn","dormantSince","parentPlantId","waterChangeDays","initialCount",
    "pottedUpCount","failedCount","givenAwayCount","splitOffCount","seedsGerminated","spareCount","cormSizeMm",
    "medium","placeId","nickname","genus","species","cultivar","collectionNumber","nameQualifier","nameNote")).associateBy(DotNetText::ignoreCaseKey)

internal fun canMove(row: RawRecord, c: WriteContext): Boolean {
    val plant = row.key.kind == "plants"
    val fields = buildMap {
        for ((spelling,value) in row.data) {
            val k = subjectKeys[DotNetText.ignoreCaseKey(spelling)] ?: spelling
            put(k, when {
                value == JsonNull -> value
                k == "id" || k.endsWith("Id") && k in subjectKeys.values -> JsonPrimitive(requireNotNull(guid(requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString }?.content))))
                k in wholeFields -> JsonPrimitive(requireNotNull(value.integerText().toIntOrNull()))
                k in decimalFields -> MeasurementAmount.readStored(value.jsonPrimitive).json
                else -> value
            })
        }
    }
    val d = sellerValidationView(JsonObject(fields),plant)
    val today = c.now.toLocalDateTime(c.zone).date
    if (plant) {
        require(d.webField("livesElsewhere") != JsonNull)
        d.bool("livesElsewhere")
        val p = PlantRow(d)
        if (!p.inCollection) return false
        require(PlantRecordRules.readable(d) && PlantRecordRules.valid(p,row.key.id,today))
    } else {
        val p = requireNotNull(RecordReader(c.zone).decode<Propagation>(d))
        if (!p.isActive) return false
        val counts = listOf(p.pottedUpCount,p.failedCount,p.givenAwayCount,p.splitOffCount)
        require(p.initialCount >= 1 && counts.all { it >= 0 } && counts.sumOf { it.toLong() } <= p.initialCount)
        validateBatch(d,p,false,today)
    }
    return true
}

internal fun movingLine(before: String?,after: String,dir: Places): PlantLine? {
    if (after == before) return null
    fun name(key: String) = dir.find(key)?.let { p ->
        if (p.roomId == null) p.name else formPlace(dir.find(p.roomId)?.name.orEmpty() + "/" + p.name)
    }
    val from = before?.let(::name)
    val to = name(after) ?: return null
    if (formTextKey(from) == formTextKey(to)) return null
    fun arg(s: String) = buildJsonObject {
        put("text",s); listOf("enum","enums","number","day").forEach { put(it,JsonNull) }
    }
    return when {
        before == null -> PlantLine("PlacedIn","Placed in " + to,arg(to))
        from == null -> PlantLine("MovedTo","Moved to " + to,arg(to))
        else -> PlantLine("MovedFromTo","Moved from " + from + " to " + to,arg(from),arg(to))
    }
}

internal fun movingHistory(type: SubjectType, key: String, line: PlantLine, c: WriteContext,
    at: PlantLogMoment = PlantLogMoment(c.now,c.zone.offsetAt(c.now)), event: String? = null): RecordWrite.New {
    val entry = FullPlantFormWrites.entry(key,at,"Change",listOf(line),c,event=event)
    if (type == SubjectType.Plant) return entry
    return RecordWrite.New(entry.record.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("subjectType")),JsonPrimitive("Propagation")))))
}
