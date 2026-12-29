package app.stikling.core.maps

import app.stikling.core.rooms.*
import kotlin.test.*
import kotlinx.serialization.json.*

/** Examples from RoomMap.Layout / .Names / .Plants, RoomMap.Actions and HomeMapView.Fewer. */
class MapDisplayTest {
    private fun scene(name: String, kind: String = "", count: Int = 0): RoomGeometry {
        val fields = if (kind.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(kind).jsonObject
        return MapGeometry.draw(JsonObject(emptyMap()), listOf(SpotInput("spot", name, count, fields)))
    }

    @Test fun moveShowsAllTargetsThenFollowsTheSubjectAndUndo() {
        val old = MapFocus().pick("old", "Fern", MapSide.Left)
        assertTrue(old.zoomed)
        val moving = old.startMove()
        assertFalse(moving.zoomed, "the other spots must be tappable")
        assertEquals("Fern", moving.whole().moving)
        val there = moving.follow("new", "Fern", MapSide.Right)
        assertNull(there.moving)
        assertTrue(there.zoomed)
        assertEquals("new", there.spot)
        assertEquals("Fern", there.subject)
        val back = there.follow("old", "Fern", MapSide.Left)
        assertEquals("old", back.spot)
        assertTrue(back.zoomed)
        assertNull(there.follow(null, "Fern", null).subject)
    }

    @Test fun pickingAcrossWallsFacesTheSpotAndAnIslandNeverShowsAnEmptyWall() {
        val wall = MapFocus().look(MapView.Wall, null)
        val left = wall.pick("shelf", "Fern", MapSide.Left)
        assertEquals(1, left.turn)
        assertTrue(left.zoomed)
        assertFalse(left.rotate().zoomed)
        assertEquals(MapView.Angled, left.pick("floor", null, MapSide.Middle).view)
        assertEquals(3, left.follow("new", "Fern", MapSide.Right).turn)
    }

    @Test fun tinyDanishAndEnglishCluesChooseFurnitureAndLeaveArrangedSpotsAlone() {
        assertEquals(Furniture.Table, scene("Skrivebordet ved vinduet").spots.single().kind)
        assertEquals(Furniture.WallShelf, scene("Shelf on the wall").spots.single().kind)
        val shelf = scene("Windowsill", """{"kind":"Floor","wall":"Right","y":0.2}""").spots.single()
        assertEquals(Furniture.Floor, shelf.kind)
        assertEquals(MapSide.Right, shelf.side)
        assertEquals(.2, shelf.sy)
        assertFalse(shelf.guessed)
    }

    @Test fun hangingPlantsMakeOneRowStartingAtTheLeftWhenFacingTheWall() {
        val spot = scene("Hook", """{"kind":"Hanging","wall":"Left","y":0.4,"width":1.5}""", 6).spots.single()
        val dots = spot.stands(6)
        assertEquals(1, dots.map { it.x }.distinct().size)
        assertTrue(dots.zipWithNext().all { (a,b) -> a.y > b.y })
        assertEquals(spot.z, dots.first().z)
    }

    @Test fun shelvesShareRemaindersOnHigherLevelsAndFlatCountsTheOnesBelow() {
        val spot = scene("Shelf", """{"kind":"StandingShelf","levels":3,"width":1.5}""", 8).spots.single()
        val dots = spot.stands(8)
        assertEquals(listOf(3,3,2), dots.groupBy { it.level }.values.map { it.size })
        assertEquals(listOf(2,1,0), dots.map { it.level }.distinct())
        assertEquals(3, dots.count { it.level == 2 })
    }

    @Test fun loosePlantsGoOnFreeFloorButMayStandUnderAWallShelf() {
        val table = scene("Desk", """{"kind":"Table","wall":"Middle","x":0.5,"y":0.5,"width":1.3,"depth":0.8}""")
        val box = table.spots.single().box
        val onFloor = table.floorStand(5)!!
        assertEquals(5, onFloor.points.size)
        assertTrue(onFloor.points.none { it.x in box.x-.099..box.x+box.width+.099 && it.y in box.y-.099..box.y+box.depth+.099 })
        val shelf = scene("Shelf", """{"kind":"WallShelf","wall":"Middle","x":0.5,"y":0.5}""")
        assertEquals(shelf.w / 2, shelf.floorStand(1)!!.points.single().x)
        assertNull(table.floorStand(0))
    }

    @Test fun homeSpreadsItsFiveOverTheTwelveAndIncludesTheRequestedPlant() {
        assertEquals(listOf(0,3,6,8,11), homePicks(12, null))
        assertEquals(listOf(0,3,6,9,11), homePicks(12,9))
        assertEquals(listOf(0,3,6,8,11), homePicks(16,14))
    }

    @Test fun changingTheViewAndTappingTheProjectedDestinationGetsItsRealSpotId() {
        val scene=MapGeometry.draw(Json.parseToJsonElement("""{"width":4,"depth":3}""").jsonObject,listOf(
            SpotInput("old","Old",1,Json.parseToJsonElement("""{"wall":"Back","kind":"Floor","x":0,"width":1,"depth":1}""").jsonObject),
            SpotInput("new","New",0,Json.parseToJsonElement("""{"wall":"Back","kind":"Floor","x":1,"width":1,"depth":1}""").jsonObject)))
        val plant=RoomMapItem("fern","Fern","old",false,"Plant")
        val moving=MapFocus().pick("old","fern",MapSide.Back).look(MapView.Flat,MapSide.Back).startMove()
        val tiles=roomTiles(scene,"room",listOf(plant),"Elsewhere",moving,MapPaint.Plants,null,emptyMap(),emptyMap())
        val geometry=projectMap(tiles,4.0,3.0,2.4,moving.view,moving.turn,400f,300f)
        // The user taps the centre of New. The visible pointer target must not be on Old or on the floor.
        assertEquals("new",geometry.pick(335f,60f))
        assertNull(geometry.pick(200f,150f))
        assertTrue(geometry.faces.any { it.id=="old"&&it.origin })
        assertTrue(geometry.faces.any { it.id=="new"&&it.target })
    }

    @Test fun labelsNameOnlyTheChosenSpotAndPlantIncludingACountedCutting() {
        val scene=scene("Shelf", """{"kind":"StandingShelf","wall":"Right","y":0.5,"levels":3}""", 15)
        val items=(1..15).map { RoomMapItem("p$it","Name $it","spot",it==14,if(it==14)"Glass" else "Plant") }
        val overlay=MapColourBook(emptyMap(),mapOf("spot" to LightPaint(1200,"2026-12-29",emptyList())),emptyMap(),emptyMap(),emptyList())
        fun labels(f:MapFocus,colour:MapPaint=MapPaint.Plants):List<String>{
            val tiles=roomTiles(scene,"room",items,"Elsewhere",f,colour,overlay,
                if(colour==MapPaint.Light&&f.zoomed)mapOf("spot" to "1,200 lux")else emptyMap(),emptyMap())
            return projectMap(tiles,scene.w,scene.d,scene.h,f.view,f.turn,500f,300f).ink.map { it.text }
        }
        assertEquals(listOf("+3"),labels(MapFocus()))
        assertEquals(setOf("Shelf","+3","Name 1"),labels(MapFocus().pick("spot","p1",MapSide.Right)).toSet())
        val counted=MapFocus(view=MapView.Wall).pick("spot","p14",MapSide.Right)
        assertEquals(setOf("Shelf · 1,200 lux","+3","Name 14"),labels(counted,MapPaint.Light).toSet())
        val flat=MapFocus(view=MapView.Flat).pick("spot","p7",MapSide.Right)
        assertEquals(setOf("Shelf","+11","Name 7"),labels(flat).toSet())
        val spot=MapPlace("spot","Shelf",false,"room",false,JsonObject(emptyMap()))
        val room=spot.copy(id="room",name="Office",parent=null)
        val book=MapBook(listOf(room),listOf(spot),items,emptyMap())
        val home=homeTiles(book,book.home(),"p10")
        assertEquals(setOf("Office","+10"),projectMap(home,4.2,3.4,.5,MapView.Angled,0,500f,300f).ink.map{it.text}.toSet())
        assertTrue(home.any { tile->tile.dots.any { it.id=="p10" } })
    }

    @Test fun theViewOfAWallIncludesTheNewSpotAndTheMiddleSpotUsesThreeDimensions() {
        val scene=scene("Table", """{"kind":"Table","wall":"Right","y":0.4}""",1)
        val item=RoomMapItem("plant","Fern","spot",false,"Plant")
        val focus=MapFocus(view=MapView.Wall).pick("spot","plant",MapSide.Right)
        val tiles=roomTiles(scene,"room",listOf(item),"Elsewhere",focus,MapPaint.Plants,null,emptyMap(),emptyMap())
        val wall=projectMap(tiles,scene.w,scene.d,scene.h,focus.view,focus.turn,400f,300f)
        assertTrue(wall.faces.any { it.id=="plant"&&it.dot })
        assertTrue(wall.ink.any { it.text=="Fern" })
        val lit=tiles.map { it.copy(paint=MapPaint.Light,light=2,lamp=true) }
        val front=projectMap(lit,scene.w,scene.d,scene.h,focus.view,focus.turn,400f,300f).faces.filter { it.id=="spot" }
        assertEquals(1,front.size,"the opposite face must not cover the light or lamp")
        assertTrue(front.single().lamp)
        assertEquals(2,front.single().light)
        val middle=focus.pick("room","plant",MapSide.Middle)
        assertEquals(MapView.Angled,middle.view)
    }
}
