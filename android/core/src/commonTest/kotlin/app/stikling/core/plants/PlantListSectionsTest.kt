package app.stikling.core.plants

import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlantListSectionsTest {
    private fun id(n: Int) = "c2100000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun plant(n: Int, name: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("id", id(n)); put("nickname", name); extra()
    }
    private fun store(rows: List<JsonObject>, rooms: List<JsonObject> = emptyList()) = TodayStore(buildJsonObject {
        put("plants", JsonArray(rows)); put("places", JsonArray(rooms))
    })

    @Test fun headingsFollowVisibleRunsAndCountPlantsRatherThanPots() = runTest {
        val kitchen = buildJsonObject { put("id", id(61)); put("name", "Kitchen") }
        val shelf = buildJsonObject { put("id", id(62)); put("name", "Shelf"); put("roomId", id(61)) }
        val plants = listOf(
            plant(1, "A") { put("genus", "FíCUS"); put("count", 3); put("placeId", id(61)) },
            plant(2, "B") { put("genus", "Fi\u0301cus"); put("placeId", id(62)) },
            plant(3, "C"), plant(4, "D") { put("genus", "Fícus") },
        )
        val db = store(plants, listOf(kitchen, shelf))
        val rows = PlantReader(db, db.space, TimeZone.UTC).load("en").rows
        val byGenus = plantListSections(rows, PlantSort.Genus, PlantLayout.Grid, "en")
        val headings = byGenus.lines.filterIsInstance<PlantListLine.Heading>()
        assertEquals(listOf("FíCUS", null, "Fícus"), headings.map { it.name })
        assertEquals(listOf(4, 1, 1), headings.map { it.count })
        assertEquals(rows, byGenus.lines.filterIsInstance<PlantListLine.Entry>().map { it.row })
        assertFalse(byGenus.showLetters)
        val byRoom = plantListSections(rows, PlantSort.Room, PlantLayout.List, "en")
        assertEquals(listOf("Kitchen" to 4, null to 2),
            byRoom.lines.filterIsInstance<PlantListLine.Heading>().map { it.name to it.count })
        val table = plantListSections(rows, PlantSort.Genus, PlantLayout.Table, "en")
        assertTrue(table.lines.all { it is PlantListLine.Entry })
        assertFalse(table.showLetters)
    }

    @Test fun alphabetUsesVisibleThirtyRowsAndPrefersOrdinaryPlantsButKeepsFavouriteOnlyTargets() = runTest {
        val db = store(listOf(
            plant(1, "Éclair") { put("favourite", true) }, plant(2, "Ember"),
            plant(3, "9 pots"), plant(4, "Zulu") { put("favourite", true) },
        ) + (5..30).map { plant(it, "Mint $it") })
        val rows = PlantReader(db, db.space, TimeZone.UTC).load("da").rows
        val layout = plantListSections(rows, PlantSort.Name, PlantLayout.List, "da")
        fun at(c: Char) = (layout.lines[layout.letterTargets.getValue(c)] as PlantListLine.Entry).row.plant.id
        assertTrue(layout.showLetters)
        assertEquals(id(2), at('E')); assertEquals(id(3), at('#')); assertEquals(id(4), at('Z'))
        assertNull(layout.letterTargets['A'])
        assertFalse(plantListSections(rows.drop(1), PlantSort.Name, PlantLayout.Grid, "da").showLetters)
        for (sort in listOf(PlantSort.Room, PlantSort.Newest, PlantSort.LastActivity))
            assertFalse(plantListSections(rows, sort, PlantLayout.Grid, "da").showLetters)
        assertFalse(plantListSections(rows, PlantSort.Name, PlantLayout.Table, "da").showLetters)
        val noGenera = plantListSections(rows, PlantSort.Genus, PlantLayout.List, "da")
        assertTrue(noGenera.showLetters)
        assertTrue(noGenera.letterTargets.isEmpty())
    }

    @Test fun genusJumpGoesToFirstHeadingNotItsFirstPlantOrSecondGroupWithTheSameInitial() = runTest {
        val db = store((1..30).map { n -> plant(n, "P" + n.toString().padStart(2, '0')) {
            if (n != 30) put("genus", when (n) { 1 -> "Acer"; 2 -> "Aspidistra"; else -> "Érable" })
        } })
        val rows = PlantReader(db, db.space, TimeZone.UTC).load("en").rows
        val sections = plantListSections(rows, PlantSort.Genus, PlantLayout.Grid, "en")
        fun heading(c: Char) = sections.lines[sections.letterTargets.getValue(c)] as PlantListLine.Heading
        assertEquals("Acer", heading('A').name); assertEquals(27, heading('E').count)
        assertNull(sections.letterTargets['#'])
        assertEquals('A', plantListLetter("  Åse")); assertEquals('A', plantListLetter("A\u030A"))
        assertEquals('#', plantListLetter("ø")); assertEquals('#', plantListLetter("Æ"))
        assertEquals('#', plantListLetter("🌱")); assertEquals('#', plantListLetter("\uFFFE"))
        assertNull(plantListLetter(" \u0085 ")); assertNull(plantListLetter(null))
    }

    @Test fun bulkSpareChangesEligiblePlantsOnlyAndReportsExactlyWhatChanged() = runTest {
        fun fresh() = store(listOf(
            plant(1, "A") { put("newerField", 19) }, plant(2, "B") { put("spare", "UpForSwap") },
            plant(3, "C") { put("status", "Sold") }, plant(4, "D") { put("pottedWithPlantId", id(1)) },
            plant(5, "E") { put("status", 91) },
        ))
        val db = fresh()
        val originals = db.list(db.space, "plants")
        val versions = originals.associate { it.key.id to it.data.listVersion() }
        val ctx = WriteContext(db.space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, id(12)) { error("no new record") }
        suspend fun plan(mark: String?, role: CollectionRole = CollectionRole.Editor) =
            fresh().planBatch(ctx, db.person, role, versions, PlantBatch.Spare(mark), false)
        val set = plan("UpForSwap")
        assertEquals(SpareReceipt("UpForSwap", 1, 1), set.spare)
        val edit = PlantFormSave.records(set.writes, originals).single()
        assertEquals(id(1), edit.key.id); assertEquals(JsonPrimitive("UpForSwap"), edit.data["spare"])
        assertEquals(JsonPrimitive(19), edit.data["newerField"])
        assertEquals(SpareReceipt("CuttingsToSpare", 2, 0), plan("CuttingsToSpare").spare)
        val clear = plan(null)
        assertEquals(SpareReceipt(null, 1, 1), clear.spare)
        val cleared = PlantFormSave.records(clear.writes, originals).single()
        assertEquals(id(2), cleared.key.id); assertTrue(cleared.data["spare"] == null || cleared.data["spare"] == JsonNull)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> { plan(null, role) }
        assertFailsWith<IllegalArgumentException> { plan("not-a-mark") }
    }

    @Test fun dotlessIHasAHashTargetWhileCapitalDottedIHasILanding() = runTest {
        val db = store(listOf(plant(1, "ıhlamur"), plant(2, "İris")) +
            (3..30).map { plant(it, "A $it") })
        val rows = PlantReader(db, db.space, TimeZone.UTC).load("en").rows
        val sections = plantListSections(rows, PlantSort.Name, PlantLayout.List, "en")
        fun target(letter: Char) =
            (sections.lines[sections.letterTargets.getValue(letter)] as PlantListLine.Entry).row.plant.id
        assertEquals(id(1), target('#'))
        assertEquals(id(2), target('I'))
        assertEquals('#', plantListLetter("ıhlamur"))
        assertEquals('I', plantListLetter("İris"))
        val onlyDotless = store(listOf(plant(1, "ıhlamur")) + (2..30).map { plant(it, "A $it") })
        val onlyRows = PlantReader(onlyDotless, onlyDotless.space, TimeZone.UTC).load("en").rows
        val onlyJump = plantListSections(onlyRows, PlantSort.Name, PlantLayout.Grid, "en")
        assertNull(onlyJump.letterTargets['I'])
        assertEquals(id(1), (onlyJump.lines[onlyJump.letterTargets.getValue('#')] as PlantListLine.Entry).row.plant.id)
    }

    @Test fun clearingAndSettingAFutureNumericMarkWorksWithKnownAndEmptyMarks() = runTest {
        fun fresh(mark: JsonElement = JsonPrimitive(91), brokenOther: Boolean = false) = store(listOf(
            plant(1, "A") {
                put("Spare", mark); put("futureValue", 19)
                if (brokenOther) put("medium", 91)
            },
            plant(2, "B") { put("spare", "UpForSwap") },
            plant(3, "C"),
            plant(4, "D") { put("spare", JsonNull) },
            plant(5, "E") { put("spare", 1) },
        ))
        val db = fresh()
        val originals = db.list(db.space, "plants")
        val ctx = WriteContext(db.space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, id(12)) { error("no new record") }
        val picks = originals.associate { it.key.id to it.data.listVersion() }
        suspend fun plan(mark: String?, input: JsonElement = JsonPrimitive(91), brokenOther: Boolean = false): BatchResult {
            val current = fresh(input, brokenOther).list(db.space, "plants")
            val versions = current.associate { it.key.id to it.data.listVersion() }
            return fresh(input, brokenOther).planBatch(ctx, db.person, CollectionRole.Editor, versions, PlantBatch.Spare(mark), false)
        }
        val clear = fresh().planBatch(ctx, db.person, CollectionRole.Editor, picks, PlantBatch.Spare(null), false)
        assertEquals(SpareReceipt(null, 3, 2), clear.spare)
        val cleared = PlantFormSave.records(clear.writes, originals)
        assertEquals(setOf(id(1), id(2), id(5)), cleared.map { it.key.id }.toSet())
        val first = cleared.single { it.key.id == id(1) }
        assertEquals(JsonPrimitive(19), first.data["futureValue"])
        assertTrue(first.data.webField("spare") == null || first.data.webField("spare") == JsonNull)
        val set = plan("UpForSwap")
        assertEquals(SpareReceipt("UpForSwap", 3, 2), set.spare)
        assertEquals(JsonPrimitive("UpForSwap"), PlantFormSave.records(set.writes, originals)
            .single { it.key.id == id(1) }.data.webField("spare"))
        assertFailsWith<IllegalArgumentException> { plan(null, JsonPrimitive("bad-mark")) }
        assertFailsWith<IllegalArgumentException> { plan(null, brokenOther = true) }
    }

    @Test fun changedSelectionDoesNotOverwriteNewDataAndAConfirmedMarkIsIdempotent() = runTest {
        fun sample(spare: String?, away: Boolean = false) = store(listOf(plant(1, "A") {
            if (spare != null) put("spare", spare)
            if (away) put("livesElsewhere", true)
        }))
        val old = sample(null)
        val ctx = WriteContext(old.space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, id(12)) { error("no new record") }
        val picked = old.list(old.space, "plants").associate { it.key.id to it.data.listVersion() }
        val same = sample("CuttingsToSpare")
        val action = PlantBatch.Spare("CuttingsToSpare")
        val check = assertFailsWith<SelectionChanged> { same.planBatch(ctx, same.person, CollectionRole.Editor, picked, action, false) }
        val result = sample("CuttingsToSpare").planBatch(ctx, same.person, CollectionRole.Editor, check.current, check.action, false)
        assertTrue(result.writes.isEmpty()); assertEquals(SpareReceipt("CuttingsToSpare", 0, 1), result.spare)
        val away = sample(null, away = true)
        assertFailsWith<SelectionGone> { away.planBatch(ctx, away.person, CollectionRole.Editor, picked, action, false) }
    }
}
