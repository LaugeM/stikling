package app.stikling.core.shelves

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class StocktakePageTest {
    private val space = RecordSpace(RecordOwner.Collection,"stocktake-example")
    private val today = LocalDate(2026,12,21)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun record(kind: String, n: Int, vararg fields: Pair<String,JsonElement>) = RawRecord.read(space,kind,
        JsonObject(mapOf("id" to JsonPrimitive(id(n)),*fields)).toString())
    private fun plant(n: Int) = record("plants",n,"nickname" to JsonPrimitive("Mint"))
    private fun view(plants: List<RawRecord>, entries: List<RawRecord> = emptyList(), photos: List<RawRecord> = emptyList()) =
        StocktakePageLoader.build(today,"en",TimeZone.UTC,plants,emptyList(),photos,entries)
    private val ctx get() = WriteContext(space,Instant.parse("2026-12-21T12:00:00Z"),TimeZone.UTC,id(100)) { id(200) }

    @Test
    fun onlyEditorsCanOpenAndThePageReadsEachCollectionStoreJustOnce() = kotlinx.coroutines.test.runTest {
        val store = app.stikling.core.today.TodayStore(buildJsonObject {})
        val loader = StocktakePageLoader(store,store.space,TimeZone.UTC)
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { loader.load(today,"da",role) }
        }
        assertTrue(store.reads.isEmpty())
        val page = loader.load(today,"da",CollectionRole.Editor)
        assertTrue(page.rooms.isEmpty())
        assertEquals(0,page.summary.total)
        assertEquals(setOf("plants","places","photos","stocktakeEntries"),store.reads)
    }

    @Test
    fun eachRoomAndResultMatchesTheStocktakeServiceInBothLanguages() {
        val cases = Json.parseToJsonElement(goldenVectors("stocktake-page")).jsonObject.getValue("cases").jsonArray
        assertEquals(2,cases.size)
        for (case in cases) {
            val input = case.jsonObject.getValue("input").jsonObject
            val want = case.jsonObject.getValue("expected").jsonObject
            fun rows(key: String, kind: String = key) = input.getValue(key).jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            val language = input.getValue("language").jsonPrimitive.content
            val v = StocktakePageLoader.build(today,language,TimeZone.UTC,rows("plants"),rows("places"),
                rows("photos"),rows("entries","stocktakeEntries"))
            val rooms = want.getValue("rooms").jsonArray
            assertEquals(rooms.size,v.rooms.size)
            for ((expected,r) in rooms.zip(v.rooms)) {
                val e = expected.jsonObject
                assertEquals(e["id"]?.jsonPrimitive?.contentOrNull,r.id)
                assertEquals(e["name"]?.jsonPrimitive?.contentOrNull,r.name)
                assertEquals(e.getValue("checkedCount").jsonPrimitive.int,r.checked)
                assertEquals(e.getValue("isDone").jsonPrimitive.boolean,r.done)
                val cards = e.getValue("rows").jsonArray.map { it.jsonObject }
                assertEquals(cards.map { it.getValue("id").jsonPrimitive.content },r.cards.map { it.plant.id },language)
                for ((w,c) in cards.zip(r.cards)) {
                    assertEquals(w["name"]?.jsonPrimitive?.content,c.name)
                    assertEquals(w["spot"]?.jsonPrimitive?.contentOrNull,c.spot)
                    assertEquals(w["entry"]?.jsonPrimitive?.contentOrNull,c.mark?.id)
                }
            }
            val s = v.summary
            assertEquals(want.getValue("counts").jsonArray.map { it.jsonPrimitive.int },
                listOf(s.total,s.here,s.notFound.size,s.labelLost.size,s.unchecked))
            for ((key,results) in listOf("notFound" to s.notFound,"labelLost" to s.labelLost,"noPhoto" to s.noPhoto)) {
                val expected = want.getValue(key).jsonArray.map { it.jsonObject }
                assertEquals(expected.map { it.getValue("id").jsonPrimitive.content },results.map { it.plant.id })
                for ((e,r) in expected.zip(results)) {
                    assertEquals(e["location"]?.jsonPrimitive?.contentOrNull,r.location)
                    assertEquals(e["on"]?.jsonPrimitive?.contentOrNull, r.markedOn?.toString())
                }
            }
        }
    }

    @Test
    fun checkingTheSameMarkTodayClearsItButAnOlderMarkIsRecordedAgain() {
        val p = plant(1)
        fun entry(n: Int, day: String) = record("stocktakeEntries",n,"on" to JsonPrimitive(day),
            "plantId" to JsonPrimitive(id(1)),"answer" to JsonPrimitive("Here"))
        val entries = listOf(entry(2,"2026-12-20"),entry(3,"2026-12-21"),entry(4,"2026-12-21"))
        val room = view(listOf(p),entries).rooms.single()
        val rules = StocktakePageRules
        val card = room.cards.single()
        assertTrue(room.done)
        assertTrue(rules.groups(room,true).isEmpty())
        assertEquals(2,rules.answer(card,StocktakeAnswer.Here,today,entries,CollectionRole.Editor,ctx).size)
        val old = view(listOf(p),entries.take(1)).rooms.single().cards.single()
        assertFalse(rules.clears(old,StocktakeAnswer.Here,today))
        assertEquals(1,rules.answer(old,StocktakeAnswer.Here,today,entries.take(1),CollectionRole.Editor,ctx).size)
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            assertFalse(rules.mayOpen(role))
            assertFailsWith<IllegalArgumentException> { rules.answer(card,StocktakeAnswer.Here,today,entries,role,ctx) }
        }
    }

    @Test
    fun groupsKeepAdjacentExactSpotNamesAndTheNextRoomCanBeTheNoRoomCard() {
        val c = view(listOf(plant(1))).rooms.single().cards.single()
        val a = WalkRoom(id(3),"First",listOf(c.copy(spot="Top"),c.copy(spot="TOP"),c.copy(spot="Top")))
        assertEquals(listOf("Top","TOP","Top"), StocktakePageRules.groups(a,false).map { it.first })
        val none = WalkRoom(null,null,listOf(c))
        assertEquals(none,view(listOf(plant(1))).copy(rooms=listOf(a,none)).nextRoom(a.id))
    }

    @Test
    fun theDepartureSheetStartsFreshAndUsesThePlantsExistingPots() {
        val p = record("plants",1,"nickname" to JsonPrimitive("Mint"),"innerPotId" to JsonPrimitive(id(5)),
            "outerPotId" to JsonPrimitive(id(6)),"potsTaken" to JsonPrimitive("All"),
            "causeOfDeath" to JsonPrimitive("Old reason"))
        val c = view(listOf(p)).rooms.single().cards.single()
        val d = assertNotNull(StocktakePageRules.openGone(c,true))
        assertEquals(PlantStatus.Died,d.status)
        assertEquals("LostTrack",d.choice("leftBecause"))
        assertFalse(d.asksCause)
        assertNull(d.choice("causeOfDeath"))
        assertEquals("All",d.potsTaken)
        assertEquals(listOf("None","Inner","All"), d.potChoices)
        assertTrue(assertNotNull(StocktakePageRules.openGone(c,false)).asksCause)
        assertTrue(StocktakePageRules.saveGone(c,d,listOf(p),CollectionRole.Editor,ctx).isNotEmpty())
    }

    @Test
    fun theFoundPlantWithMixedCaseWireFieldsCanLeaveFromTheNoPhotoList() {
        val scenario = Json.parseToJsonElement(goldenVectors("stocktake-page")).jsonObject.getValue("cases").jsonArray.first().jsonObject
        val source = scenario.getValue("input").jsonObject.getValue("plants").jsonArray.map { it.jsonObject }
            .single { it["NICKNAME"]?.jsonPrimitive?.content == "Found" }
        val extension = buildJsonObject { put("future", true) }
        fun make(status: JsonElement) = RawRecord.read(space,"plants",JsonObject(source + mapOf(
            "STATUS" to status, "INNERPOTID" to JsonPrimitive(id(5)), "OUTERPOTID" to JsonPrimitive(id(6)),
            "POTSTAKEN" to JsonPrimitive("aLl"), "mEdIuM" to JsonPrimitive("lEcA"), "extension" to extension
        )).toString())
        val rules = StocktakePageRules
        for (status in listOf(JsonPrimitive("aCtIvE"),JsonPrimitive("0"),JsonPrimitive(0))) {
            val p = make(status)
            val card = view(listOf(p)).summary.noPhoto.single().card
            assertEquals("Found",card.name)
            val form = assertNotNull(rules.openGone(card,false))
            assertEquals("All",form.potsTaken)
            assertEquals(listOf("None","Inner","All"),form.potChoices)
            val writes = rules.saveGone(card,form,listOf(p),CollectionRole.Editor,ctx)
            val edit = writes.filterIsInstance<RecordWrite.Edit>().single()
            val saved = p.edit(edit.edits).data
            assertEquals(JsonPrimitive("Died"),saved["STATUS"])
            assertEquals(JsonPrimitive("None"),saved["POTSTAKEN"])
            assertFalse("status" in saved)
            assertFalse("potsTaken" in saved)
            assertEquals(JsonPrimitive("lEcA"),saved["mEdIuM"])
            assertEquals(extension,saved["extension"])
            assertEquals(source["NICKNAME"],saved["NICKNAME"])
            assertEquals(source["nickname"],saved["nickname"])
            assertEquals(source["PLACEID"],saved["PLACEID"])
            assertEquals(JsonPrimitive(today.toString()),saved["statusSince"])
            val history = writes.filterIsInstance<RecordWrite.New>().single().record
            assertEquals("timeline",history.key.kind)
            assertEquals(p.key.id,history.data.getValue("subjectId").jsonPrimitive.content)
            val giveAway = form.to(PlantStatus.GivenAway).pick("potsTaken","Inner")
            val gift = p.edit(rules.saveGone(card,giveAway,listOf(p),CollectionRole.Editor,ctx)
                .filterIsInstance<RecordWrite.Edit>().single().edits).data
            assertEquals(JsonPrimitive("GivenAway"),gift["STATUS"])
            assertEquals(JsonPrimitive("Inner"),gift["POTSTAKEN"])
            assertEquals(extension,gift["extension"])
        }
    }

    @Test
    fun companionsWithMixedCaseStatusAndPotLinkLeaveWithTheirPlant() {
        val p = plant(1)
        val companion = record("plants",2,"nickname" to JsonPrimitive("A companion"),"STATUS" to JsonPrimitive("0"),
            "POTTEDWITHPLANTID" to JsonPrimitive(id(1).uppercase()),"future" to JsonPrimitive(7))
        val card = view(listOf(p,companion)).summary.noPhoto.single().card
        val form = assertNotNull(StocktakePageRules.openGone(card,true))
        val writes = StocktakePageRules.saveGone(card,form,listOf(p,companion),CollectionRole.Editor,ctx)
        val changed = writes.filterIsInstance<RecordWrite.Edit>().single { it.key == companion.key }
        val saved = companion.edit(changed.edits).data
        assertEquals(JsonPrimitive("Died"),saved["STATUS"])
        assertFalse("status" in saved)
        assertEquals(JsonPrimitive(7),saved["future"])
        assertEquals(companion.data["POTTEDWITHPLANTID"],saved["POTTEDWITHPLANTID"])
    }

    @Test
    fun aReferencePhotoIsNotACoverAndAMissingCoverMayStillArrive() {
        fun covered(n: Int, cover: Int) = record("plants",n,"coverPhotoId" to JsonPrimitive(id(cover)))
        val photos = listOf(record("photos",31,"isReference" to JsonPrimitive(true),"subjectId" to JsonPrimitive(id(1))))
        val page = view(listOf(covered(1,31),covered(2,32)),photos=photos)
        assertEquals(listOf(null,id(32)),page.rooms.single().cards.map { it.coverId })
        assertEquals(2,page.summary.noPhoto.size)
    }
}
