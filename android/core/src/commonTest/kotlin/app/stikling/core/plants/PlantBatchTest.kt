package app.stikling.core.plants

import app.stikling.core.goldenVectors
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlantBatchTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private val source = Json.parseToJsonElement("""
        {"places":[{"id":"${id(4)}","name":"Garden","outdoors":true},{"id":"${id(5)}","name":"Kitchen"}],
         "plants":[{"id":"${id(1)}","nickname":"Rose","placeId":"${id(4)}","future":42,"innerPotId":"${id(6)}"},
                   {"id":"${id(2)}","nickname":"Fern","placeId":"${id(4)}","quarantinedSince":"2026-03-01"},
                   {"id":"${id(3)}","nickname":"Mint","pottedWithPlantId":"${id(1)}"}]}
    """).jsonObject
    private val stored = TodayStore(source)
    private var next = 100
    private val context = WriteContext(stored.space, Instant.parse("2026-03-04T12:00:00Z"), TimeZone.UTC, id(10)) { id(next++) }
    private suspend fun selected() = TodayStore(source).list(stored.space, "plants").take(2)
        .associate { it.key.id to it.data.listVersion() }

    private suspend fun plan(batch: PlantBatch, versions: Map<String, String>, role: CollectionRole = CollectionRole.Editor,
                             quick: Boolean = false) =
        TodayStore(source).planBatch(context, stored.person, role, versions, batch, false, quick)

    @Test fun theLastSpellingOfAPotMatesStatusCannotChangeWithoutAnotherDecision() = runTest {
        fun collection(status: String) = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"Host"},{"id":"${id(2)}","nickname":"Other"},
                       {"id":"${id(3)}","nickname":"Mate","pottedWithPlantId":"${id(1)}",$status}]}
        """).jsonObject)
        val older = collection(""""Status":"Died","status":"Active"""")
        fun newest() = collection(""""status":"Active","Status":"Died"""")
        val newer = newest()
        val before = PlantReader(older, older.space, TimeZone.UTC).load("en")
        val picks = before.rows.filter { it.plant.id in setOf(id(1), id(2)) }.associate { it.plant.id to it.listVersion }
        val mates = before.companionsWhenPicked(picks.keys).getValue(id(1))
        val action = PlantBatch.Status(PlantStatus.Sold, "None", mates)
        val changed = assertFailsWith<SelectionChanged> {
            newer.planBatch(context, newer.person, CollectionRole.Editor, picks, action, false)
        }
        assertEquals(100, next)
        val confirmed = newest()
        val writes = confirmed.planBatch(context, confirmed.person, CollectionRole.Editor, changed.current, changed.action, false)
        assertEquals(2, writes.changed)
        assertFalse(writes.writes.filterIsInstance<RecordWrite.Edit>().any { it.key.id == id(3) })
    }

    @Test
    fun nothingIsPlannedForAStaleOrMissingPlant() = runTest {
        val both = selected()
        val note = PlantBatch.Note("Fresh leaves")
        val changed = assertFailsWith<SelectionChanged> { plan(note, both + (id(2) to "old")) }
        assertEquals(both, changed.current)
        assertFailsWith<SelectionGone> { plan(note, both + (id(88) to "gone")) }
        assertEquals(100, next)
        assertEquals(2, plan(note, changed.current).writes.size)
    }

    @Test
    fun onlyEditorsCanChangeSeveralPlantsAndHelpersCanUseACard() = runTest {
        val both = selected()
        val one = both - id(2)
        val care = PlantBatch.Care(PlantCareEntry(LocalDate(2026, 3, 4)))
        assertFailsWith<IllegalArgumentException> { plan(care, both, CollectionRole.Helper, true) }
        assertFailsWith<IllegalArgumentException> { plan(care, one, CollectionRole.Viewer, true) }
        assertFailsWith<IllegalArgumentException> { plan(PlantBatch.Tags(listOf("red")), one, CollectionRole.Helper, true) }
        assertEquals(1, plan(care, one, CollectionRole.Helper, true).changed)
        assertEquals(1, plan(PlantBatch.Note("New leaf"), one, CollectionRole.Helper, true).changed)
        assertEquals(2, plan(care, both).changed)
    }

    @Test
    fun movingInsideOnlyOffersFollowUpForPlantsOutsideQuarantine() = runTest {
        val result = plan(PlantBatch.Move(id(5)), selected())
        val records = PlantFormSave.records(result.writes, stored.list(stored.space, "plants"))
        val rose = records.single { it.key.id == id(1) }
        assertEquals(2, result.changed)
        assertEquals(mapOf(id(1) to rose.data.listVersion()), result.cameInside)
        assertEquals(JsonPrimitive(42), rose.data["future"])
        val newPlace = plan(PlantBatch.Move("Hall / Shelf", typed = true), selected())
        assertEquals(2, newPlace.writes.filterIsInstance<RecordWrite.New>().count { it.record.key.kind == "places" })
        assertEquals(setOf(id(1)), newPlace.cameInside.keys)
        assertEquals(1, plan(PlantBatch.Quarantine, selected()).changed)
        assertEquals(2, plan(PlantBatch.Checked, selected()).writes.size)
    }

    @Test
    fun aCompanionFollowsOnceAndTagsKeepUnknownFields() = runTest {
        val originals = stored.list(stored.space, "plants")
        val changedSelection = assertFailsWith<SelectionChanged> {
            plan(PlantBatch.Status(PlantStatus.Sold, "All"), selected())
        }
        val status = plan(changedSelection.action, changedSelection.current)
        val changed = PlantFormSave.records(status.writes, originals).filter { it.key.kind == "plants" }
        assertEquals(3, changed.size)
        assertTrue(changed.all { it.data.text("status") == "Sold" })
        val tags = plan(PlantBatch.Tags(listOf("red")), selected())
        assertEquals(2, tags.changed)
        assertEquals(JsonPrimitive(42), PlantFormSave.records(tags.writes, originals).single { it.key.id == id(1) }.data["future"])
    }

    @Test
    fun aCompanionEditedAfterItsHostWasPickedRequiresANewDecision() = runTest {
        val first = TodayStore(source)
        val oldList = PlantReader(first, first.space, TimeZone.UTC).load("en")
        val versions = oldList.rows.filter { it.plant.id in setOf(id(1), id(2)) }.associate { it.plant.id to it.listVersion }
        val mates = oldList.companionsWhenPicked(versions.keys).getValue(id(1))
        val action = PlantBatch.Status(PlantStatus.Sold, "All", mates)
        fun pulled() = TodayStore(Json.parseToJsonElement(source.toString().replace(
            "\"nickname\":\"Mint\"", "\"nickname\":\"Mint from device B\",\"unknownOnThisPhone\":3"
        )).jsonObject)
        val changed = assertFailsWith<SelectionChanged> {
            pulled().planBatch(context, stored.person, CollectionRole.Editor, versions, action, false)
        }
        // No ids or writes were issued, including the unrelated second plant.
        assertEquals(100, next)
        val ok = pulled().planBatch(context, stored.person, CollectionRole.Editor, changed.current, changed.action, false)
        val mint = PlantFormSave.records(ok.writes, pulled().list(stored.space, "plants")).single { it.key.id == id(3) }
        assertEquals("Sold", mint.data.text("status"))
        assertEquals("Mint from device B", mint.data.text("nickname"))
        assertEquals(JsonPrimitive(3), mint.data["unknownOnThisPhone"])
    }

    @Test
    fun aSelectedCompanionThatLeavesWithItsHostDoesNotTakeAnotherPot() = runTest {
        for ((host, mate) in listOf(1 to 3, 3 to 1)) {
            fun paired() = TodayStore(Json.parseToJsonElement("""
                {"plants":[{"id":"${id(host)}","nickname":"Rose","innerPotId":"${id(6)}"},
                           {"id":"${id(mate)}","nickname":"Mint","innerPotId":"${id(9)}","pottedWithPlantId":"${id(host)}"}]}
            """).jsonObject)
            val records = paired().list(stored.space, "plants")
            // Select the companion first, including the case where its id also sorts first on disk.
            val both = listOf(mate, host).associate { n -> id(n) to records.single { it.key.id == id(n) }.data.listVersion() }
            val result = paired().planBatch(context, stored.person, CollectionRole.Editor, both,
                PlantBatch.Status(PlantStatus.Sold, "All"), false)
            val changed = PlantFormSave.records(result.writes, records).filter { it.key.kind == "plants" }
            assertEquals(2, changed.size)
            assertTrue(changed.all { it.data.text("status") == "Sold" })
            assertEquals("Inner", changed.single { it.key.id == id(host) }.data.text("potsTaken"))
            assertTrue(changed.single { it.key.id == id(mate) }.data.text("potsTaken") in listOf(null, "None"))
        }
    }

    @Test
    fun sameColdNightGroupsAsTheWeb() = runTest {
        val case = Json.parseToJsonElement(goldenVectors("cold-night")).jsonObject.getValue("cases").jsonArray.single().jsonObject
        val store = TodayStore(case.getValue("input").jsonObject)
        val expected = case.getValue("expected").jsonObject
        val result = PlantReader(store, store.space, TimeZone.UTC).load("da").coldNight(5.0, "da")
        assertEquals(expected.getValue("unknown").jsonPrimitive.int, result.unknown)
        assertTrue(result.groups.first().outdoors)
        assertEquals(expected.getValue("groups").jsonArray.map { group -> group.jsonArray.map { it.jsonPrimitive.content } },
            result.groups.map { group -> group.rows.map { it.plant.id } })
    }
}
