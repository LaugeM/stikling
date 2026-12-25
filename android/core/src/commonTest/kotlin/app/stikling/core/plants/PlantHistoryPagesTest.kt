package app.stikling.core.plants

import app.stikling.core.respelledRows
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

open class PlantHistoryPagesTest {
    protected open fun spell(rows: JsonObject) = rows

    private val space = RecordSpace(RecordOwner.Collection,"history-example")
    private val zone = TimeZone.of("+01:00")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun cases() = obj(goldenVectors("plant-story-pages")).getValue("cases").jsonArray.map { it.jsonObject }
    private fun snapshot(input: JsonObject) = PlantHistorySnapshot(spell(JsonObject(input.filterValues { it is JsonArray })).mapValues {
        (_,v) -> v.jsonArray.map { it.jsonObject } },space,zone,input.getValue("language").jsonPrimitive.content)
    private fun JsonObject.list(field: String) = getValue(field).jsonArray
    private fun JsonObject.ids(field: String) = list(field).map { it.jsonPrimitive.content }
    private fun JsonObject.s(field: String) = get(field)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.n(field: String) = get(field)?.jsonPrimitive?.intOrNull
    private fun JsonObject.b(field: String) = getValue(field).jsonPrimitive.boolean

    @Test
    fun printedPhotosNotesAndGivenCountsMatchTheReferenceWithoutLeakingRecipientOrPrice() {
        for (c in cases()) {
            val x=snapshot(c.getValue("input").jsonObject).story(id(1).uppercase())!!
            val want=c.getValue("expected").jsonObject.getValue("story").jsonObject
            assertEquals(want.s("cut"),x.cuttingUntil.toString())
            assertEquals(want.list("photos").map { it.jsonObject.s("id") to it.jsonObject.s("day") },x.photos.map { it.id to it.day.toString() })
            assertEquals(want.list("notes").map { with(it.jsonObject){listOf(s("pickId"),s("day"),s("text"))} },
                x.notes.map { listOf(it.pickId,it.day.toString(),it.text) })
            assertEquals(want.ids("pickedPhotos"),x.firstChoice().photos.toList())
            assertEquals(want.ids("pickedNotes"),x.firstChoice().notes.toList())
            assertEquals(want.list("taken").map { it.jsonObject.s("type") to it.jsonObject.n("count") },x.given.taken)
            assertEquals(want.n("rooted"),x.given.rooted)
            assertEquals(want.n("givenAway"),x.given.givenAway)
            assertEquals(want.n("sold"),x.given.sold)
            assertEquals(want.n("fromThoseInTurn"),x.given.further)
            assertEquals("New shop",x.origin.source)
            assertEquals("Gift",x.origin.how)
            assertEquals("2024-06",x.origin.acquired)
            assertEquals("Parent",x.origin.parent)
            assertEquals("Seed",x.origin.cuttingType)
            assertEquals(StoryGeneration(4,"Oldest"),x.origin.generation)
            val paper=x.paper(x.firstChoice())
            assertFalse(paper.toString().contains("Private recipient"))
            assertFalse(paper.toString().contains("800"))
            assertNull(x.plant.coverId)
            val tied=x.notes.map { it.text }
            assertTrue(tied.indexOf("Later recording, same moment") < tied.indexOf("Leaf 1"))
        }
    }

    @Test
    fun theFamilyMatchesTheReferenceForAncestorsSiblingsDescendantsCyclesAndPollenInBothLanguages() {
        for (c in cases()) {
            val view=snapshot(c.getValue("input").jsonObject)
            for (f in c.getValue("expected").jsonObject.list("family").map { it.jsonObject }) {
                val tree=view.family(f.s("id")!!)!!
                assertEquals(f.s("id"),tree.focus.plant.id)
                assertEquals(f.n("gen"),tree.focus.generation)
                assertEquals(f.ids("above"),tree.ancestors.map { it.plant.id })
                assertEquals(f.b("moreAbove"),tree.moreAbove)
                assertEquals(f.ids("siblings"),tree.siblings.map { it.plant.id })
                assertEquals(f.list("children").map { it.jsonObject.s("id") to it.jsonObject.n("below") },
                    tree.children.map { it.plant.id to it.below })
                assertEquals(f.ids("growing"),tree.growing.map { it.id })
                assertEquals(f.ids("pollenPlants"),tree.pollenPlants.map { it.plant.id })
                assertEquals(f.ids("pollenGrowing"),tree.pollenGrowing.map { it.id })
                assertEquals(f.s("cross"),tree.focus.cross?.fullName)
            }
            val focusFamily=view.family(id(1))!!
            assertEquals("F-7",focusFamily.focus.tile.number)
            assertEquals(3,focusFamily.focus.tile.count)
            assertTrue(focusFamily.focus.tile.favourite && focusFamily.focus.tile.inQuarantine)
            val cutting=focusFamily.growing.single()
            assertEquals(2,cutting.remaining); assertEquals(4,cutting.startedCount); assertEquals(3,cutting.daysToRoot)
            assertEquals("Soil",cutting.medium); assertEquals(0,cutting.daysSinceStart(LocalDate(2025,12,31)))
            assertTrue(view.family(id(1))!!.ancestors.last().guessBelow)
            assertTrue(view.family(id(15))!!.showsEmptyActions)
            assertNull(view.family(id(12)))
        }
    }

    @Test
    fun everyStayInTheSpotAndInItsRoomMatchesTheReferenceEvenAfterARenameOrMerge() {
        for (c in cases()) {
            val view=snapshot(c.getValue("input").jsonObject)
            for (target in c.getValue("expected").jsonObject.list("spots").map { it.jsonObject }) {
                val found=view.spot(target.s("id")!!)
                assertEquals(target.s("found"),found?.placeId)
                assertEquals(target.s("name"),found?.name)
                val rows=target.list("rows").map { it.jsonObject }
                assertEquals(rows.map { it.s("id") },found?.plants.orEmpty().map { it.plantId })
                for ((r,p) in rows.zip(found?.plants.orEmpty())) {
                    val stays=r.list("stays").map { it.jsonObject }
                    assertEquals(stays.size,p.stays.size)
                    for ((s,stay) in stays.zip(p.stays)) {
                        assertEquals(s.s("from"),stay.from?.toString())
                        assertEquals(s.s("to"),stay.to?.toString())
                        assertEquals(s.b("fromLogged"),stay.fromLogged)
                        assertEquals(s.s("ending"),stay.ending.name)
                        assertEquals(s.ids("spots"),stay.spots)
                    }
                }
            }
        }
    }

    private fun assertNameReview(vararg labels: String) {
        for (c in cases()) {
            val inputs=c.getValue("input").jsonObject.getValue("review").jsonObject
            val expected=c.getValue("expected").jsonObject.getValue("review").jsonObject
            for (label in labels) {
                val view=snapshot(inputs.getValue(label).jsonObject)
                for (target in expected.list(label).map { it.jsonObject }) {
                    val targetId=target.s("target")!!
                    val actual=view.spot(targetId.uppercase())!!.plants
                    val rows=target.list("rows").map { it.jsonObject }
                    assertEquals(rows.map { it.s("id") },actual.map { it.plantId },"$label/$targetId")
                    for ((r,p) in rows.zip(actual)) {
                        val stays=r.list("stays").map { it.jsonObject }
                        assertEquals(stays.size,p.stays.size)
                        for ((s,stay) in stays.zip(p.stays)) {
                            assertEquals(s.s("from"),stay.from?.toString())
                            assertEquals(s.s("to"),stay.to?.toString())
                            assertEquals(s.b("fromLogged"),stay.fromLogged)
                            assertEquals(s.s("ending"),stay.ending.name)
                            assertEquals(s.ids("spots"),stay.spots)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun roomAndSpotNameWhitespaceFollowsDotNet() {
        assertNameReview("control","whitespace","whitespace-spot","whitespace-not-dotnet")
    }

    @Test
    fun historicalNamesMatchOrdinallyWithoutUnicodeCaseExpansion() {
        assertNameReview("ordinal","ordinal-merged-room","ordinal-merged-room-spot","ordinal-distinct")
    }

    @Test
    fun choosingWhatGoesOnPaperKeepsTheOriginalOrderAndDoesNotSaveAnything() {
        val x=snapshot(cases().first().getValue("input").jsonObject).story(id(1))!!
        assertFalse(x.showsNothingYet)
        assertTrue(x.hasLegend)
        val chosen=x.firstChoice().copy(photos=x.photos.take(4).map { it.id }.reversed().toSet(),words="  My own line  ")
        val printed=x.paper(chosen)
        assertEquals(x.photos.take(4),printed.photos)
        assertEquals("My own line",printed.words)
        assertEquals(2,printed.photoColumns)
        assertEquals(3,x.paper(chosen.togglePhoto(x.photos[4].id)).photoColumns)
        assertEquals(1,x.paper(chosen.copy(photos=setOf(x.photos[0].id))).photoColumns)
        val hidden=x.paper(chosen.copy(showPhotos=false,showNotes=false,showOrigin=false,showOffspring=false,showAbout=false,words=" \u0085"))
        assertTrue(hidden.photos.isEmpty());assertTrue(hidden.notes.isEmpty());assertNull(hidden.about)
        assertNull(hidden.origin);assertNull(hidden.words);assertNull(hidden.given);assertTrue(hidden.children.isEmpty())
        assertEquals(1,chosen.toggleNote(chosen.notes.first()).let { chosen.notes.size-it.notes.size })
        assertEquals(x.photos.map { it.id }.toSet(),x.choosePhotos(chosen,true).photos)
        assertTrue(x.chooseNotes(chosen,false).notes.isEmpty())
        assertEquals(x.notes.map{it.pickId}.toSet(),x.chooseNotes(chosen,true).notes)
        assertTrue(x.choosePhotos(chosen,false).photos.isEmpty())
        assertEquals(6,x.firstChoice().photos.size)
        assertEquals(listOf(0,2,5),storySpread((0..5).toList(),3))
        assertEquals(listOf(5),storySpread((0..5).toList(),1))
        assertTrue(storySpread((0..5).toList(),0).isEmpty())
    }

    @Test
    fun theSpotPeriodDistinguishesTheSameDayAnOpenStayAndAnUncertainBeginning() {
        val a=LocalDate(2026,1,1); val b=LocalDate(2026,1,3)
        val stay=PlantSpotStay(a,false,null,SpotEnding.StillThere,listOf("Shelf"))
        assertEquals(SpotPeriod.SinceAtLeast,stay.period());assertEquals(2,stay.durationDays(b))
        assertEquals(SpotPeriod.Since,stay.copy(fromLogged=true).period())
        val left=stay.copy(ending=SpotEnding.MovedOn)
        assertNull(left.durationDays(b));assertEquals(SpotPeriod.FromAtLeast,left.period())
        assertEquals(SpotPeriod.From,left.copy(fromLogged=true).period())
        assertEquals(SpotPeriod.Day,left.copy(to=a).period());assertNull(left.copy(to=a).durationDays(b))
        assertEquals(SpotPeriod.AtLeastFromTo,left.copy(to=b).period())
        assertEquals(SpotPeriod.FromTo,left.copy(to=b,fromLogged=true).period())
        assertEquals(SpotPeriod.Until,left.copy(to=b,from=null).period())
        assertEquals(SpotPeriod.NoDates,left.copy(from=null).period())
    }

    @Test
    fun spotDurationUsesTheSameUnitsAsTheCSharpLabelsInBothLanguages() {
        for (c in cases()) {
            val da=c.getValue("input").jsonObject.s("language")=="da"
            for (row in c.getValue("expected").jsonObject.list("durations").map { it.jsonObject }) {
                val (n,unit)=spotDuration(row.n("days")!!)
                val name=when (unit) {
                    SpotDurationUnit.Day -> if (da) (if(n==1) "dag" else "dage") else (if(n==1) "day" else "days")
                    SpotDurationUnit.Week -> if (da) (if(n==1) "uge" else "uger") else (if(n==1) "week" else "weeks")
                    SpotDurationUnit.Month -> if (da) (if(n==1) "måned" else "måneder") else (if(n==1) "month" else "months")
                    SpotDurationUnit.Year -> if (da) "år" else (if(n==1) "year" else "years")
                }
                assertEquals(row.s("text"),"$n $name")
            }
        }
    }

    @Test
    fun tolerantFieldsMatchWebWhileAnUnreadableStrictEnumIsNotSilentlyDropped() {
        fun read(token: String,status: String="0") = PlantHistorySnapshot(mapOf("plants" to listOf(
            obj("""{"id":"${id(1)}","origin":"Gift","raisedAs":$token,"leftBecause":$token,"status":$status}""")
        )),space,zone,"en").story(id(1))!!
        assertEquals("TissueCulture",read("\"1\"").origin.raised);assertEquals("Culled",read("\"1\"").plant.leftBecause)
        assertNull(read("1").origin.raised);assertNull(read("1").plant.leftBecause)
        assertNull(read("\"tissueculture\"").origin.raised);assertNull(read("\"Future\"").origin.raised)
        assertEquals("105",read("null","105").plant.status)
        assertFailsWith<IllegalArgumentException>{ read("null","\"Future\"") }
    }

    @Test
    fun laterWebSpellingsAndGuidsWinWithoutReadingPrivateOrUnrelatedStores() = runTest {
        val p=buildJsonObject {
            put("id",id(1)); put("Id",id(2).uppercase());put("nickname","Earlier");put("NickName","Correct")
            put("source","Old");put("ſource","Not a source");put("ORIGIN",5);put("Status",101)
        }
        val s=PlantHistorySnapshot(mapOf("plants" to listOf(p)),space,zone,"en")
        assertNull(s.story(id(1)));val x=s.story(id(2))!!
        assertEquals("Correct",x.plant.name);assertEquals("Unknown",x.origin.how)
        assertEquals("Old",x.origin.source);assertFalse(x.plant.inCollection)
        assertTrue(x.showsNothingYet)
        val store=TodayStore(buildJsonObject {})
        val loader=PlantHistoryPages(store,store.space,zone)
        assertNull(loader.story(id(1),"en"))
        assertEquals(setOf("plants","sellers","propagations","receivedHistories","timeline","photos"),store.reads)
        val family=TodayStore(buildJsonObject {})
        assertNull(PlantHistoryPages(family,family.space,zone).family(id(1),"en"))
        assertEquals(setOf("plants","seedLots","crosses","propagations","photos"),family.reads)
        val place=TodayStore(buildJsonObject {})
        assertNull(PlantHistoryPages(place,place.space,zone).spot(id(1),"da"))
        assertEquals(setOf("plants","places","timeline"),place.reads)
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledPlantHistoryPagesTest : PlantHistoryPagesTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
