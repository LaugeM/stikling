package app.stikling.core.maps

import app.stikling.core.rooms.*
import kotlinx.serialization.json.*
import kotlin.math.min
import kotlin.test.*

/** Concrete inputs checked against the web drawing and RoomMap.Names.cs. */
class MapEdgeCasesTest {
    private fun fields(s: String) = Json.parseToJsonElement(s).jsonObject
    private val room = fields("""{"width":4,"depth":3,"height":2.4}""")
    private val fern = RoomMapItem("fern","Fern","desk",false,"Plant")

    @Test fun aNamedMatCanReceiveATapOnAndJustOffItsEdgeButBareWallCannot() {
        for (side in listOf(MapSide.Back,MapSide.Left,MapSide.Front,MapSide.Right)) {
            val along = if (side == MapSide.Left || side == MapSide.Right) "y" else "x"
            val scene = MapGeometry.draw(room,listOf(
                SpotInput("desk","Desk",1,fields("""{"kind":"Table","wall":"$side","$along":0,"width":1,"depth":0.5}""")),
                SpotInput("mat","Gulvmåtten",0,fields("""{"kind":"Floor","wall":"$side","$along":0.5,"width":1,"depth":0.5}"""))))
            val move = MapFocus(view=MapView.Wall).pick("desk","fern",side).startMove()
            val tiles = roomTiles(scene,"room",listOf(fern),"Elsewhere",move,MapPaint.Plants,null,emptyMap(),emptyMap())
            val view = projectMap(tiles,scene.w,scene.d,scene.h,move.view,move.turn,400f,300f)
            assertTrue(tiles.single { it.id == "mat" }.target)
            val scale = min(372f / if (along=="x") 4f else 3f, 270f / 2.4f)
            val bottom = 150f + 1.2f * scale
            assertEquals("mat",view.pick(200f,bottom),"$side: on the visible edge")
            assertEquals("mat",view.pick(200f,bottom - 5f),"$side: an ordinary finger tap")
            assertNull(view.pick(200f,bottom - 40f),"$side: bare wall is not a destination")
            assertNull(view.pick(200f + scale/2 + 16f,bottom + 16f),"$side: outside the end of the mat's reach")
            val otherWall = projectMap(tiles,scene.w,scene.d,scene.h,MapView.Wall,(move.turn+1)%4,400f,300f)
            assertNull(otherWall.pick(200f,bottom))
        }

        fun mat(id:String,x:Double)=MapTile(id,FloorBox(x,0.0,.4,.5),top=0.0,side=MapSide.Back,kind=Furniture.Floor)
        val mats=listOf(mat("near",.9),mat("far",1.55))
        fun wall(tiles:List<MapTile>,density:Float=1f)=projectMap(tiles,4.0,3.0,2.4,MapView.Wall,0,400f*density,300f*density,density=density)
        val between=14f+1.38f*93f
        assertEquals("near",wall(mats).pick(between,256.6f),"the two reaches overlap; the nearer mat wins")
        val desk=MapTile("table",FloorBox(1.3,0.0,.2,.5),top=.6,side=MapSide.Back,kind=Furniture.Table)
        assertEquals("table",wall(listOf(desk)+mats).pick(between,256.6f),"padding must not steal another spot's actual face")
        val enlarged=wall(mats,2f)
        val overNear=2f*(14f+1.1f*93f)
        assertEquals("near",enlarged.pick(overNear,2*261.6f-32f),"the same 16 dp reach on a 2x screen")
        assertNull(enlarged.pick(overNear,2*261.6f-48f),"24 dp is outside the mat")
    }

    @Test fun anOccupiedHangerKeepsExactlyOneVisibleGrowLightInEveryView() {
        for (count in 0..2) {
            val scene = MapGeometry.draw(room,listOf(
                SpotInput("hook","Hook",count,fields("""{"kind":"Hanging","wall":"Back","x":0.5,"raised":1.4}""")),
                SpotInput("unlit","Unlit",1,fields("""{"kind":"Hanging","wall":"Back","x":0,"raised":1.4}"""))))
            val items = (1..count).map { fern.copy(id="p$it",at="hook") } + fern.copy(id="other",at="unlit")
            val colours = MapColourBook(emptyMap(),mapOf("hook" to LightPaint(1200,"2026-03-16",listOf("Lamp"))),emptyMap(),emptyMap(),emptyList())
            fun drawing(view: MapView, turn: Int, mode: MapPaint=MapPaint.Light): MapProjection {
                val tiles = roomTiles(scene,"room",items,"Elsewhere",MapFocus(view=view,turn=turn),mode,colours,emptyMap(),emptyMap())
                return projectMap(tiles,scene.w,scene.d,scene.h,view,turn,400f,300f)
            }
            for (v in MapView.entries) {
                val projected = drawing(v,0)
                val lights = projected.faces.filter { it.lamp }
                val sign = projected.lamps.single()
                assertEquals("hook",sign.spot,"the renderer's mark belongs to the spot, not to a plant")
                val extent = projected.faces.filter { it.id in listOf("hook","p1","p2") }.flatMap { it.touch ?: it.points }
                assertEquals((extent.minOf { it.x } + 6f).coerceIn(12f,388f),sign.at.x,.001f)
                assertEquals((extent.minOf { it.y } - 4f).coerceIn(12f,288f),sign.at.y,.001f)
                assertEquals(1,lights.size,"$v, $count occupants: one sign for the lit spot, not one per plant")
                assertTrue(lights.single().id in listOf("hook","p1","p2"),"the unlit hook must not carry the lamp")
                assertFalse(drawing(v,0,MapPaint.Plants).faces.any { it.lamp })
            }
            assertFalse(drawing(MapView.Wall,1).faces.any { it.lamp },"an unseen wall has no lamp sign")
        }
    }

    @Test fun danishShelfWithCopiedUnicodeWhitespaceUsesTheWallNotTheDefaultTable() {
        val name = "Hyldehjørnet\u00a0på\u00a0væggen"
        assertEquals(Furniture.WallShelf,MapNames.guess(name))
        val spot = MapGeometry.draw(room,listOf(SpotInput("s",name,0,fields("{}")))).spots.single()
        assertEquals(Furniture.WallShelf,spot.kind)
        assertEquals(name,spot.name,"do not change the actual name to recognize it")
    }

    @Test fun englishShelvesRecognizeUnicodeWhitespaceInsideAndOutsideACharacterClass() {
        for (white in listOf("\u00a0","\u202f","\u0085","\u2003","\u2028","\t")) {
            for (name in listOf("shelf${white}on${white}the${white}wall","floating${white}shelf")) {
                assertEquals(Furniture.WallShelf,MapNames.guess(name))
                val spot = MapGeometry.draw(room,listOf(SpotInput("s",name,0,fields("{}")))).spots.single()
                assertEquals(Furniture.WallShelf,spot.kind)
            }
        }
        assertEquals(Furniture.StandingShelf,MapNames.guess("shelf\uFEFFon\uFEFFthe\uFEFFwall"),
            "U+FEFF is not whitespace in .NET")
    }
}
