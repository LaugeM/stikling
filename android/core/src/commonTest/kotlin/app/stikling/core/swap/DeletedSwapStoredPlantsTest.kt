package app.stikling.core.swap

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*
import kotlin.time.Instant

class DeletedSwapStoredPlantsTest {
    @Test fun convertingTheOldTagMustNotRestoreAPlantThatSyncHasDeleted() = runTest {
        val removed = plant(1, """"nickname":"Gone","tags":["For swap"],"deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null""")
        val kept = plant(2, """"nickname":"Offered","tags":["For swap"],"future":[3]""")
        val current = listOf(removed, kept)
        // The freshly opened conversion panel, its candidates re-read at the button, and the same write as TransferSession.
        val shown = swapList(*current.toTypedArray())
        val fresh = swapList(*current.toTypedArray())
        assertEquals(shown.tagged, fresh.tagged)
        val ctx = WriteContext(kept.key.space, Instant.parse("2026-01-02T10:00:00Z"), TimeZone.UTC, null) { error("new id") }
        val saved = current.associateBy { it.key }.toMutableMap()
        for (change in PlantActionWrites.setSpare(fresh.tagged, "UpForSwap", CollectionRole.Editor, ctx)) {
            val edit = change as RecordWrite.Edit
            val row: RawRecord = saved.getValue(edit.key)
            val write = EditBase.of(row, row, EditAnswers(), ctx).writes(listOf(edit), ctx).single() as RecordWrite.Edit
            saved[edit.key] = row.editToSave(write.edits)
        }
        assertEquals(removed.json, saved.getValue(removed.key).json, "Offering is not consent to restore a deletion")
        assertNotEquals(JsonNull, saved.getValue(removed.key).data["deletedAt"])
        assertEquals(JsonPrimitive("UpForSwap"), saved.getValue(kept.key).data.webField("spare"))
        assertEquals(kept.data["future"], saved.getValue(kept.key).data["future"])
    }
}
