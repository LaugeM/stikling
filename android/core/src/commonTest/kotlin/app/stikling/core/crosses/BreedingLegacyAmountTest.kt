package app.stikling.core.crosses

import app.stikling.core.edits.EditAnswers
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BreedingLegacyAmountTest {
    private val id = "cc000000-0000-4000-8000-000000000001"
    private val day = LocalDate(2026, 12, 21)
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-12-21T11:00:00Z"), TimeZone.UTC, null) { id }
    private val old = RawRecord.read(ctx.space, "crosses", buildJsonObject {
        put("id", id); put("podParentName", "Fern"); put("pollenParentName", "Bud")
        put("pollinatedOn", day.toString()); put("seedAmount", "three?"); put("futureField", "kept")
    }.toString())
    private val pages = BreedingPages(ctx.space, listOf(old), ctx.zone, "da", CollectionRole.Editor)

    @Test fun onlyTextThatNamesTheGramsUnitRepresentsAWeight() {
        for (text in listOf("Grams", " Grams ", "1", " 01 ")) {
            assertTrue(seedAmountInGrams(JsonPrimitive(text)), text)
        }
        for (value in listOf(null, JsonNull, JsonPrimitive(1), JsonPrimitive("Seeds"), JsonPrimitive("unknown"))) {
            assertFalse(seedAmountInGrams(value), value.toString())
        }
    }

    @Test fun anUnreadableQuantityCannotCrashACrossOpenedFromAPropagation() {
        val detail = pages.detail(pages.crosses.single())
        assertFalse(detail.showFirstLot)
        assertFalse(detail.showEmptyOutcome, "There is a recorded value, even if it is unreadable")
    }

    @Test fun pairHistorySkipsOnlyTheUnreadableQuantity() {
        val history = app.stikling.core.compare.CrossComparison(ctx.space, listOf(old), ctx.zone, "da", CollectionRole.Viewer)
        val pair = assertNotNull(history.pair(id))
        assertEquals(1, pair.rows.size)
        assertNull(pair.rows.single().amount)
    }

    @Test fun fixingOrExplicitlyClearingAnUnreadableQuantityPreservesTheRestOfTheCross() {
        for (replacement in listOf(JsonPrimitive(7), JsonNull)) {
            val kind = SeedRecordKind.Cross
            val form = JsonObject(breedingFields(kind, old.data) + ("seedAmount" to replacement))
            val edit = BreedingEditRules.save(kind, old, old, id, form, pages, null, ctx, day,
                CollectionRole.Editor, EditAnswers()).single() as RecordWrite.Edit
            val saved = old.editToSave(edit.edits)
            assertEquals(replacement, saved.data["seedAmount"])
            assertEquals(old.data["futureField"], saved.data["futureField"])
        }
    }
}
