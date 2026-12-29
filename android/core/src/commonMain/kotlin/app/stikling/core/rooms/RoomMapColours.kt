package app.stikling.core.rooms

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

enum class MapWater { Week, TwoWeeks, Longer, NotLogged }
enum class MapPest { None, Seen, ToCheck, Checked, InCase }
data class WaterPaint(val days:Int?,val changed:Boolean=false){
    val group get()=when(days){null->MapWater.NotLogged; in 0..6->MapWater.Week; in 7..13->MapWater.TwoWeeks;else->MapWater.Longer}
}
data class LightPaint(val lux:Int?,val day:String?,val lamps:List<String>){
    val level get()=lux?.let{when{it<200*10.764->0;it<500*10.764->1;it<1000*10.764->2;else->3}}
}
data class PestPaint(val mark:MapPest,val cases:List<String>,val last:LocalDate?=null)
data class MapColourBook(val water:Map<String,WaterPaint>,val light:Map<String,LightPaint>,val pests:Map<String,PestPaint>,val cases:Map<String,String>,val unmarked:List<String>)
class MapColourReader(private val store:RecordStore,private val ctx:WriteContext) {
    private val reader=RecordReader(ctx.zone)
    private suspend inline fun <reified T> all(kind:String)=store.list(ctx.space,kind).mapNotNull{reader.decode<T>(it.data)}
    suspend fun load(book:MapBook,room:String,today:LocalDate):MapColourBook {
        val places=Places(store.list(ctx.space,"places").mapNotNull{reader.decode<Place>(it.data,keepMerges=true)})
        val items=book.items.filter{book.room(it.at)?.id==room};val ids=items.map{it.id}.toSet()
        val plants=all<Plant>("plants").filter{it.id in ids}.associateBy{it.id}
        val latest=all<CareLog>("careLogs").filter{it.plantId in ids && it.kind.name in setOf("Watered","ToppedUp")}.groupBy{it.plantId}.mapValues{(_,rows)->rows.maxWith(compareBy({it.occurredOn},{it.createdAt}))}
        val cut=all<PropagationCareLog>("propagationCareLogs").filter{it.propagationId in ids && it.kind.name in setOf("Watered","ChangedWater")}.groupBy{it.propagationId}.mapValues{(_,rows)->rows.maxWith(compareBy({it.occurredOn},{it.createdAt}))}
        val water=items.associate{i->
            val row=latest[i.id]; val p=plants[i.id];val day=if(i.cutting)cut[i.id]?.occurredOn else row?.occurredOn?.takeIf{d->p!=null && p.wateringSince?.let{it>d}!=true && p.notLogged.none{it.crosses(d,today)}}
            i.id to WaterPaint(day?.daysUntil(today)?.coerceAtLeast(0),i.cutting&&cut[i.id]?.kind?.name=="ChangedWater")
        }
        val readings=store.list(ctx.space,"placeReadings").filterNot{it.isDeleted()}.map{it.data}
        fun JsonObject.s(k:String)=(webField(k) as? JsonPrimitive)?.contentOrNull
        val lamps=all<GrowLight>("growLights")
        val light=(book.spots.filter{it.parent==room}.map{it.id}+room).associateWith{at->
            val own=readings.filter{book.canonical(guid(it.s("placeId")))==at && it.s("lux")?.toIntOrNull()!=null}
            val newest=own.maxWithOrNull(compareBy({it.s("day")},{it.s("time")},{app.stikling.core.sync.timestamp(it.s("createdAt"),ctx.zone)}))
            LightPaint(newest?.s("lux")?.toIntOrNull(),newest?.s("day"),lamps.filter{book.canonical(it.placeId) in setOf(at,room)}.map{it.name})
        }
        val cases=all<PestCase>("pestCases");val open=cases.filter{it.isOpen}
        val treatments=store.list(ctx.space,"pestTreatments").mapNotNull{raw->reader.decode<PestTreatment>(raw.data)?.let{it to guid(raw.data.s("plantId"))}}
        val seen=plants.mapValues{(id,_)->open.filter{c->id in c.foundOnPlantIds || c.scope==PestScope.PickedPlants&&c.foundOnPlantIds.isEmpty()&&id in c.plantIds}}
        val pests=items.associate{i->
            val own=seen[i.id].orEmpty();val p=plants[i.id]
            val neighbour=if(p!=null&&i.at!=room)items.filter{it.id!=i.id&&it.at==i.at}.flatMap{seen[it.id].orEmpty()}.distinct() else emptyList()
            val inCase=if(p!=null)open.filter{c->c.scope==PestScope.PickedPlants && c.foundOnPlantIds.isNotEmpty()&&PestService.covers(c,p,places)}else emptyList()
            val result=when{
                own.isNotEmpty()->PestPaint(MapPest.Seen,own.map{it.id})
                neighbour.isNotEmpty() && p!=null->{
                    val last=treatments.filter{(t,plant)->(t.kind==PestTreatmentKind.Checked&&plant==p.id)||
                        (t.kind==PestTreatmentKind.Checked||t.kind==PestTreatmentKind.TrapCount&&t.onTrap!=null)&&cases.any{it.id==t.caseId&&PestService.covers(it,p,places)}}
                        .maxOfOrNull{it.first.occurredOn}
                    val checked=last!=null && last.daysUntil(today) in 0..6 && neighbour.all{last>=maxOf(it.startedOn,it.treatingAgainOn?:it.startedOn)}
                    PestPaint(if(checked)MapPest.Checked else MapPest.ToCheck,neighbour.map{it.id},last.takeIf{checked})
                }
                inCase.isNotEmpty()->PestPaint(MapPest.InCase,inCase.map{it.id})
                else->PestPaint(MapPest.None,emptyList())
            };i.id to result
        }
        val unmarked=open.filter{c->(c.scope==PestScope.Everywhere||c.scope==PestScope.Room&&book.room(c.placeId)?.id==room)&&c.foundOnPlantIds.none{it in ids}}.map{it.id}
        return MapColourBook(water,light,pests,cases.associate{it.id to it.pest.name},unmarked)
    }
}
