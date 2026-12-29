package app.stikling.readings

import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditAnswers
import app.stikling.core.lights.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.shelves.*
import app.stikling.core.storage.*
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.ClockStyle
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.storage.saveWrites
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import kotlin.time.Clock
import kotlinx.datetime.*
import kotlinx.serialization.json.*

internal class RoomsSession(val store: RecordStore, val active: ActiveRecords, val current: () -> Boolean,
    val saved: () -> Unit, val zone: TimeZone = TimeZone.currentSystemDefault(), val clock: Clock = Clock.System) {
    val role get() = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    val space get() = active.space
    fun context() = WriteContext(space,clock.now(),zone,active.personId) { UUID.randomUUID().toString() }
    suspend fun one(kind: String,id: String) = store.find(RecordKey(space,kind,id))
    suspend fun all(kind: String) = store.list(space,kind)
    fun now() = clock.now().toLocalDateTime(zone)
    private suspend fun write(block: suspend () -> List<RecordWrite>) {
        require(active.canEdit)
        store.saveWrites(current,saved) { block() to Unit }
    }

    /** Row and raw form source belong to the same snapshot, even during a pull. */
    data class Meter(val page: RoomReadingsPage,val sources: Map<String,RawRecord>,val dates: RoomShelfDates)
    private suspend fun dates(danish: Boolean): RoomShelfDates {
        val settings = SettingsReader(store.latestSettings(active.person,zone)?.data)
        return RoomShelfDates(danish,settings.choice("dates",DateStyle.entries) ?: DateStyle.DayFirst,
            settings.choice("clock",ClockStyle.entries) ?: ClockStyle.TwentyFourHour)
    }
    suspend fun meter(id: String,danish: Boolean): Meter? = store.withPullLock {
        val page = RoomReadingsLoader(store,context(),active.person).load(id,role,danish) ?: return@withPullLock null
        Meter(page,all("placeReadings").associateBy { it.key.id },dates(danish))
    }
    suspend fun meterSave(id: String,placeId: String,original: RawRecord?, units: PlantFormUnits, form: RoomMeterForm,
        touched: Set<String>, answers: EditAnswers) = write {
        val ctx=context()
        val p=RoomReadingsLoader(store,ctx,active.person).load(placeId,role,units.danish) ?: error("Place gone")
        val page=p.copy(units=units)
        // Convert once using the units actually shown in the saved form, not a later preference.
        val typed=page.screenFields(ctx.copy(newId={id}),role,form)
        RoomScreenEdits.save(id,"placeReadings",original,one("placeReadings",id),typed,touched,answers,ctx) { values,base ->
            PlaceMeterWrites(ctx,role).save(id,values,listOfNotNull(base))
        }
    }
    suspend fun removeMeter(id: String,placeId: String,seen: RawRecord) = write {
        val ctx=context()
        val p=RoomReadingsLoader(store,ctx,active.person).load(placeId,role,false) ?: error("Place gone")
        require(one("placeReadings",id)?.json == seen.json)
        p.remove(ctx,role,p.rows.single { it.id==id },true,all("placeReadings"))
    }

    data class Lamps(val here:String,val places:Places,val rows:List<RoomScreenEdits.Lamp>,val daylight:DaylightToday?)
    suspend fun lamps(placeId: String): Lamps? = store.withPullLock {
        val ctx=context(); val places=RoomScreenEdits.places(all("places"),ctx)
        val here=places.find(placeId) ?: return@withPullLock null
        val latitude=SettingsReader(store.latestSettings(active.person,zone)?.takeUnless {it.isDeleted()}?.data).latitude
        Lamps(here.id,places,RoomScreenEdits.lamps(here.id,places,all("growLights"),zone),latitude?.let {Daylight.today(now().date,it)})
    }
    suspend fun lampSave(id: String,placeId:String,original:RawRecord?, boxes:Map<String,String>,touched:Set<String>,answers:EditAnswers) = write {
        val ctx=context(); val places=all("places"); val directory=RoomScreenEdits.places(places,ctx)
        require(directory.find(placeId)!=null)
        val collection=LitCollection(places,all("plants"),all("propagations"))
        val typed=buildJsonObject {
            put("name",boxes["name"].orEmpty())
            put("notes",boxes["notes"]?.ifBlank { null })
            val at=boxes["placeId"]?.ifBlank { null }
            if (at!=null && (original==null || "placeId" in touched)) require(directory.find(at)!=null)
            put("placeId",at)
            fun number(s:String?):BigDecimal? {
                val n=s?.trim()?.toBigDecimalOrNull() ?: return null
                if(n.signum()==0) return BigDecimal.ZERO
                val magnitude=n.precision().toLong()-n.scale().toLong()
                if(magnitude < -28) return BigDecimal.ZERO
                if(magnitude > 29) return null
                val v=if(n.scale()>28) n.setScale(28,RoundingMode.HALF_EVEN) else n
                return v.takeIf {it.abs()<=BigDecimal("79228162514264337593543950335")}
            }
            put("watts",number(boxes["watts"])?.coerceIn(BigDecimal("-1"),BigDecimal("100000"))?.setScale(0,RoundingMode.HALF_UP)?.toInt())
            put("hoursPerDay",number(boxes["hoursPerDay"])?.let { Json.parseToJsonElement(it.toPlainString()) } ?: JsonNull)
        }
        val latest=one("growLights",id)
        val restoring=original!=null && (latest==null || latest.isDeleted())
        RoomScreenEdits.save(id,"growLights",original,latest,typed,touched,answers,ctx) { values,base ->
            val writer=GrowLampWrites(ctx,role)
            val built=writer.save(id,values,listOfNotNull(base),collection)
            // The restored source is used for the raw payload; previously no living lamp lit any place.
            // GrowLightService.WriteAsync reads that previous location from the actual store, not from the form.
            if(restoring) built.take(1) + writer.save(id,values,emptyList(),collection).drop(1) else built
        }
    }
    suspend fun removeLamp(id:String,seen:RawRecord) = write {
        val ctx=context(); val latest=one("growLights",id)
        require(latest?.json==seen.json)
        GrowLampWrites(ctx,role).delete(id,listOfNotNull(latest),LitCollection(all("places"),all("plants"),all("propagations")))
    }

    suspend fun shelves(language:String) = store.withPullLock { ShelfPhotoPageLoader(store,space,zone).load(role,language) }
    suspend fun shelfView(language:String) = store.withPullLock {
        ShelfPhotoPageLoader(store,space,zone).load(role,language) to dates(language.startsWith("da"))
    }
    suspend fun mark(id:String,photo:String,subject:ShelfSubject,point:ShelfPoint) = write {
        val ctx=context()
        ShelfPhotoRules.confirmMark(id,one("photoMarks",id),one("photos",photo),
            one(if(subject.kind==SubjectType.Plant) "plants" else "propagations",subject.id),subject,photo,point,role,ctx)
    }
    suspend fun unmark(photo:String,id:String) = write { ShelfPhotoRules.removeMark(photo,id,one("photoMarks",id),role,context()) }
    suspend fun removePicture(id:String) = write { ShelfPhotoRules.deletePhoto(id,one("photos",id),all("photoMarks"),role,context()) }
}
