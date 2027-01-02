package app.stikling.core.rooms

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.plantform.formStamp
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** An answer is scoped to the particular place, not to the next room to ask about its map. */
class MapQuestion(val id:String, val question:EditQuestion):Exception()
open class RoomMapChanged:Exception()
/** The plant or cutting is no longer where the person saw it, as when another device moved it. */
class RoomMapMovedSince(/** Where it stands now. */ val at:String?):RoomMapChanged()
object RoomMapSave {
    /** Prepare the whole set under the caller's pull lock; write all of it or none. */
    fun changes(book:MapBook,stored:Map<String,RawRecord>,form:MapForm,ctx:WriteContext,answers:Map<String,EditAnswers> = emptyMap()):List<RawRecord> {
        val room=form.roomId?.let{id->book.rooms.find{it.id==id&&!it.left}?:throw RoomMapChanged()}
        return buildList{
            for((id,rawMine) in form.draft){
                val place=book.place(id)?:continue
                if(room==null && (place.parent!=null || place.left) || room!=null && id!=room.id && place.parent!=room.id) continue
                val current=stored[id]?:continue
                val old=form.opened.getValue(id)
                val now=current.data.webField("map")?.takeUnless{it==JsonNull}?.let{it as? JsonObject?:throw RoomMapChanged()} ?: emptyMapObject
                fun view(obj:JsonObject)=JsonObject(rawMine.keys.associateWith{k->
                    val v=obj.webField(k)?:JsonNull
                    val n=(v as? JsonPrimitive)?.takeUnless{it.isString}?.doubleOrNull
                    if(n==null||!n.isFinite())v else if(k in setOf("homeRow","homeColumn","homeTurn","levels"))JsonPrimitive(n.toInt())else JsonPrimitive(n)
                })
                val before=view(old);val newer=view(now);val drawn=view(form.drawn.getValue(id));val mine=view(rawMine)
                // A repeated Save of the same original form is an acknowledgement, not
                // a new three-way conflict on the other members of the placement group.
                if(newer==mine)continue
                val untouched=drawn==mine
                if(untouched && ((room==null && newer["homeRow"]!=JsonNull && newer["homeColumn"]!=JsonNull) || room!=null && before!=newer))continue
                val opaqueSpot = room != null && id != room.id && (MapGeometry.unknownKind(old) || MapGeometry.unknownWall(old) ||
                    MapGeometry.unknownKind(now) || MapGeometry.unknownWall(now))
                // A fallback for an unknown selection is only a drawing. Do not materialise its guessed
                // dimensions or replace its raw kind/wall, even from a draft saved by an older build.
                if (opaqueSpot && untouched) continue
                val newForm=JsonObject(mine.mapValues { (k,v) -> when {
                    // Preserve the opened components of MY position. The merge takes the entire
                    // newer group if untouched, or asks about both complete positions on overlap.
                    opaqueSpot && mine[k]==drawn[k] -> before[k] ?: JsonNull
                    newer[k]!=before[k] && mine[k]==drawn[k] -> before[k] ?: JsonNull
                    else -> v
                } })
                val groups=if(room==null) listOf(listOf("homeRow","homeColumn","homeTurn"))
                    else if(id!=room.id) listOf(listOf("wall","x","y")) else emptyList()
                val merged=try { EditShape(groups).merge(before,newForm,newer,answers[id]?:EditAnswers()) }
                    catch(a:AskFirst){throw MapQuestion(id,a.question)}
                if(merged==newer)continue
                val whole=now.toMutableMap()
                for((key,value) in merged) {
                    if(newer[key]==value)continue
                    whole.keys.removeAll{it.isWebField(key)}
                    whole[key]=value
                }
                add(current.editToSave(current.data.setEdits("map",JsonObject(whole))+
                    current.data.setEdits("updatedAt",JsonPrimitive(formStamp(nextUpdatedPast(current.data,ctx.now,ctx.zone))))))
            }
        }
    }
}
