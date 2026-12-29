package app.stikling.core.lights

import app.stikling.core.edits.*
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
}
