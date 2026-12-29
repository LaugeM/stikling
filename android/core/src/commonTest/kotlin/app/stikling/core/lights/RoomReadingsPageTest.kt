package app.stikling.core.lights

import app.stikling.core.goldenVectors
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class RoomReadingsPageTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val ctx = WriteContext(space, Instant.parse("2026-11-01T22:30:01Z"), UtcOffset(hours=2).asTimeZone(), null) {
        "abcdef00-1234-4567-89ab-000000000910"
    }
    private val room = "abcdef00-1234-4567-89ab-000000000101"
    private val now = ctx.now.toLocalDateTime(ctx.zone)
    private fun JsonObject.s(k:String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.strings(k:String) = getValue(k).jsonArray.map { it.jsonPrimitive.content }
    private fun record(kind:String, data:String) = RawRecord.read(space,kind,data)
    private fun blank(edit:Boolean=true) = RoomReadingsPage(room,"Room", emptyList(),emptyList(),PlantFormUnits(),edit)

    @Test
    fun rowsSuggestionsUnitsAndLightGuessesMatchTheLiveReferenceFunctions() {
        val cases = wireJson.parseToJsonElement(goldenVectors("room-readings-page")).jsonObject.getValue("cases").jsonArray
        assertEquals(97,cases.size)
        for(item in cases.map { it.jsonObject }) {
            val a=item.getValue("input").jsonObject
            val want=item.getValue("expected").jsonObject
            val name=item.s("name")
            if(a.s("kind")=="rows") {
                val places=RoomReadingsLoader.knownPlaces(a.getValue("places").jsonArray.map { record("places",it.toString()) },ctx)
                val page=places.find(guid(a.s("placeId")))?.let { RoomReadingsLoader.page(places,it,
                    a.getValue("readings").jsonArray.map { r->record("placeReadings",r.toString()) },ctx,PlantFormUnits(),CollectionRole.Editor) }
                assertEquals(want.strings("ids"),page?.rows.orEmpty().map { it.id },name)
                assertEquals(want.strings("windows"),page?.windows.orEmpty(),name)
            } else if(a.s("kind")=="validation") {
                fun value(k:String)=a[k]?.jsonPrimitive?.contentOrNull
                val values=RoomReadingValues(value("lux")?.toInt(),value("temperatureC"),value("humidityPercent")?.toInt())
                assertEquals(want.strings("problems"),readingProblems(a.s("placeId"),LocalDate.parse(a.s("day")),
                    LocalDate.parse(a.s("today")),values).map { it.name },name)
            } else {
                val units=PlantFormUnits(a.s("inches").toBoolean(),a.s("fahrenheit").toBoolean(),a.s("da").toBoolean())
                val lux=a.s("lux").toInt()
                val values=RoomReadingValues(lux,a.s("c"),a.s("h").toInt())
                assertEquals(listOf(want.s("light"),want.s("temperature"),want.s("humidity")),values.labels(units),name)
                assertEquals(want.s("guess"),roomLightGuess(lux).name,name)
                assertEquals(want.s("inputLight"),units.boxLux(lux),name)
                assertEquals(want.s("inputTemperature"),units.boxTemperature(a.s("c")),name)
                val attempt=units.readRoomValues(want.s("inputLight"),want.s("inputTemperature"),null)
                assertEquals(want.s("backLux").toInt(),attempt.lux,name)
                assertEquals(sheetNumber(want.s("backC")),attempt.temperatureC,name)
            }
        }
    }

    @Test
    fun openingAndSavingUsesTheLocalDayAndKeepsTheTimeOptional() {
        val page=blank()
        val f=page.open(now)
        assertEquals(LocalDate(2026,11,2),f.day)
        assertEquals("00:30",f.time)
        assertFalse(page.canSave(f,now.date,false))
        assertFalse(page.canSave(f.copy(day=LocalDate(1,1,1),humidity="1"),now.date,false))
        assertFalse(page.canSave(f.copy(day=LocalDate(2026,11,3),light="50"),now.date,false))
        assertFalse(page.canSave(f.copy(light="50"),now.date,true))
        val typed=f.copy(time="nonsense",temperature="-0.05",window=" West  ",notes="  A note ")
        val wrote=page.save(ctx,CollectionRole.Editor,typed,null,emptyList()).single() as RecordWrite.New
        assertEquals(JsonNull,wrote.record.data["time"]); assertEquals("-0.1",wrote.record.data.s("temperatureC"))
        assertEquals("West",wrote.record.data.s("window")); assertEquals("A note",wrote.record.data.s("notes"))
        assertEquals(room,wrote.record.data.s("placeId"))
        val afternoon=page.save(ctx,CollectionRole.Editor,typed.copy(time="2:35 PM"),null,emptyList()).single() as RecordWrite.New
        assertEquals("14:35:00",afternoon.record.data.s("time"))
    }

    @Test
    fun screenRejectsInvalidClockInsteadOfClearingTheExistingReading() {
        val places = RoomReadingsLoader.knownPlaces(listOf(record("places", """{"id":"$room","name":"Room"}""")), ctx)
        val id = "abcdef00-1234-4567-89ab-000000000102"
        val raw = record("placeReadings", """{"id":"$id","placeId":"$room","day":"2026-10-31","time":"12:30:00","lux":10}""")
        val page = RoomReadingsLoader.page(places,places.find(room)!!,listOf(raw),ctx,PlantFormUnits(),CollectionRole.Editor)
        val opened = page.open(now,page.rows.single())
        fun fields(time: String) = page.screenFields(ctx.copy(newId={id}),CollectionRole.Editor,opened.copy(time=time))
        val bad = opened.copy(time="25:00")
        assertFalse(bad.validTime())
        assertFailsWith<IllegalArgumentException>{fields("25:00")}
        assertFailsWith<IllegalArgumentException>{fields(" ")}
        assertEquals("12:30:00",raw.data.s("time"))
        assertEquals(JsonNull,fields("").getValue("time"))
        assertEquals("14:35:00",fields("14:35").s("time"))
        assertTrue(opened.copy(time=null).validTime())
    }

    @Test
    fun readersAndHelpersCannotCorrectAddOrRemoveAReading() {
        for(role in listOf(CollectionRole.Viewer,CollectionRole.Helper)) {
            assertFailsWith<IllegalArgumentException> { blank(false).open(now) }
            assertFailsWith<IllegalArgumentException> { blank().save(ctx,role,RoomMeterForm(now.date, light="0"),null,emptyList()) }
        }
    }

    @Test
    fun aMixedCaseReadingOfAMergedPlaceKeepsItsOriginalPlaceWhenCorrected() {
        val old="abcdef00-1234-4567-89ab-000000000102"
        val id="abcdef00-1234-4567-89ab-000000000101"
        val p=RoomReadingsLoader.knownPlaces(listOf(record("places","""{"id":"$room","Name":"Plant room"}"""),
            record("places","""{"id":"$old","DeletedAt":"2026-10-01T12:00:00Z","mergedIntoID":"$room"}""")),ctx)
        val r=record("placeReadings","""{"id":"$id","PlaceId":"${old.uppercase()}","Day":"2026-10-31","time":"13:15:12.1234567","lux":"3","Lux":"15","notes":" note ","extra":2}""")
        val page=RoomReadingsLoader.page(p,p.find(old)!!,listOf(r),ctx,PlantFormUnits(),CollectionRole.Editor)
        val row=page.rows.single()
        assertEquals("Plant room",page.placeName); assertEquals(15,row.values.lux)
        assertEquals(" note ",row.shownNotes); assertNull(row.detailWindow)
        val f=page.open(now,row); assertEquals("13:15",f.time)
        val edit=page.save(ctx,CollectionRole.Editor,f.copy(light="20"),row,listOf(r)).single() as RecordWrite.Edit
        val after=r.edit(edit.edits).data
        assertEquals("2",after.s("extra")); assertEquals(old.uppercase(),after.s("PlaceId"))
        assertEquals("13:15:00",after.s("time")); assertEquals("20",after.s("Lux"))
        assertFailsWith<IllegalArgumentException> { page.remove(ctx,CollectionRole.Editor,row,false,listOf(r)) }
        assertEquals(1,page.remove(ctx,CollectionRole.Editor,row,true,listOf(r)).size)
    }

    @Test
    fun formNumbersRespectTheExactBoundaryAndKeepValidationSeparateFromTheSaveButton() {
        val units=PlantFormUnits()
        assertEquals(0,units.readRoomValues(".49999999999999999999",null,null).lux)
        assertEquals(1,units.readRoomValues(".50000000000000000001",null,null).lux)
        assertNull(units.readRoomValues("-1",null,null).lux)
        assertNull(units.readRoomValues("1,5",null,null).lux)
        assertEquals(1000,units.readRoomValues(null,null,"1e9").humidity)
        assertEquals(-1,units.readRoomValues(null,null,"-.5").humidity)
        assertEquals("60",units.readRoomValues(null,"60.0499999999999999999",null).temperatureC)
        assertEquals("60.1",units.readRoomValues(null,"60.05",null).temperatureC)
        val f=RoomMeterForm(now.date,light="200001")
        assertTrue(blank().canSave(f,now.date,false))
        assertFailsWith<IllegalArgumentException> { blank().save(ctx,CollectionRole.Editor,f,null,emptyList()) }
    }
    private fun clockCases(): List<JsonObject> {
        val cases = wireJson.parseToJsonElement(goldenVectors("room-readings-clock-review"))
            .jsonObject.getValue("cases").jsonArray
        assertEquals(95,cases.size)
        return cases.map { it.jsonObject }
    }

    @Test
    fun historicalReadingsUseTheWebJsonTimeOnlyConverter() {
        val places = RoomReadingsLoader.knownPlaces(listOf(record("places", """{"id":"$room","name":"Room"}""")), ctx)
        val target = places.find(room)!!
        val id = "abcdef00-1234-4567-89ab-000000000102"
        val otherId = "abcdef00-1234-4567-89ab-000000000103"
        val other = record("placeReadings", """{"id":"$otherId","placeId":"$room","day":"2026-10-30","time":"09:00:00","lux":10}""")
        for (case in clockCases()) {
            val typed = case.getValue("input").jsonObject.getValue("time")
            val want = case.getValue("expected").jsonObject
            val label = "${case.s("name")}: $typed"
            val raw = record("placeReadings", buildJsonObject {
                put("id",id); put("placeId",room); put("day","2026-10-31"); put("time",typed); put("lux",1)
            }.toString())
            // One readable historical clock must not hide another row.
            if (want.getValue("accepted").jsonPrimitive.boolean) {
                val page = RoomReadingsLoader.page(places,target,listOf(other,raw),ctx,PlantFormUnits(),CollectionRole.Editor)
                assertEquals(listOf(id,otherId),page.rows.map { it.id },label)
                val wantedTime = want.getValue("wire").jsonPrimitive.contentOrNull?.let(LocalTime::parse)
                assertEquals(wantedTime,page.rows.first().time,label)
                assertEquals(LocalTime(9,0),page.rows.last().time,label)
                // Clock edits continue to use the existing write rules.
                val row = page.rows.first()
                val saved = page.save(ctx,CollectionRole.Editor,page.open(now,row).copy(light="3"),row,listOf(other,raw))
                    .single() as RecordWrite.Edit
                assertEquals("3",raw.edit(saved.edits).data.s("lux"),label)
            } else {
                assertFailsWith<IllegalArgumentException>(label) {
                    RoomReadingsLoader.page(places,target,listOf(other,raw),ctx,PlantFormUnits(),CollectionRole.Editor)
                }
            }
        }
    }

    @Test
    fun typedClocksUseTheInvariantTimeOnlyParser() {
        for (case in clockCases()) {
            val typed = case.getValue("input").jsonObject.getValue("time")
            val want = case.getValue("expected").jsonObject.getValue("form")
            val form = RoomMeterForm(now.date,time=typed.jsonPrimitive.contentOrNull,light="0")
            val saved = blank().save(ctx,CollectionRole.Editor,form,null,emptyList()).single() as RecordWrite.New
            assertEquals(want,saved.record.data["time"],"${case.s("name")}: $typed")
        }
    }
}
