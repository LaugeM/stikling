package app.stikling.maps

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.rooms.*
import app.stikling.core.maps.checkMapNeighbour
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.latestSettings
import app.stikling.core.settings.SyncedSettingsLoader
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import app.stikling.core.today.*
import app.stikling.storage.saveWrites
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone

internal class MapsSession(val store:RecordStore,val active:ActiveRecords,val language:String,val current:()->Boolean,
    val saved:()->Unit,val feet:Boolean=false,val zone:TimeZone=TimeZone.currentSystemDefault(),val clock:Clock=Clock.System,val dateOrder:MapDateOrder=MapDateOrder.DayFirst,val revision:Long=0L) {
    fun ctx()=WriteContext(active.space,clock.now(),zone,active.personId){UUID.randomUUID().toString()}
    suspend fun book():MapBook {check(current());return RoomMapReader(store,active.space,zone).load(language).also{check(current())}}
    private val role get()=if(active.canEdit)CollectionRole.Editor else active.role?:CollectionRole.Viewer
    /** The result is retained after a verified transaction, so the move's original undo
     * receipt is returned even if the storage acknowledgement was lost. */
    private suspend fun <T> commit(build:suspend ()->Pair<List<RecordWrite>,T>):T {
        val result=store.saveWrites(checkCurrent={check(current()&&active.canEdit)},gone=::RoomMapChanged,persist={rows->
            try {store.saveLocal(rows)} catch(e:CancellationException){throw e} catch(e:Exception) {
                // Storage may commit just before a receipt is lost. Confirm every expected row inside
                // the same pull lock; never report success from a partial write or notify another owner.
                if(!rows.all{store.find(it.key)?.json==it.json})throw e
            }
        },build=build)
        if(result.first.isNotEmpty())saved()
        return result.second
    }
    suspend fun save(f:MapForm,answers:Map<String,EditAnswers>)=commit {
        val b=book();val rows=store.list(active.space,"places").associateBy{it.key.id}
        RoomMapSave.changes(b,rows,f,ctx(),answers).map { RecordWrite.New(it) } to Unit
    }
    suspend fun move(item:RoomMapItem,id:String?,input:String?,bringIn:Boolean=false)=commit{RoomMapMoves(store,ctx(),role).move(item,id,input,bringIn)}
    suspend fun undo(receipt:RoomMoveReceipt)=commit{RoomMapMoves(store,ctx(),role).undo(receipt)}
    suspend fun undo(receipts:List<RoomMoveReceipt>)=commit{RoomMapMoves(store,ctx(),role).undo(receipts)}
    suspend fun checkNeighbour(room:String,id:String)=commit {
        checkMapNeighbour(store,ctx(),role,language,room,id) to Unit
    }
    suspend fun inspect(id:String,quarantine:Boolean)=commit{
        val q=if(quarantine)SyncedSettingsLoader(store,active.space,ctx().copy(space=active.person)).load().quarantineDays else 14
        RoomMapMoves(store,ctx(),role).inspect(id,quarantine,q) to Unit
    }
    /** The same answer for several plants, saved in one write, so a failure answers none of them. */
    suspend fun inspect(ids:List<String>,quarantine:Boolean)=commit{
        val context=ctx()
        val q=if(quarantine)SyncedSettingsLoader(store,active.space,context.copy(space=active.person)).load().quarantineDays else 14
        val moves=RoomMapMoves(store,context,role)
        ids.flatMap{moves.inspect(it,quarantine,q)} to Unit
    }
}

internal enum class MapDateOrder { DayFirst, MonthFirst, YearFirst }
internal suspend fun RecordStore.mapDateOrder(active:ActiveRecords,zone:TimeZone):MapDateOrder {
    val value=(latestSettings(active.person,zone)?.takeUnless{it.isDeleted()}?.data?.webField("dates") as? JsonPrimitive)?.contentOrNull
    return when(value?.lowercase()){ "monthfirst","1"->MapDateOrder.MonthFirst;"yearfirst","2"->MapDateOrder.YearFirst;else->MapDateOrder.DayFirst }
}
internal fun mapDate(day:String?,language:String,order:MapDateOrder):String {
    val date=runCatching{LocalDate.parse(day.orEmpty())}.getOrNull()?:return ""
    val danish=language.startsWith("da",ignoreCase=true)
    val locale=if(danish)Locale.forLanguageTag("da-DK")else Locale.US
    val pattern=when(order){MapDateOrder.DayFirst->if(danish)"d. MMM yyyy" else "d MMM yyyy"
        MapDateOrder.MonthFirst->"MMM d, yyyy";MapDateOrder.YearFirst->"yyyy-MM-dd"}
    return date.format(DateTimeFormatter.ofPattern(pattern,locale))
}
/** Same role guard for the empty home as for its arrangement form. */
internal fun canAddMapRoom(active:ActiveRecords)=active.canEdit
