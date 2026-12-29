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

class BreedingLotSellerIdentityTest {
    private fun id(n: Int) = "fa000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val now = Instant.parse("2026-12-21T11:00:00Z")
    private val ctx = WriteContext(MainSpaces.collection, now, TimeZone.UTC, null) { id(99) }
    private fun row(kind: String, n: Int, block: JsonObjectBuilder.() -> Unit) =
        RawRecord.read(ctx.space, kind, buildJsonObject { put("id", id(n)); block() }.toString())
    private fun lot(seller: Int, crossed: Boolean) = row("seedLots", 1) {
        put("genus", "Hoya"); put("source", "Green"); put("sellerId", id(seller))
        if (crossed) put("crossId", id(7))
    }
    private fun seller(n: Int) = row("sellers", n) {
        put("name", "Green"); put("createdAt", "2026-12-" + n.toString().padStart(2, '0') + "T12:00:00Z")
    }
    private fun saveNote(opened: RawRecord, stored: RawRecord, sellers: List<RawRecord>): RawRecord {
        val pages = BreedingPages(ctx.space, sellers + stored, ctx.zone, "da", CollectionRole.Editor)
        val kind = SeedRecordKind.Lot
        val mine = JsonObject(breedingFields(kind, opened.data) + ("note" to JsonPrimitive("Just a note")))
        val writes = BreedingEditRules.save(kind, opened, stored, stored.key.id, mine, pages, null, ctx,
            LocalDate(2026, 12, 21), CollectionRole.Editor, EditAnswers())
        assertEquals(1, writes.size, "Changing the note must not invent a seller")
        return stored.editToSave((writes.single() as RecordWrite.Edit).edits)
    }

    @Test fun changingOnlyANoteKeepsTheSellerIdThatArrivedWhileTheFormWasOpenEvenWithDuplicateNames() {
        val opened = lot(2, true)
        val remote = lot(3, true)
        val saved = saveNote(opened, remote, listOf(seller(2), seller(3)))
        assertEquals(JsonPrimitive("Just a note"), saved.data["note"])
        assertEquals(JsonPrimitive(id(3)), saved.data["sellerId"])
    }

    @Test fun aSellerThatHasNotSyncedYetIsNotLostOrRecreatedWhenEditingALot() {
        for (crossed in listOf(true, false)) {
            val row = lot(3, crossed)
            val saved = saveNote(row, row, emptyList())
            assertEquals(row.data["sellerId"], saved.data["sellerId"])
            assertEquals(row.data["source"], saved.data["source"])
        }
    }
}
