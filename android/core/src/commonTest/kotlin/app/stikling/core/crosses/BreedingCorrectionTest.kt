package app.stikling.core.crosses

import app.stikling.core.compare.CrossComparison
import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BreedingCorrectionTest {
    private val today = LocalDate(2026, 12, 29)
    private fun id(n: Int) = "df000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-12-29T11:00:00Z"), TimeZone.UTC, null) { id(99) }
    private fun row(kind: String, n: Int, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(ctx.space, kind, JsonObject(mapOf("id" to JsonPrimitive(id(n))) + fields).toString())
    private fun change(row: RawRecord, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(ctx.space, row.key.kind, JsonObject(row.data + fields).toString())
    private val cross = row("crosses", 1, "podParentName" to JsonPrimitive("Red"), "pollenParentName" to JsonPrimitive("Blue"),
        "pollinatedOn" to JsonPrimitive("2026-12-20"), "seedAmount" to JsonPrimitive(3))
    private fun pages(rows: List<RawRecord>) = BreedingPages(ctx.space, rows, ctx.zone, "da", CollectionRole.Editor)
    private fun editAmount(answers: EditAnswers): List<RecordWrite> {
        val deleted = change(cross, "deletedAt" to JsonPrimitive("2026-12-30T01:00:00Z"), "DeletedAt" to JsonNull,
            "future" to buildJsonObject { put("x", 7) })
        val fields = JsonObject(breedingFields(SeedRecordKind.Cross, cross.data) + ("seedAmount" to JsonPrimitive("7,5")))
        return BreedingEditRules.save(SeedRecordKind.Cross, cross, deleted, cross.key.id, fields, pages(listOf(deleted)),
            null, ctx, today, CollectionRole.Editor, answers)
    }

    @Test fun theBookOnlyOffersRowsThatAreLiveToBothReaders() {
        val stamp = JsonPrimitive("2026-12-29T01:00:00Z")
        for ((exact, last) in listOf(stamp to JsonNull, JsonNull to stamp, JsonNull to JsonNull)) {
            val fields = arrayOf("deletedAt" to exact, "DeletedAt" to last)
            val book = pages(listOf(change(cross, *fields), row("seedLots", 2, *fields), row("pollen", 3, *fields)))
            val count = if (exact == JsonNull && last == JsonNull) 1 else 0
            assertEquals(count, book.crosses.size)
            assertEquals(count, book.lotCrossOptions.size)
            assertEquals(count, book.lots.size)
            assertEquals(count, book.pollen.size)
        }
    }

    @Test fun quickActionsCannotResurrectALotOrCrossDeletedToSync() {
        val stamps = arrayOf("deletedAt" to JsonPrimitive("2026-12-29T01:00:00Z"), "DeletedAt" to JsonNull)
        val lot = row("seedLots", 5, "genus" to JsonPrimitive("Hoya"), *stamps)
        val deleted = change(cross, *stamps)
        assertFails { BreedingForms.setOutcome(deleted, true, ctx, CollectionRole.Editor) }
        assertFails { BreedingForms.setUsedUp(lot, true, today, ctx, CollectionRole.Editor) }
        assertFails { BreedingForms.addTest(lot, today, 3, 2, null, ctx, CollectionRole.Editor) }
    }

    @Test fun seedlingCardsKeepEachRowsDateStagePhotoAndCountWithoutShowingAReferenceAsItsCover() {
        val batch = row("propagations", 10, "nickname" to JsonPrimitive("Twins"), "type" to JsonPrimitive("Seed"),
            "initialCount" to JsonPrimitive(9), "splitOffCount" to JsonPrimitive(2), "pottedUpCount" to JsonPrimitive(1),
            "stage" to JsonPrimitive("Rooting"), "startedOn" to JsonPrimitive("2026-03-08"), "coverPhotoId" to JsonPrimitive(id(21)))
        val plant = row("plants", 11, "nickname" to JsonPrimitive("Twins"), "count" to JsonPrimitive(4),
            "acquiredOn" to JsonPrimitive("2026-05-04"), "livesElsewhere" to JsonPrimitive(true), "livesWith" to JsonPrimitive("Jo"),
            "coverPhotoId" to JsonPrimitive(id(22)))
        val shots = listOf(row("photos", 21, "subjectId" to JsonPrimitive(id(10))), row("photos", 22,
            "subjectId" to JsonPrimitive(id(11)), "isReference" to JsonPrimitive(true)))
        val book = BreedingPages(ctx.space, listOf(batch, plant), ctx.zone, "en", CollectionRole.Viewer, shots)
        val a = book.childCard(batch); val b = book.childCard(plant)
        assertEquals(a.name, b.name); assertNotEquals(a.href, b.href)
        assertEquals("StageGerminating", a.status); assertEquals("2026-03-08", a.day)
        assertEquals(7, a.count); assertEquals(6, a.left); assertEquals(id(21), a.photo)
        assertEquals("StatusLivesWith", b.status); assertEquals("Jo", b.owner)
        assertEquals(4, b.count); assertNull(b.left); assertEquals("2026-05-04", b.day); assertNull(b.photo)
    }

    @Test fun theSellerOpeningTextIsTheLabelThatWasDisplayedNotTheStaleSourceStoredBesideTheId() {
        val lot = row("seedLots", 5, "genus" to JsonPrimitive("Hoya"), "source" to JsonPrimitive("old receipt"),
            "sellerId" to JsonPrimitive(id(3)))
        val mine = JsonObject(breedingFields(SeedRecordKind.Lot, lot.data) + mapOf(
            "source" to JsonPrimitive("East Window "), "sellerId" to JsonNull, "note" to JsonPrimitive("Keep")))
        val sellers = listOf(row("sellers", 2, "name" to JsonPrimitive("East Window")),
            row("sellers", 3, "name" to JsonPrimitive("Renamed since opening")))
        val edit = BreedingEditRules.save(SeedRecordKind.Lot, lot, lot, lot.key.id, mine, pages(sellers + lot), null,
            ctx, today, CollectionRole.Editor, EditAnswers(), sourceAtOpen = "East Window").single() as RecordWrite.Edit
        val saved = lot.editToSave(edit.edits)
        assertEquals(JsonPrimitive(id(3)), saved.data["sellerId"])
        assertEquals(JsonPrimitive("Renamed since opening"), saved.data["source"])
    }

    @Test fun changingAQuantityIsNotPermissionToUndoASyncDeletion() {
        assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { editAmount(EditAnswers()) }.question)
    }

    @Test fun explicitRestorationKeepsTheNewerExtensionAndPassesTheExactDeletionClock() {
        val saved = assertIs<RecordWrite.New>(editAmount(EditAnswers(bringBack = true)).single()).record
        assertEquals(JsonNull, saved.data["deletedAt"])
        assertEquals(JsonNull, saved.data["DeletedAt"])
        assertEquals(JsonPrimitive(7.5), saved.data["seedAmount"])
        assertEquals(buildJsonObject { put("x", 7) }, saved.data["future"])
        assertTrue(Instant.parse(saved.data.getValue("updatedAt").jsonPrimitive.content) > Instant.parse("2026-12-30T01:00:00Z"))
    }

    @Test fun aPairWithAnUnreadablePodCountKeepsBothCrossesAndDoesNotInventZero() {
        val other = change(cross, "id" to JsonPrimitive(id(2)), "podsSet" to JsonPrimitive(0))
        val bad = change(cross, "podsSet" to JsonPrimitive("?"))
        val history = CrossComparison(ctx.space, listOf(other, bad), ctx.zone, "da", CollectionRole.Viewer)
        val rows = assertNotNull(history.pair(cross.key.id)).rows.associateBy { it.id }
        assertEquals(setOf(id(1), id(2)), rows.keys)
        assertEquals(0, rows.getValue(id(2)).pods)
        assertNull(rows.getValue(id(1)).pods)
        assertTrue(rows.getValue(id(1)).unreadablePods)
        assertFalse(rows.getValue(id(2)).unreadablePods)
    }

    @Test fun retypingTheOpeningSourcePreservesTheNewerLotChoiceEvenWithTwoIdenticalSellerNames() {
        val sellers = listOf(2, 3, 4).map { n -> row("sellers", n, "name" to JsonPrimitive("Green"),
            "createdAt" to JsonPrimitive("2026-12-0" + n + "T12:00:00Z")) }
        for (crossed in listOf(false, true)) for (newerId in listOf(3, 4)) {
            val lot = row("seedLots", 5, "genus" to JsonPrimitive("Hoya"), "source" to JsonPrimitive("Green"),
                "sellerId" to JsonPrimitive(id(3)), "crossId" to if (crossed) JsonPrimitive(id(1)) else JsonNull)
            val latest = change(lot, "sellerId" to JsonPrimitive(id(newerId)), "future" to JsonPrimitive(42))
            // The input clears sellerId when its text is changed; 'Gree' then 'Green ' is not a new seller.
            val mine = JsonObject(breedingFields(SeedRecordKind.Lot, lot.data) + mapOf(
                "sellerId" to JsonNull, "source" to JsonPrimitive("Green "), "note" to JsonPrimitive("Saved")))
            val writes = BreedingEditRules.save(SeedRecordKind.Lot, lot, latest, lot.key.id, mine, pages(sellers + latest),
                null, ctx, today, CollectionRole.Editor, EditAnswers())
            val saved = latest.editToSave(assertIs<RecordWrite.Edit>(writes.single()).edits)
            assertEquals(JsonPrimitive(id(newerId)), saved.data["sellerId"])
            assertEquals(JsonPrimitive("Saved"), saved.data["note"])
            assertEquals(JsonPrimitive(42), saved.data["future"])
        }
    }
}
