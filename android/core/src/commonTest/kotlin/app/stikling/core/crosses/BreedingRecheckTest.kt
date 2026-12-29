package app.stikling.core.crosses

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** The snapshots supplied by sync have not been canonicalized by the editor. */
class BreedingRecheckTest {
    private val crossId = "abcdef01-0000-4000-8000-000000000001"
    private val pollenId = "abcdef02-0000-4000-8000-000000000002"
    private val lotId = "abcdef03-0000-4000-8000-000000000003"
    private val day = LocalDate(2026, 12, 29)
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-12-29T11:00:00Z"), TimeZone.UTC, null) { lotId }
    private fun row(kind: String, id: String, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(ctx.space, kind, JsonObject(mapOf("id" to JsonPrimitive(id)) + fields).toString())
    private val old = row("crosses", crossId, "podParentName" to JsonPrimitive("Alpha"), "pollenParentName" to JsonPrimitive("Beta"),
        "pollinatedOn" to JsonPrimitive("2026-12-01"), "podsSet" to JsonPrimitive("?"), "future" to buildJsonObject { put("n", 11) })
    private fun pages(vararg rows: RawRecord) = BreedingPages(ctx.space, rows.toList(), ctx.zone, "da", CollectionRole.Editor)

    @Test fun staleCrossDeletionShowsTheLastEffectiveAmountNotTheOlderLowercaseAlias() {
        val latest = buildJsonObject { put("seedAmount", 2); put("SeedAmount", 12) }
        assertEquals("12", BreedingForms.displayedAmount(latest, "seedAmount", "da"))
        val reversed = buildJsonObject { put("SeedAmount", 12); put("seedAmount", 2) }
        assertEquals("2", BreedingForms.displayedAmount(reversed, "seedAmount", "en"))
        val cleared = buildJsonObject { put("seedAmount", 2); put("SeedAmount", JsonNull) }
        assertNull(BreedingForms.displayedAmount(cleared, "seedAmount", "da"))
    }

    @Test fun staleLotDeletionWithOnlyAnUppercaseAmountShowsTheDecimalInTheReadersLanguage() {
        val latest = buildJsonObject { put("Amount", 7.5) }
        assertEquals("7,5", BreedingForms.displayedAmount(latest, "amount", "da"))
        assertEquals("7.5", BreedingForms.displayedAmount(latest, "amount", "en"))
    }

    @Test fun uppercaseGuidsSelectTheNamedRecordInPickersAndReviewWithoutRecasingStoredData() {
        val donor = row("pollen", pollenId, "fromName" to JsonPrimitive("South window"))
        val cross = row("crosses", crossId, "podParentName" to JsonPrimitive("Alpha"), "pollenParentName" to JsonPrimitive("Beta"),
            "pollenIsStored" to JsonPrimitive(true), "PollenId" to JsonPrimitive(pollenId.uppercase()))
        val lot = row("seedLots", lotId, "CrossId" to JsonPrimitive(crossId.uppercase()), "genus" to JsonPrimitive("Hoya"))
        val book = pages(cross, donor, lot)
        assertEquals("Alpha × Beta", book.lots.single().cross?.fullName)
        // The same foreign-key helper supplies the two picker choices and all three conflict labels.
        val crossChoice = BreedingForms.referenceId(lot.data, "crossId")
        val pollenChoice = BreedingForms.referenceId(cross.data, "pollenId")
        assertEquals("Alpha × Beta", book.lotCrossOptions.firstOrNull { it.raw.key.id == crossChoice }?.fullName)
        assertEquals("South window", book.storedPollen(cross).firstOrNull { it.raw.key.id == pollenChoice }?.from?.label)
        val germination = buildJsonObject { put("SeedLotId", lotId.uppercase()) }
        assertEquals("Hoya", book.lots.firstOrNull { it.raw.key.id == BreedingForms.referenceId(germination, "seedLotId") }?.title)
        val mine = JsonObject(breedingFields(SeedRecordKind.Lot, lot.data) + ("note" to JsonPrimitive("Only my note")))
        val edit = BreedingEditRules.save(SeedRecordKind.Lot, lot, lot, lotId, mine, book, null, ctx, day,
            CollectionRole.Editor, EditAnswers()).single() as RecordWrite.Edit
        val saved = lot.editToSave(edit.edits)
        assertEquals(JsonPrimitive(crossId.uppercase()), saved.data["CrossId"])
        assertFalse("crossId" in saved.data)
        assertEquals(JsonPrimitive(pollenId.uppercase()), cross.data["PollenId"])
    }

    private fun repair(replacement: JsonElement): RawRecord {
        val mine = JsonObject(breedingFields(SeedRecordKind.Cross, old.data) + ("podsSet" to replacement))
        val w = BreedingEditRules.save(SeedRecordKind.Cross, old, old, crossId, mine, pages(old), null, ctx, day,
            CollectionRole.Editor, EditAnswers()).single() as RecordWrite.Edit
        return old.editToSave(w.edits)
    }

    @Test fun saveReplacesAnUnreadablePodCountAndPreservesTheUnknownObject() {
        val saved = repair(JsonPrimitive(2))
        assertEquals(JsonPrimitive(2), saved.data["podsSet"])
        assertEquals(old.data["future"], saved.data["future"])
    }

    @Test fun saveExplicitlyClearsAnUnreadablePodCountAndPreservesTheUnknownObject() {
        val saved = repair(JsonNull)
        assertEquals(JsonNull, saved.data["podsSet"])
        assertEquals(old.data["future"], saved.data["future"])
    }

    @Test fun anOldBadCountDoesNotAllowSavingAnInvalidNewCount() {
        assertFailsWith<InvalidBreedingFields> { repair(JsonPrimitive(-1)) }
        assertEquals(JsonPrimitive("?"), old.data["podsSet"])
    }
}
