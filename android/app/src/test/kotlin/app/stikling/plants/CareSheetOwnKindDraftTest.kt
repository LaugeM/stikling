package app.stikling.plants

import app.stikling.core.care.CareKind
import app.stikling.core.care.OwnCareKindWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CareSheetOwnKindDraftTest {
    private val today = LocalDate(2026, 3, 4)
    private val first = CareForm("Fertilised", CareKind.Fertilised, day = today, water = "7,5", notes = "Seed tray", danish = true)
    private fun restored(draft: CareForm): CareForm = Json.decodeFromString(Json.encodeToString(draft))

    @Test fun cancellingARestoredAddKeepsNumbersNotesAndTheOriginalChoiceAndReplayKey() {
        val adding = first.copy(addingKind = NewCareKind("Fine mist", CareKind.Watered, true))
        val back = restored(adding)
        assertEquals(adding, back)
        assertFalse(back.ready)
        val cancelled = back.copy(addingKind = null)
        assertEquals(first, cancelled)
        assertEquals(first.submissionTicket("opening"), cancelled.submissionTicket("opening"))
        assertEquals("7.5", cancelled.entry(today).waterLitres)
    }

    @Test fun matchingAnExistingKindSelectsItsStoredUseAndNeverLogsTheUnfinishedDraft() {
        val draft = restored(first.copy(addingKind = NewCareKind("  mIST ", CareKind.Watered, false)))
        val fields = requireNotNull(draft.addingKind)
        val space = RecordSpace(RecordOwner.Collection, "test")
        val existing = RawRecord.read(space, "ownCareKinds", """{"id":"00000000-0000-4000-8000-000000000057","name":"Mist","countsAs":"Fertilised"}""")
        val ctx = WriteContext(space, Instant.parse("2026-03-04T10:00:00Z"), TimeZone.UTC, null) { error("No new id") }
        val (writes, kind) = OwnCareKindWrites(ctx, CollectionRole.Editor)
            .forCareSheet(listOf(existing), fields.name, fields.countsAs, fields.onHistory)
        assertTrue(writes.isEmpty())
        val picked = restored(draft.pick(kind))
        assertTrue(picked.ready && picked.isOwn && picked.takesProducts)
        assertNull(picked.addingKind)
        val entry = picked.entry(today)
        assertEquals(existing.key.id, entry.ownKindId)
        assertEquals("Mist", entry.ownKindName)
        assertEquals(CareKind.Fertilised, entry.kind)
        assertEquals("Seed tray", entry.notes)
        assertEquals("7.5", entry.waterLitres)
        assertEquals(first.day, entry.occurredOn)
    }
}
