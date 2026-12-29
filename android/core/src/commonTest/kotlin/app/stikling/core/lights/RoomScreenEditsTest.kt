package app.stikling.core.lights

import app.stikling.core.edits.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class RoomScreenEditsTest {
    private val space=RecordSpace(RecordOwner.Collection,"rooms-test")
    private fun id(n:Int)="a2000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private val ctx=WriteContext(space,Instant.parse("2026-12-29T10:00:00Z"),TimeZone.UTC,id(99)){id(77)}
    private fun row(kind:String,n:Int,vararg fields:Pair<String,JsonElement>)=RawRecord.read(space,kind,
        JsonObject(mapOf("id" to JsonPrimitive(id(n)),*fields)).toString())
    private fun lamp(name:String,notes:String,extension:String)=row("growLights",4,"name" to JsonPrimitive(name),"notes" to JsonPrimitive(notes),
        "extension" to JsonPrimitive(extension))
    private fun save(opened:RawRecord?,latest:RawRecord?,typed:JsonObject,touched:Set<String>,answers:EditAnswers=EditAnswers()) =
        RoomScreenEdits.save(id(4),"growLights",opened,latest,typed,touched,answers,ctx){fields,raw->
            GrowLampWrites(ctx,CollectionRole.Editor).save(id(4),fields,listOfNotNull(raw),LitCollection())
        }
    @Test fun aHiddenSyncDeletionNeedsPermissionBeforeSavingOrReplayingEitherRoomForm() {
        for (kind in listOf("growLights", "placeReadings")) {
            val names = if (kind == "growLights") RoomScreenEdits.lamp else RoomScreenEdits.reading
            val opened = row(kind,4,"name" to JsonPrimitive("Lamp"),"placeId" to JsonPrimitive(id(1)),
                "day" to JsonPrimitive("2026-12-29"), "lux" to JsonPrimitive(88))
            val typed = JsonObject(RoomScreenEdits.fields(opened.data, names) + ("notes" to JsonPrimitive("Mine")))
            fun make(original: RawRecord?, latest: RawRecord?, answers: EditAnswers) =
                RoomScreenEdits.save(id(4), kind, original, latest, typed, setOf("notes"), answers, ctx) { f, base ->
                    if (kind == "growLights") GrowLampWrites(ctx, CollectionRole.Editor).save(id(4), f, listOfNotNull(base), LitCollection())
                    else PlaceMeterWrites(ctx, CollectionRole.Editor).save(id(4), f, listOfNotNull(base))
                }
            val first = (make(null, null, EditAnswers()).single() as RecordWrite.New).record
            val latest = RawRecord.read(space, kind, JsonObject(first.data + mapOf(
                "updatedAt" to JsonPrimitive("2026-12-29T10:00:02Z"),
                "deletedAt" to JsonPrimitive("2026-12-29T10:00:02Z"), "DeletedAt" to JsonNull,
                "future" to JsonPrimitive("keep"))).toString())
            assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst>(kind) { make(opened, latest, EditAnswers()) }.question)
            assertFailsWith<IllegalArgumentException>(kind) { make(null, latest, EditAnswers()) }
            val restored = (make(opened, latest, EditAnswers(bringBack=true)).single() as RecordWrite.New).record
            assertFalse(restored.data.isDeletedToOne())
            assertFalse(restored.isDeleted())
            assertEquals(JsonPrimitive("keep"), restored.data.webField("future"))
            assertTrue(Instant.parse(restored.data.getValue("updatedAt").jsonPrimitive.content) > Instant.parse("2026-12-29T10:00:02Z"))
        }
    }

    @Test fun changingNotesKeepsANewerNameAndAnUnknownField() {
        val old=lamp("Desk","Old note","A");val newer=lamp("Remote","Old note","B")
        val typed=JsonObject(RoomScreenEdits.fields(old.data,RoomScreenEdits.lamp)+("notes" to JsonPrimitive("New note")))
        val edit=save(old,newer,typed,setOf("notes")).single() as RecordWrite.Edit
        val stored=newer.editToSave(edit.edits)
        assertEquals(JsonPrimitive("Remote"),stored.data["name"])
        assertEquals(JsonPrimitive("New note"),stored.data["notes"])
        assertEquals(JsonPrimitive("B"),stored.data["extension"])
    }
    @Test fun aConflictAsksBeforeChangingAnythingAndUsesTheChosenValue() {
        val old=lamp("Desk","First","X");val newer=lamp("Desk","Second","Y")
        val typed=JsonObject(RoomScreenEdits.fields(old.data,RoomScreenEdits.lamp)+("notes" to JsonPrimitive("Third")))
        val question=assertFailsWith<AskFirst>{save(old,newer,typed,setOf("notes"))}.question as EditQuestion.Newer
        val c=question.conflicts.single();assertEquals("notes",c.unit.name)
        assertTrue(save(old,newer,typed,setOf("notes"),EditAnswers().pick(c,EditChoice.Newer)).isEmpty())
        val edit=save(old,newer,typed,setOf("notes"),EditAnswers().pick(c,EditChoice.Mine)).single() as RecordWrite.Edit
        assertEquals(JsonPrimitive("Third"),newer.editToSave(edit.edits).data["notes"])
    }
    @Test fun aDeletedLampDoesNotComeBackWithoutAnAnswer() {
        val old=lamp("Desk","Original","Keep")
        val values=RoomScreenEdits.fields(old.data,RoomScreenEdits.lamp)
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst>{save(old,null,values,emptySet())}.question)
        val new=save(old,null,values,emptySet(),EditAnswers(bringBack=true)).single() as RecordWrite.New
        assertEquals(JsonPrimitive("Keep"),new.record.data["extension"])
    }
    @Test fun aNewFormRetriesOnlyItsOwnUnchangedRecord() {
        val typed=RoomScreenEdits.fields(lamp("Desk","One","X").data,RoomScreenEdits.lamp)
        val made=save(null,null,typed,emptySet()).single() as RecordWrite.New
        assertTrue(save(null,made.record,typed,emptySet()).isEmpty())
        assertFailsWith<IllegalArgumentException>{save(null,lamp("Newer","One","X"),typed,emptySet())}
    }
    @Test fun aSpotShowsItsDirectLightsThenItsRoomsButNotTheOtherSpots() {
        fun place(n:Int,name:String,parent:Int?)=row("places",n,"name" to JsonPrimitive(name),"roomId" to JsonPrimitive(parent?.let(::id)))
        fun at(n:Int,place:Int)=row("growLights",n,"name" to JsonPrimitive("Lamp"),"placeId" to JsonPrimitive(id(place)))
        val p=RoomScreenEdits.places(listOf(place(1,"Room",null),place(2,"Shelf",1),place(3,"Desk",1)),ctx)
        val lamps=listOf(at(8,3),at(7,1),at(9,2))
        assertEquals(listOf(id(9) to false,id(7) to true),RoomScreenEdits.lamps(id(2),p,lamps,ctx.zone).map{it.raw.key.id to it.inherited})
        assertEquals(listOf(id(7)),RoomScreenEdits.lamps(id(1),p,lamps,ctx.zone).map{it.raw.key.id})
    }
    @Test fun eachSideClearingWhatTheOtherKeptAsksInsteadOfFailing() {
        fun reading(vararg values:Pair<String,Int>)=row("placeReadings",5,"placeId" to JsonPrimitive(id(1)),
            "day" to JsonPrimitive("2026-12-29"),*values.map { it.first to JsonPrimitive(it.second) }.toTypedArray())
        val opened=reading("lux" to 100,"temperatureC" to 20)
        // The other phone cleared the temperature, and this one clears the light
        val newer=reading("lux" to 100)
        val typed=JsonObject(RoomScreenEdits.fields(opened.data,RoomScreenEdits.reading)+("lux" to JsonNull))
        val question=assertFailsWith<AskFirst> {
            RoomScreenEdits.save(id(5),"placeReadings",opened,newer,typed,setOf("lux"),EditAnswers(),ctx){_,_->
                error("Nothing may be written before the answer")
            }
        }.question as EditQuestion.Newer
        assertEquals(listOf<Any>(RoomReadingProblem.NeedsValue),question.reasons)
    }
    @Test fun aLampWhosePlaceIsWrittenInCapitalsIsStillShownThere() {
        val places=RoomScreenEdits.places(listOf(row("places",1,"name" to JsonPrimitive("Room"))),ctx)
        val lamp=row("growLights",4,"name" to JsonPrimitive("Lamp"),"placeId" to JsonPrimitive(id(1).uppercase()))
        assertEquals(listOf(id(4)),RoomScreenEdits.lamps(id(1),places,listOf(lamp),ctx.zone).map{it.raw.key.id})
    }
    @Test fun aStoredValueIsWrittenTheWayItsBoxHasIt() {
        val fahrenheit=PlantFormUnits(inches=false,fahrenheit=true)
        assertEquals("69.8",fahrenheit.boxText("temperatureC","21"))
        assertEquals("21.5",PlantFormUnits().boxText("temperatureC","21.5"))
        assertEquals("09:30",PlantFormUnits().boxText("time","09:30:00"))
        assertEquals("890",PlantFormUnits().boxText("lux","890"))
    }

    @Test fun changingJustANoteDoesNotRoundOrTrimWhatArrivedFromAnotherDevice() {
        val role = CollectionRole.Editor
        fun reading(temp: String, window: String) = row("placeReadings", 4,
            "placeId" to JsonPrimitive(id(1)), "day" to JsonPrimitive("2026-12-29"),
            "temperatureC" to Json.parseToJsonElement(temp), "window" to JsonPrimitive(window))
        val opened = reading("20", "West")
        val latest = reading("18.375", "  East  ")
        val typed = JsonObject(RoomScreenEdits.fields(opened.data, RoomScreenEdits.reading) + ("notes" to JsonPrimitive("Mine")))
        val edit = RoomScreenEdits.save(id(4), "placeReadings", opened, latest, typed, setOf("notes"), EditAnswers(), ctx) { f, base ->
            PlaceMeterWrites(ctx, role).save(id(4), f, listOfNotNull(base))
        }.single() as RecordWrite.Edit
        val saved = latest.editToSave(edit.edits).data
        assertEquals(JsonPrimitive("Mine"), saved.webField("notes"))
        assertEquals(latest.data.webField("temperatureC"), saved.webField("temperatureC"))
        assertEquals(latest.data.webField("window"), saved.webField("window"))
        val oldLamp = lamp("Lamp", "first", "keep")
        val newLamp = lamp("  New name  ", "first", "new extension")
        val fields = JsonObject(RoomScreenEdits.fields(oldLamp.data, RoomScreenEdits.lamp) + ("notes" to JsonPrimitive("Mine")))
        val savedLamp = newLamp.editToSave((save(oldLamp, newLamp, fields, setOf("notes")).single() as RecordWrite.Edit).edits)
        assertEquals(newLamp.data.webField("name"), savedLamp.data.webField("name"))
        assertEquals(JsonPrimitive("Mine"), savedLamp.data.webField("notes"))
    }
}
