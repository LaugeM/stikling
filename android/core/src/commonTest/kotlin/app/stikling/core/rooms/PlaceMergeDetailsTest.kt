package app.stikling.core.rooms

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlaceMergeDetailsTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "ac000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(n: Int, name: String, extra: String = "") = RawRecord.read(space, "places",
        """{"id":"${id(n)}","name":"$name"$extra}""")
    private fun merge(from: String, into: String, spots: Boolean = true): JsonObject {
        val parent = if (spots) ""","roomId":"${id(1)}"""" else ""
        val source = row(2, "West", parent + "," + from)
        val target = row(3, "East", parent + "," + into)
        val ctx = WriteContext(space, Instant.parse("2026-03-16T12:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
        val changed = PlaceWrites(listOf(row(1, "Room"),source,target), CollectionRole.Editor, ctx).rename(id(2), "East")
        assertEquals(JsonPrimitive(id(3)), changed.single { it.key == source.key }.data.webField("mergedIntoId"))
        return (changed.singleOrNull { it.key == target.key } ?: target).data
    }

    @Test fun anExistingBedOrMiddlePositionIsNotAnUnarrangedSpot() {
        for ((key, name) in listOf("kind" to "RaisedBed", "wall" to "Middle", "kind" to "FutureFurniture", "wall" to "FutureWall")) {
            val result = merge(""""map":{"width":2.5,"extra":{"keep":true}}""",
                """"map":{"$key":"$name"}""").webField("map")!!.jsonObject
            assertEquals(JsonPrimitive(name), result.webField(key))
            assertNull(result.webField("width"))
            assertEquals(JsonPrimitive(true), result.getValue("extra").jsonObject["keep"])
        }
    }

    @Test fun mapAliasesUseTheirLastValueAndTheWholeOriginalHomePosition() {
        val result = merge(""""map":{"width":2.5,"HomeRow":2,"homeColumn":2,"HomeTurn":2,"paint":[1]}""",
            """"Map":{"width":null,"Width":4.5,"HomeRow":0,"homeRow":1,"HomeColumn":3,"homeTurn":1,"fixture":8}""", spots=false)
            .webField("map")!!.jsonObject
        assertEquals(JsonPrimitive(4.5),result.webField("width"))
        for ((k,v) in mapOf("homeRow" to 1,"homeColumn" to 3,"homeTurn" to 1,"fixture" to 8))
            assertEquals(JsonPrimitive(v),result.webField(k))
        assertEquals(JsonArray(listOf(JsonPrimitive(1))),result["paint"])
    }

    @Test fun theSurvivingWindowsAndLightAnswersCanBeFromANewerVersion() {
        val result = merge(""""windows":["North"],"sunHours":"OverFour","notes":"desk"""",
            """"Windows":["FutureWindow"],"FromWindow":"FutureDistance"""")
        assertEquals(JsonArray(listOf(JsonPrimitive("FutureWindow"))),result.webField("windows"))
        assertEquals(JsonPrimitive("FutureDistance"),result.webField("fromWindow"))
        assertNull(result.webField("sunHours"))
    }

    @Test fun takingAnAbsentWindowListOrLightGroupKeepsTheWholeSource() {
        val result = merge(""""Windows":["North","FutureWindow"],"SunHours":"OverFour","FromWindow":"FutureDistance"""",
            """"windows":[],"sunHours":null""")
        assertEquals(JsonArray(listOf(JsonPrimitive("North"),JsonPrimitive("FutureWindow"))),result.webField("windows"))
        assertEquals(JsonPrimitive("OverFour"),result.webField("sunHours"))
        assertEquals(JsonPrimitive("FutureDistance"),result.webField("fromWindow"))
    }
}
