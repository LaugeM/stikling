package app.stikling.core.rooms

import app.stikling.core.model.*
import app.stikling.core.plantform.*
import app.stikling.core.propagations.PropagationFormWrites
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.today.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class RoomMoveReceipt(val id:String,val cutting:Boolean,val from:String?,val to:String,val entry:String?,val cameIn:Boolean,
    val created:Map<String,String> = emptyMap(), val updatedAt: String? = null,
    /** It stood in a room that was already left behind, so undo may put it back there. */
    val fromLeft: Boolean = false)

class FrostExposedDestination : Exception()

class RoomMapMoves(private val store:RecordStore,private val ctx:WriteContext,private val role:CollectionRole){
    private val reader=RecordReader(ctx.zone)
    private fun directory(rows:List<RawRecord>)=Places(rows.mapNotNull{reader.decode<Place>(it.data,keepMerges=true)})
    private fun requireEdit()=require(role==CollectionRole.Editor)
    private suspend fun row(kind:String,id:String)=store.find(RecordKey(ctx.space,kind,id))
    private fun id(row:RawRecord,k:String)=guid((row.data.webField(k) as? JsonPrimitive)?.contentOrNull)
    private fun model(row:RawRecord,cutting:Boolean)=if(cutting)reader.decode<Propagation>(row.data)?.isActive==true else reader.decode<Plant>(row.data)?.inCollection==true
    private fun fields(row:RawRecord,edits:List<JsonEdit>)=RecordWrite.Edit(row.key,
        edits+row.data.setEdits("updatedAt",JsonPrimitive(formStamp(nextUpdatedPast(row.data,ctx.now,ctx.zone)))))
    private suspend fun lookups(dir:Places)=PlantLookups(places=dir,lights=store.list(ctx.space,"growLights").mapNotNull{reader.decode<GrowLight>(it.data)})
    /** No new room is persisted if a validation, permission check or move fails. */
    suspend fun move(item:RoomMapItem,targetId:String?,typed:String?,bringIn:Boolean=false):Pair<List<RecordWrite>,RoomMoveReceipt?> {
        requireEdit()
        val r=row(if(item.cutting)"propagations" else "plants",item.id)?:return emptyList<RecordWrite>() to null
        if(!model(r,item.cutting))return emptyList<RecordWrite>() to null
        val base=store.list(ctx.space,"places");var dir=directory(base)
        val current=dir.find(id(r,"placeId"))?.id
        val seen=dir.find(item.at)?.id
        // Two places that are both gone look alike, so there the ids as they were written decide
        val movedSince = current != seen || (item.at != null && seen == null && id(r,"placeId") != guid(item.at))
        if (movedSince && !bringIn) throw RoomMapMovedSince(current)
        // A plant still standing in a room that was left behind can be brought in, as on the web. The map doesn't show it.
        val fromLeft = dir.roomOf(current)?.leftOn != null
        if (fromLeft && !bringIn) throw RoomMapChanged()
        val created=linkedMapOf<String,RawRecord>();var target=targetId
        if(typed!=null){
            val words=typed.split('/').map{it.trim()}.filter{it.isNotEmpty()}
            require(words.isNotEmpty())
            // RoomName.Split in C#: only the first separator names the room; the
            // remaining components together name one spot, not nested records.
            val parts=listOf(words.first())+listOfNotNull(words.drop(1).joinToString(" / ").takeUnless{it.isBlank()})
            var parent:String?=null
            for(name in parts){
                val add=PlaceWrites(base+created.values,role,ctx).add(name,parent)
                for(new in add.writes)created[new.key.id]=new
                parent=add.id
            }
            target=parent;dir=directory(base+created.values)
        }
        val at=dir.find(target)?:throw RoomMapChanged()
        if(dir.roomOf(at.id)?.leftOn!=null)throw RoomMapChanged()
        if (bringIn && !dir.canBringInTo(at.id)) throw FrostExposedDestination()
        // The row already showed this place, so there is nothing to move.
        if (current==at.id && !movedSince) return emptyList<RecordWrite>() to null
        // Someone else moved it there, or elsewhere, since the row was read, so the person is told.
        if (movedSince) throw RoomMapMovedSince(current)
        val lookups=lookups(dir)
        val changes=if(!item.cutting)PlantActionWrites.move(listOf(r),at.id,lookups,role,ctx)
            else PropagationFormWrites(ctx,role).update(r,r,buildJsonObject{put("placeId",at.id)},store.list(ctx.space,"plants"),lookups).writes
        val entry=changes.filterIsInstance<RecordWrite.New>().lastOrNull{it.record.key.kind=="timeline"}?.record?.key?.id
        val cameIn=!item.cutting && reader.decode<Plant>(r.data)?.quarantinedSince==null && PlantActionWrites.cameInside(current,at.id,dir)
        // The destination alone cannot tell whether the plant went elsewhere and came back.
        val edit = changes.filterIsInstance<RecordWrite.Edit>().single { it.key == r.key }
        val stamp = r.editToSave(edit.edits).data.webField("updatedAt")!!.jsonPrimitive.content
        val receipt=RoomMoveReceipt(item.id,item.cutting,current,at.id,entry,cameIn,created.mapValues{it.value.json},stamp,fromLeft)
        return (created.values.map{RecordWrite.New(it)}+changes) to receipt
    }
    suspend fun undo(m: RoomMoveReceipt) = undo(listOf(m))

    /** Refuse the whole batch if any receipt is stale. Check room occupancy after all moves back. */
    suspend fun undo(receipts: List<RoomMoveReceipt>): Pair<List<RecordWrite>, Boolean> {
        requireEdit()
        val refused = emptyList<RecordWrite>() to false
        val raw = store.list(ctx.space, "places")
        val dir = directory(raw)
        val result = mutableListOf<RecordWrite>()
        val restored = mutableMapOf<RecordKey, RawRecord>()
        for (m in receipts) {
            val r = row(if (m.cutting) "propagations" else "plants", m.id) ?: return refused
            if (m.updatedAt == null || r.data.webField("updatedAt") != JsonPrimitive(m.updatedAt) ||
                !model(r, m.cutting) || dir.find(id(r, "placeId"))?.id != m.to) return refused
            val back = dir.find(m.from)
            if (m.from != null && (back == null || back.id == m.to || (dir.roomOf(back.id)?.leftOn != null && !m.fromLeft))) return refused
            val edited = fields(r, r.data.setEdits("placeId", JsonPrimitive(back?.id)))
            result.add(edited)
            restored[r.key] = r.editToSave(edited.edits)
            m.entry?.let { entry ->
                val line = row("timeline", entry) ?: return refused
                if (line.isDeleted() || id(line, "subjectId") != m.id) return refused
                val deleted = formStamp(nextUpdatedPast(line.data, ctx.now, ctx.zone))
                result.add(fields(line, line.data.setEdits("deletedAt", JsonPrimitive(deleted))))
            }
        }
        val created = receipts.flatMap { it.created.entries }.associate { it.key to it.value }
        if (created.isNotEmpty()) {
            val plants = store.list(ctx.space, "plants").map { restored[it.key] ?: it }
            val cuts = store.list(ctx.space, "propagations").map { restored[it.key] ?: it }
            val mergeTargets = raw.mapNotNull { id(it, "mergedIntoId") }.toSet()
            var places=raw
            for((made,json) in created.entries.reversed()){
                val exact=places.find{it.key.id==made}?:continue
                if (exact.json != json || made in mergeTargets) continue
                // Undo removes its own spot first. Never cascade to a remaining spot, even through a merge.
                if (directory(places).spotsIn(made).isNotEmpty()) continue
                val removed=try{PlaceWrites(places,role,ctx).remove(made,plants,cuts)}catch(_:PlaceRefused){emptyList()}
                places=places.filterNot{it.key.id in removed.map{row->row.key.id}}+removed
                result.addAll(removed.map{RecordWrite.New(it)})
            }
        }
        return result to true
    }
    /** Recheck each arrival under the save lock. A later move indoors still leaves a pest check due. */
    suspend fun inspectCameIn(ids: List<String>, quarantine: Boolean, days: Int): Pair<List<RecordWrite>, Int> {
        requireEdit()
        val dir = directory(store.list(ctx.space, "places"))
        val writes = mutableListOf<RecordWrite>()
        var answered = 0
        for (id in ids.distinct()) {
            val record = row("plants", id) ?: continue
            val plant = reader.decode<Plant>(record.data)?.takeIf { it.inCollection } ?: continue
            val place = dir.find(plant.placeId) ?: continue
            if (dir.isOutdoors(place.id) || dir.roomOf(place.id)?.leftOn != null) continue
            if (quarantine && plant.quarantinedSince != null) continue
            writes += inspection(record, quarantine, days, dir)
            answered++
        }
        return writes to answered
    }

    suspend fun inspect(id:String,quarantine:Boolean,days:Int=14):List<RecordWrite>{
        // The web room map places both Quarantine and Checked without signs behind <IfCan Edit>.
        requireEdit()
        val r=row("plants",id)?:throw RoomMapChanged();val p=reader.decode<Plant>(r.data)?.takeIf{it.inCollection}?:throw RoomMapChanged()
        if (quarantine && p.quarantinedSince != null) return emptyList()
        return inspection(r, quarantine, days, directory(store.list(ctx.space, "places")))
    }

    private suspend fun inspection(record: RawRecord, quarantine: Boolean, days: Int, dir: Places): List<RecordWrite> {
        val day = ctx.now.toLocalDateTime(ctx.zone).date
        return if (quarantine) PlantActionWrites.setQuarantine(record, day, days, lookups(dir), role, ctx)
        else listOf(PlantFormSave.plantCheck(record.key.id, day, ctx))
    }
}
