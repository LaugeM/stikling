package app.stikling.core.rooms

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.*
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class RoomArrangeUnknownTest {
    private val space = MainSpaces.collection
    private val room = "ac400000-0000-4000-8000-000000000001"
    private val spot = "ac400000-0000-4000-8000-000000000002"
    private val ctx = WriteContext(space,Instant.parse("2026-06-20T12:00:00Z"),TimeZone.UTC,null){error("no new rows")}
    private fun raw(id:String,map:String,parent:String="") =
        RawRecord.read(space,"places","""{"id":"$id","name":"Trial $id",$parent"Map":$map,"future":19}""")
    private val rows = listOf(raw(room,"""{"width":4,"depth":3}"""),
        raw(spot,"""{"Kind":"FutureFurniture","Wall":"FutureWall","fixture":{"n":3}}""","\"roomId\":\"$room\","))
        .associateBy { it.key.id }
    private fun info(id:String,r:String?) = MapPlace(id,id,false,r,false,rows.getValue(id).data.webField("map")!!.jsonObject)
    private val book = MapBook(listOf(info(room,null)),listOf(info(spot,room)),emptyList(),emptyMap())
    private val form get() = MapForm.room(book,book.rooms.single())
    private fun saved(form:MapForm,id:String):RawRecord =
        RoomMapSave.changes(book,rows,form,ctx).singleOrNull { it.key.id==id } ?: rows.getValue(id)

    @Test fun editingOnlyTheRoomWidthDoesNotWriteTheSpotAtAll() {
        val edit = form.replace(room,mapOf("width" to JsonPrimitive(8.0)))
        val writes = RoomMapSave.changes(book,rows,edit,ctx)
        assertEquals(listOf(room),writes.map { it.key.id })
        assertEquals(JsonPrimitive(8.0),writes.single().data.webField("map")!!.jsonObject.webField("width"))
        assertEquals(rows.getValue(spot).json,saved(edit,spot).json)
    }

    @Test fun aDifferentFieldOnThisSpotKeepsBothRawChoicesAndExtensions() {
        val map=saved(form.replace(spot,mapOf("x" to JsonPrimitive(.37))),spot).data.webField("map")!!.jsonObject
        assertEquals(JsonPrimitive(.37),map.webField("x"))
        assertEquals(JsonPrimitive("FutureFurniture"),map["Kind"])
        assertEquals(JsonPrimitive("FutureWall"),map["Wall"])
        assertEquals(JsonPrimitive(3),map["fixture"]!!.jsonObject["n"])
        assertNull(map["width"]) // a guessed size was not an edit
    }

    @Test fun movingOneAxisAgainstANewerWallOffersTwoCompletePlacementsNotAHybrid() {
        val parent="\"roomId\":\"$room\","
        val first=raw(spot,"""{"Kind":"FutureFurniture","Wall":"FutureWall","x":0.2,"y":0.3,"tag":"keep"}""",parent)
        val localBook=MapBook(book.rooms,
            listOf(MapPlace(spot,spot,false,room,false,first.data.webField("map")!!.jsonObject)),emptyList(),emptyMap())
        val local=MapForm.room(localBook,localBook.rooms.single()).replace(spot,mapOf("x" to JsonPrimitive(.37)))
        val remote=raw(spot,"""{"Kind":"FutureFurniture","Wall":"Right","x":1.0,"y":0.8,"tag":"new"}""",parent)
        fun save(answers:EditAnswers)=RoomMapSave.changes(localBook,rows+(spot to remote),local,ctx,mapOf(spot to answers))
        val question=assertFailsWith<MapQuestion>{save(EditAnswers())}
        assertEquals(spot,question.id)
        val conflict=(question.question as EditQuestion.Newer).conflicts.single()
        fun position(wall:String,x:Double,y:Double)=buildJsonObject { put("wall",wall);put("x",x);put("y",y) }
        assertEquals(position("FutureWall",.37,.3),conflict.mine)
        // Read as the other device wrote it. JavaScript writes 1.0 as 1, and a number is compared by its text.
        val stored=remote.data.webField("map")!!.jsonObject
        assertEquals(buildJsonObject { for(field in listOf("wall","x","y")) put(field,stored.webField(field)!!) },conflict.newer)
        assertTrue(save(EditAnswers().pick(conflict,EditChoice.Newer)).isEmpty())
        val result=save(EditAnswers().pick(conflict,EditChoice.Mine)).single().data.webField("map")!!.jsonObject
        for ((key,value) in conflict.mine) assertEquals(value,result.webField(key))
        assertEquals(JsonPrimitive("new"),result["tag"])
        assertEquals(JsonPrimitive("FutureFurniture"),result["Kind"])
    }

    @Test fun reopeningALegacyDraftRepairsOnlyTheUntouchedGuesses() {
        val present=form
        val guessed=JsonObject(present.drawn.getValue(spot)+mapOf("kind" to JsonPrimitive("Table"),"wall" to JsonPrimitive("Back")))
        val old=present.copy(drawn=present.drawn+(spot to guessed),
            draft=present.draft+(spot to JsonObject(guessed+("wall" to JsonPrimitive("Front")))))
        val restored=old.withBook(book)
        val copy=restored.draft.getValue(spot)
        assertEquals(JsonPrimitive("FutureFurniture"),copy["kind"])
        assertEquals(JsonPrimitive("Front"),copy["wall"])
        val map=saved(restored,spot).data.webField("map")!!.jsonObject
        assertEquals(JsonPrimitive("FutureFurniture"),map["Kind"])
        assertEquals(JsonPrimitive("Front"),map.webField("wall"))
    }

    @Test fun explicitlyChoosingTheDisplayedGuessReplacesOnlyThatChoice() {
        val drawn=book.scene(book.rooms.single()).spots.single()
        for ((field,name,other,otherName) in listOf(
            listOf("kind",drawn.kind.name,"wall","FutureWall"),listOf("wall",drawn.side.name,"kind","FutureFurniture"))) {
            val map=saved(form.replace(spot,mapOf(field to JsonPrimitive(name))),spot).data.webField("map")!!.jsonObject
            assertEquals(JsonPrimitive(name),map.webField(field))
            assertEquals(JsonPrimitive(otherName),map.webField(other))
            assertEquals(JsonPrimitive(3),map["fixture"]!!.jsonObject["n"])
        }
    }
}
