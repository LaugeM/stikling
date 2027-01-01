package app.stikling.readings

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.edits.EditAnswers
import app.stikling.core.lights.RoomMeterForm
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.shelves.ShelfPoint
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test

class RoomsSessionTest {
    private val store=MemoryRecordStore()
    private var here=true
    private var changed=0
    private val s=RoomsSession(store,ActiveRecords(),{here},{changed++},TimeZone.UTC)
    private fun id(n:Int)="a2000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun raw(kind:String,n:Int,body:String)=RawRecord.read(s.space,kind,"{\"id\":\""+id(n)+"\","+body+"}")
    @Test fun changingCollectionBeforeCommitCannotWriteAnything()=runBlocking {
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Test room\"")))
        here=false
        val status=runCatching {s.meterSave(id(2),id(1),null,PlantFormUnits(),RoomMeterForm(LocalDate(2025,1,1),light="2000"),emptySet(),EditAnswers())}
        assertTrue(status.isFailure)
        assertTrue(s.all("placeReadings").isEmpty());assertEquals(0,changed)
    }
    @Test fun sameNewReadingTwiceSavesOnceWithSameIdAndNoExtraSync()=runBlocking {
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Test room\"")))
        val f=RoomMeterForm(LocalDate(2025,1,1),"09:30","890")
        repeat(2){s.meterSave(id(2),id(1),null,PlantFormUnits(),f,emptySet(),EditAnswers())}
        val m=requireNotNull(s.meter(id(1),false))
        assertEquals(id(2),m.page.rows.single().id);assertEquals(890,m.page.rows.single().values.lux);assertEquals(1,changed)
    }
    @Test fun invalidTimeCannotWriteExistingReadingButClearingAndValidTimeCan()=runBlocking {
        val old=raw("placeReadings",2,"\"placeId\":\""+id(1)+"\",\"day\":\"2025-01-01\",\"lux\":890,\"time\":\"12:30:00\"")
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Test room\""),old))
        val snapshot=requireNotNull(s.meter(id(1),false))
        val form=snapshot.page.open(s.now(),snapshot.page.rows.single())
        suspend fun edit(original:RawRecord,time:String) = s.meterSave(id(2),id(1),original,snapshot.page.units,
            form.copy(time=time),setOf("time"),EditAnswers())
        assertTrue(runCatching{edit(old,"25:00")}.isFailure)
        assertEquals(old.json,s.one("placeReadings",id(2))!!.json);assertEquals(0,changed)
        edit(old,"")
        val cleared=requireNotNull(s.one("placeReadings",id(2)))
        assertNull(s.meter(id(1),false)!!.page.rows.single().time)
        edit(cleared,"14:05")
        assertEquals(kotlinx.datetime.LocalTime(14,5),s.meter(id(1),false)!!.page.rows.single().time)
        assertEquals(2,changed)
    }

    @Test fun shelfMarkReplayAndDeleteAreAtomicAndNeverDeleteThePlant()=runBlocking {
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Shelf\""),raw("plants",2,"\"nickname\":\"Blue\""),
            raw("photos",3,"\"subjectType\":\"Place\",\"subjectId\":\""+id(1)+"\"")))
        val item=s.shelves("en").picks(id(3),"Blue").items.single()
        repeat(2){s.mark(id(4),id(3),item,ShelfPoint(.2,.8))}
        assertEquals(1,changed);assertEquals(1,s.shelves("en").detail(id(3))!!.dots.size)
        s.removePicture(id(3))
        assertNull(s.shelves("en").detail(id(3)));assertTrue(s.one("photoMarks",id(4))!!.isDeleted())
        assertFalse(s.one("plants",id(2))!!.isDeleted());assertEquals(2,changed)
    }

    @Test fun staleShelfPickerNeverAddsAnotherDotForAnUnavailableChoice()=runBlocking {
        val place=raw("places",1,""""name":"Shelf"""")
        val photo=raw("photos",3,""""subjectType":"Place","subjectId":"${id(1)}"""")
        val plant=raw("plants",2,""""nickname":"Blue"""")
        store.saveLocal(listOf(place,plant,photo))
        val choice=s.shelves("en").picks(id(3),"Blue").items.single()
        store.saveLocal(listOf(raw("plants",2,""""nickname":"Blue","status":"Died"""")))
        assertTrue(runCatching { s.mark(id(4),id(3),choice,ShelfPoint.center) }.isFailure)
        assertTrue(s.all("photoMarks").isEmpty())
        store.saveLocal(listOf(plant))
        s.mark(id(5),id(3),choice,ShelfPoint.center)
        assertTrue(runCatching { s.mark(id(4),id(3),choice,ShelfPoint.center) }.isFailure)
        assertEquals(listOf(id(5)),s.all("photoMarks").map { it.key.id })
        assertEquals(1,changed)
    }

    @Test fun aMarkForACuttingWithThePlantsIdBlocksTheOldPickerOnlyWhileItIsVisible()=runBlocking {
        val picture=raw("photos",3,""""subjectType":"Place","subjectId":"${id(1)}"""")
        val plant=raw("plants",2,""""nickname":"Blue"""")
        val cutting=raw("propagations",2,""""nickname":"Fern"""")
        store.saveLocal(listOf(picture,plant,cutting))
        val picked=s.shelves("en").picks(id(3),"Blue").items.single()
        val arrived=raw("photoMarks",5,""""photoId":"${id(3)}","subjectId":"${id(2)}","subjectType":"Propagation"""")
        store.saveLocal(listOf(arrived))
        assertEquals(0,s.shelves("en").picks(id(3),"Blue").total)
        assertTrue(runCatching { s.mark(id(4),id(3),picked,ShelfPoint.center) }.isFailure)
        assertEquals(listOf(id(5)),s.all("photoMarks").map { it.key.id }); assertEquals(0,changed)
        store.saveLocal(listOf(raw("propagations",2,""""deletedAt":"2026-01-01T10:00:00Z"""")))
        assertEquals(1,s.shelves("en").picks(id(3),"Blue").total)
        s.mark(id(4),id(3),picked,ShelfPoint.center)
        assertEquals(setOf(id(4),id(5)),s.all("photoMarks").map { it.key.id }.toSet()); assertEquals(1,changed)
        assertEquals(arrived.json,s.one("photoMarks",id(5))!!.json)
    }

    @Test fun signedInViewerAndHelperCanReadButCannotEditLampsReadingsOrShelfPhotos()=runBlocking {
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Test room\"")))
        for(role in listOf(CollectionRole.Viewer,CollectionRole.Helper)){
            val who=ActiveRecords(login=Login("synthetic"),role=role)
            val read=RoomsSession(store,who,{true},{error("No write notification")},TimeZone.UTC)
            assertFalse(requireNotNull(read.meter(id(1),false)).page.mayEdit)
            assertFalse(read.shelves("da").list().mayEdit)
            assertTrue(runCatching{read.lampSave(id(4),null,mapOf("name" to "Lamp","placeId" to id(1)),setOf("name"),EditAnswers())}.isFailure)
            assertTrue(runCatching{read.removePicture(id(4))}.isFailure)
        }
        assertTrue(s.all("growLights").isEmpty())
    }

    @Test fun changingARecordAfterOpeningDoesNotAuthorizeItsOldDeleteButton()=runBlocking {
        val place=raw("places",1,"\"name\":\"Room\"")
        val lamp=raw("growLights",4,"\"name\":\"Desk\",\"placeId\":\""+id(1)+"\"")
        val updated=raw("growLights",4,"\"name\":\"New lamp\",\"placeId\":\""+id(1)+"\"")
        store.saveLocal(listOf(place,lamp))
        val seen=s.lamps(id(1))!!.rows.single().raw
        store.saveLocal(listOf(updated))
        assertTrue(runCatching {s.removeLamp(id(4),seen)}.isFailure)
        assertEquals(updated.json,s.one("growLights",id(4))!!.json);assertEquals(0,changed)
    }

    @Test fun restoringAnExistingLampAddsLightHistoryOnceWithoutRemovingAnImaginaryOldLight()=runBlocking {
        val living=raw("growLights",4,"\"name\":\"Desk\",\"placeId\":\""+id(1)+"\",\"futureExtra\":42")
        val removed=raw("growLights",4,"\"deletedAt\":\"2025-01-02T00:00:00Z\"")
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Room\""),removed,
            raw("plants",6,"\"placeId\":\""+id(1)+"\"")))
        s.lampSave(id(4),living,mapOf("name" to "Desk","placeId" to id(1)),
            emptySet(),EditAnswers(bringBack=true))
        assertFalse(requireNotNull(s.one("growLights",id(4))).isDeleted())
        assertTrue(s.one("growLights",id(4))!!.json.contains("futureExtra"))
        val log=s.all("timeline").single()
        assertTrue(log.json.contains("GotGrowLight"));assertFalse(log.json.contains("GrowLightRemoved"))
    }

    private suspend fun lamp(boxes:Map<String,String>,original:RawRecord?)=s.lampSave(id(4),original,
        mapOf("name" to "Desk","placeId" to id(1),"watts" to "","hoursPerDay" to "","notes" to "")+boxes,boxes.keys,EditAnswers())

    @Test fun aDecimalCommaIsSavedAsTheNumberItMeans()=runBlocking {
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Room\"")))
        lamp(mapOf("hoursPerDay" to "7,5"),null)
        assertTrue(s.one("growLights",id(4))!!.json.contains("\"hoursPerDay\":7.5"))
        s.meterSave(id(2),id(1),null,PlantFormUnits(),RoomMeterForm(LocalDate(2025,1,1),temperature="21,5"),emptySet(),EditAnswers())
        assertEquals("21.5",s.meter(id(1),false)!!.page.rows.single().values.temperatureC.toString())
    }

    @Test fun textThatIsNoNumberStopsTheSaveAndKeepsWhatWasStored()=runBlocking {
        val stored=raw("growLights",4,"\"name\":\"Desk\",\"placeId\":\""+id(1)+"\",\"watts\":30,\"hoursPerDay\":8")
        val reading=raw("placeReadings",2,"\"placeId\":\""+id(1)+"\",\"day\":\"2025-01-01\",\"lux\":890,\"temperatureC\":20")
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Room\""),stored,reading))
        for (boxes in listOf(
            mapOf("watts" to "40 W"), mapOf("watts" to "1,000"), mapOf("watts" to "+1.500"),
            mapOf("hoursPerDay" to "8 hours"), mapOf("hoursPerDay" to "1e1"),
        ))
            assertTrue(boxes.toString(),runCatching{lamp(boxes,stored)}.isFailure)
        val form=requireNotNull(s.meter(id(1),false)).page.let { it.open(s.now(),it.rows.single()) }
        assertTrue(runCatching{s.meterSave(id(2),id(1),reading,PlantFormUnits(),form.copy(temperature="21 C"),
            setOf("temperatureC"),EditAnswers())}.isFailure)
        assertEquals(stored.json,s.one("growLights",id(4))!!.json)
        assertEquals(reading.json,s.one("placeReadings",id(2))!!.json);assertEquals(0,changed)
    }

    @Test fun aGrowLightIsNotSavedWithoutARoomOrSpotThatIsThere()=runBlocking {
        val stored=raw("growLights",4,"\"name\":\"Desk\",\"placeId\":\""+id(1)+"\"")
        store.saveLocal(listOf(raw("places",1,"\"name\":\"Room\""),stored))
        for(place in listOf("",id(9))) assertTrue(place,runCatching{lamp(mapOf("placeId" to place),stored)}.isFailure)
        assertEquals(stored.json,s.one("growLights",id(4))!!.json);assertEquals(0,changed)
    }

    @Test fun signedDecimalsRoundTripAndMistypedTemperatureNeverClearsAnExistingReading() = runBlocking {
        for (danish in listOf(true,false)) {
            store.saveLocal(listOf(raw("places",1,""""name":"Room""""),
                raw("placeReadings",2,""""placeId":"${id(1)}","day":"2025-01-01","temperatureC":20,"lux":100""")))
            suspend fun change(text: String) {
                val snapshot = requireNotNull(s.meter(id(1),danish))
                val form = snapshot.page.open(s.now(),snapshot.page.rows.single()).copy(temperature=text)
                s.meterSave(id(2),id(1),snapshot.sources.getValue(id(2)),snapshot.page.units,form,setOf("temperatureC"),EditAnswers())
            }
            for (text in listOf("-7,5","7.5")) {
                change(text)
                val page = requireNotNull(s.meter(id(1),danish)).page
                val form = page.open(s.now(),page.rows.single())
                val expected = (if (text.startsWith('-')) "-" else "") + (if (danish) "7,5" else "7.5")
                assertEquals(expected,boxShown("temperatureC",requireNotNull(form.temperature),danish))
            }
            val before = s.one("placeReadings",id(2))!!.json
            for (text in listOf("7,5,,","-")) {
                assertTrue(runCatching { change(text) }.isFailure)
                assertEquals(before,s.one("placeReadings",id(2))!!.json)
            }
            change("")
            val remaining = requireNotNull(s.meter(id(1),danish)).page.rows.single().values
            assertNull(remaining.temperatureC); assertEquals(100,remaining.lux)
        }
    }
}
