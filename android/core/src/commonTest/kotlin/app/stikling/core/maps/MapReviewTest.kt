package app.stikling.core.maps

import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class MapReviewTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private val room = """{"width":4,"depth":3,"height":2.4}"""

    @Test fun emptyHangerOnTheWallCanReceiveAMoveWithoutMakingBareWallATarget() {
        val scene = MapGeometry.draw(obj(room), listOf(
            SpotInput("desk", "Desk", 1, obj("""{"wall":"Back","kind":"Table","x":0,"width":1,"depth":0.5}""")),
            SpotInput("hook", "Hook", 0, obj("""{"wall":"Back","kind":"Hanging","x":1,"width":1,"depth":0.5,"raised":1.5}"""))))
        val plant = RoomMapItem("fern", "Fern", "desk", false, "Plant")
        val focus = MapFocus(view = MapView.Wall).pick("desk", "fern", MapSide.Back).startMove()
        val tiles = roomTiles(scene, "room", listOf(plant), "Elsewhere", focus, MapPaint.Plants, null, emptyMap(), emptyMap())
        val view = projectMap(tiles, scene.w, scene.d, scene.h, focus.view, focus.turn, 400f, 300f)
        val x = 339.5f // centre of the hanging spot, given the 93 px/m wall projection
        val y = 122.1f
        assertTrue(tiles.single { it.id == "hook" }.dots.isEmpty())
        assertTrue(view.faces.any { it.id == "hook" && it.target })
        assertEquals("hook", view.pick(x, y), "middle of the empty dish")
        assertEquals("hook", view.pick(x + 6, y + 6), "its touch area is two-dimensional like the web's")
        assertNull(view.pick(x - 50, y))
        assertNull(view.pick(x, y - 40), "cords must not make the empty wall below the ceiling a destination")
        assertNull(view.pick(180f, 250f), "bare floor/wall must stay inert")
        val occupied = roomTiles(scene,"room",listOf(plant,plant.copy(id="ivy",at="hook")),"Elsewhere",
            focus,MapPaint.Plants,null,emptyMap(),emptyMap())
        val filled = projectMap(occupied,scene.w,scene.d,scene.h,focus.view,focus.turn,400f,300f)
        assertTrue(filled.faces.any { it.id=="ivy" && it.dot && it.target })
        assertEquals("ivy",filled.pick(x,y - 9.3f)) // plant on a hanging spot, 10 cm above the dish

    }

    private fun thickShelf() = MapGeometry.draw(obj(room), listOf(SpotInput("s", "Shelf", 0,
        obj("""{"wall":"Back","kind":"WallShelf","x":0.499,"height":1.5,"raised":0.7}""")))).spots.single()

    @Test fun heightChoicesDescribeTheirRealHeightsEvenWhenTheyWouldClampToTheSameValue() {
        val spot = thickShelf()
        val shares = listOf(.35, .55, .75)
        assertEquals(.7, spot.z, 1e-9)
        assertEquals(listOf(.84, 1.32, 1.8), shares.map { MapPresets.heightAt(2.4, it) })
        val selected = shares.filter { MapPresets.heightSelected(2.4, spot.z, it) }
        assertTrue(selected.isEmpty(), "a 70 cm shelf is at none of these heights; selected: ${selected}")
        for (share in shares) assertEquals(.7, MapPresets.raised(2.4, spot.h, MapPresets.heightAt(2.4, share)), 1e-9)
        assertEquals(listOf(.55), shares.filter { MapPresets.heightSelected(2.4, 1.324, it) })
    }

    @Test fun alongTheWallTreatsAnImportedShareNearTheCentreLikeTheWeb() {
        val choices = listOf(0.0, .5, 1.0)
        val along = MapGeometry.along(thickShelf())
        assertEquals(listOf(.5), choices.filter { MapPresets.alongSelected(along, it) })
        assertFalse(MapPresets.alongSelected(.49, .5), "a visibly different position must stay custom")
    }

    private fun guessed(name: String) =
        MapGeometry.draw(obj(room), listOf(SpotInput("s", name, 0, obj("{}")))).spots.single().kind

    @Test fun danishNearbyWordEndsAfterTheLetterAa() {
        assertEquals(Furniture.Table, MapNames.guess("Bord på hylden"), "not just the drawing’s Table fallback")
        assertEquals(Furniture.Table, guessed("Bord på hylden"))
    }

    @Test fun aDanishCompoundOnTheWallCanContainOe() {
        assertEquals(Furniture.WallShelf, MapNames.guess("Hyldehjørnet på væggen"))
        assertEquals(Furniture.WallShelf, guessed("Hyldehjørnet på væggen"))
    }

    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val space = MainSpaces.collection
    private fun row(kind: String, n: Int, values: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$values}""")
    private class Records(vararg rows: RawRecord) : RecordStore by TodayStore(JsonObject(emptyMap())) {
        private val data = rows.associateBy { it.key }.toMutableMap()
        override suspend fun find(key: RecordKey) = data[key]
        override suspend fun list(space: RecordSpace, kind: String) = data.values.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun saveLocal(records: List<RawRecord>) { records.forEach { data[it.key] = it } }
    }

    @Test fun aRepeatedCheckFromAChangingMapDoesNotAddAnotherPestTreatment() = runTest {
        val day = LocalDate.parse("2026-03-16")
        var n = 100
        val ctx = WriteContext(space, Instant.parse("2026-03-16T12:00:00Z"), TimeZone.UTC, null) { id(++n) }
        val records = Records(row("places", 1, """"name":"Hall" """),
            row("places", 2, """"roomId":"${id(1)}","name":"Shelf" """),
            row("plants", 3, """"placeId":"${id(2)}","nickname":"Fern" """),
            row("plants", 4, """"placeId":"${id(2)}","nickname":"Palm" """),
            row("pestCases", 5, """"scope":"PickedPlants","plantIds":["${id(3)}"],"foundOnPlantIds":["${id(3)}"],"startedOn":"2026-03-10" """))
        suspend fun roomBook() = RoomMapReader(records,space,ctx.zone).load("en")
        suspend fun paint(book: MapBook) = MapColourReader(records,ctx).load(book,id(1),day)
        suspend fun check() = checkMapNeighbour(records,ctx,CollectionRole.Editor,"en",id(1),id(4))
        val before = roomBook()
        assertEquals(MapPest.ToCheck, paint(before).pests[id(4)]?.mark)
        assertFailsWith<IllegalArgumentException> {
            checkMapNeighbour(records,ctx,CollectionRole.Viewer,"en",id(1),id(4))
        }
        assertTrue(checkMapNeighbour(records,ctx,CollectionRole.Editor,"en",id(77),id(4)).isEmpty(),
            "the check button cannot write into a room the plant is no longer in")
        val first = check().single() as RecordWrite.New
        records.saveLocal(listOf(first.record))
        assertEquals(before, roomBook(), "a new treatment does not change the furniture/subjects")
        assertEquals(MapPest.Checked, paint(before).pests[id(4)]?.mark)
        assertTrue(check().isEmpty(), "do not append a second treatment from a control painted before the first")
        assertEquals(1,records.list(space,"pestTreatments").size)
    }

    @Test fun aNewReadForTheStillOpenLightMapUsesTheLatestSyncedMeasurements() = runTest {
        val day = LocalDate.parse("2026-03-16")
        val ctx = WriteContext(space, Instant.parse("2026-03-16T12:00:00Z"), TimeZone.UTC, null) { id(100) }
        val records = Records(row("places",1,""""name":"Hall" """),
            row("places",2,""""roomId":"${id(1)}","name":"Shelf" """))
        suspend fun request(revision: Long): MapColourRead {
            val book = RoomMapReader(records,space,ctx.zone).load("en")
            return MapColourRead.forRoom(MapPaint.Light,book,id(1),day,revision,attempt=0)!!
        }
        // Same screen/retry/day/mode. As in Compose, don't relaunch an equal request.
        val first = request(12)
        val reader = MapColourReader(records,ctx)
        val oldColour = first.load(reader)
        assertNull(oldColour.light[id(2)]?.lux)
        records.saveLocal(listOf(row("placeReadings",8,""""placeId":"${id(2)}","day":"2026-03-16","lux":1200""")))
        val next = request(13)
        assertEquals(first.book,next.book,"a reading changes neither furniture nor occupants")
        val now = if (next == first) oldColour else next.load(reader)
        assertEquals(1200,now.light[id(2)]?.lux,"the open map must update before another colour is picked")
        val scene = next.book.scene(next.book.rooms.single())
        val tiles = roomTiles(scene,id(1),next.book.items,"Elsewhere",MapFocus(),MapPaint.Light,now,emptyMap(),emptyMap())
        assertTrue(projectMap(tiles,scene.w,scene.d,scene.h,MapView.Flat,0,400f,300f).faces.any {
            it.id == id(2) && it.paint == MapPaint.Light && it.light == 0
        })
        assertNull(MapColourRead.forRoom(MapPaint.Plants,next.book,id(1),day,13L,0))
    }
}
