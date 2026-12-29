package app.stikling.core.imports

import app.stikling.core.rooms.PlaceWrites
import app.stikling.core.fields.OwnFieldsPageLoader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ImportRecoveryTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-import")
    private var serial = 0
    private val ctx = WriteContext(space, Instant.parse("2026-10-14T12:00:00Z"), TimeZone.UTC, null) {
        "a0000000-0000-4000-8000-" + (++serial).toString().padStart(12, '0')
    }
    private val later = ctx.copy(now=Instant.parse("2026-10-14T13:00:00Z"))

    private fun importRows(): ImportChanges {
        val sheet=ImportSheet.read("Name;Room\nSynthetic Basil;Bench\nSynthetic Mint;Bench")
        val data=ImportPageLoader.snapshot(ctx,ImportKind.Plants,listOf("en-US"),emptyList(),emptyList())
        val columns=ImportColumns.suggest(ImportKind.Plants,sheet,data.definitions,DateOrder.DayFirst,LocalDate(2026,10,14),false)
        return ImportActions.prepare(data,sheet,columns,DateOrder.DayFirst,
            setOf(sheet.rowId(ImportKind.Plants,0),sheet.rowId(ImportKind.Plants,1)),ctx,CollectionRole.Editor)
    }
    private fun changed(row:RawRecord, field:String, value:String) =
        row.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field(field)),JsonPrimitive(value))))
    private fun restart(j:ImportJournal)=ImportJournal.decode(space,j.encode())
    private fun undo(receipt:ImportChanges,rows:List<RawRecord>)=ImportReview.undo(receipt,rows,later,CollectionRole.Editor,false)

    @Test fun laterReferencesInListsAndMapKeysBlockTheWholeUndo() {
        val receipt = importRows()
        val id = receipt.added.first().uppercase()
        for (reference in listOf("""[{"subjectId":"$id"}]""", """{"$id":true}""")) {
            val child = RawRecord.read(space, "photos",
                """{"id":"a0000000-0000-4000-8000-000000000099","futureField":$reference}""")
            val rows = receipt.records + child
            assertFalse(ImportJournal.mayUndo(receipt, rows, later.zone))
            assertFailsWith<IllegalArgumentException> { undo(receipt, rows) }
        }
    }

    @Test fun renamedImportedRoomCannotBeDeletedByUndo() {
        val receipt=importRows();val room=receipt.records.single{it.key.kind=="places"}
        val renamed=changed(room,"name","Newer room")
        val rows=receipt.records.map{if(it.key==room.key)renamed else it}
        assertFalse(ImportJournal.mayUndo(receipt,rows,later.zone))
        assertFailsWith<IllegalArgumentException>{undo(receipt,rows)}
        assertEquals("Newer room",rows.single{it.key==room.key}.data["name"]?.jsonPrimitive?.content)
    }

    @Test fun emptyShelfCreatedAfterImportCannotBeDeletedByUndo() {
        val receipt=importRows();val room=receipt.records.single{it.key.kind=="places"}
        val shelf=RawRecord.read(space,"places",buildJsonObject{
            put("id","a0000000-0000-4000-8000-000000000099");put("name","New empty shelf");put("RoomId",room.key.id)
        }.toString())
        val rows=receipt.records+shelf
        assertFalse(ImportJournal.mayUndo(receipt,rows,later.zone))
        assertFailsWith<IllegalArgumentException>{undo(receipt,rows)}
        assertTrue(shelf in rows)
    }

    @Test fun shelfInLaterMergedRoomCannotBeDeletedByUndo() {
        val receipt=importRows()
        val imported=receipt.records.single{it.key.kind=="places"}
        val room=PlaceWrites(listOf(imported),CollectionRole.Editor,later).add("Later room",null)
        val beforeShelf=listOf(imported)+room.writes
        val shelf=PlaceWrites(beforeShelf,CollectionRole.Editor,later).add("New empty shelf",room.id)
        val beforeMerge=beforeShelf+shelf.writes
        val merged=PlaceWrites(beforeMerge,CollectionRole.Editor,later).rename(room.id,"Bench")
        val after=(beforeMerge.associateBy{it.key}+merged.associateBy{it.key})
        val shelfKey=shelf.writes.single().key
        // This is a legitimate later room merge: the canonical target and the shelf's
        // raw parent are both unchanged. The shelf was never owned by the import.
        assertEquals(imported,after[imported.key])
        assertEquals(shelf.writes.single(),after[shelfKey])
        assertEquals(room.id,after.getValue(shelfKey).data["roomId"]?.jsonPrimitive?.content)
        val rows=receipt.records.filter{it.key.kind!="places"}+after.values
        val outcome=runCatching{undo(receipt,rows)}
        val lostShelf=outcome.getOrNull()?.records?.any{it.key==shelfKey && it.isDeleted()}
        assertTrue(outcome.isFailure,"Unsafe undo planned deletion of the later shelf: $lostShelf")
        assertFalse(ImportJournal.mayUndo(receipt,rows,later.zone))
    }

    @Test fun independentLaterRoomAndShelfDoNotBlockUndo() {
        val receipt=importRows()
        val imported=receipt.records.single{it.key.kind=="places"}
        val room=PlaceWrites(listOf(imported),CollectionRole.Editor,later).add("Later room",null)
        val shelf=PlaceWrites(listOf(imported)+room.writes,CollectionRole.Editor,later).add("New empty shelf",room.id)
        val rows=receipt.records+room.writes+shelf.writes
        assertTrue(ImportJournal.mayUndo(receipt,rows,later.zone))
        val undone=undo(receipt,rows)
        assertTrue(undone.records.any{it.key==imported.key && it.isDeleted()})
        assertFalse(undone.records.any{it.key in (room.writes+shelf.writes).map{row->row.key}})
    }

    @Test fun completedImportRecoversCountAfterLaterPlantEdit() {
        val receipt=importRows(); val plant=receipt.records.first{it.key.kind=="plants"}
        val rows=receipt.records.map{if(it.key==plant.key)changed(it,"nickname","Newer plant") else it}
        for(phase in listOf(ImportPhase.Imported,ImportPhase.Adding)){
            val journal=restart(ImportJournal(receipt,phase))
            assertEquals(ImportRecovery.Imported,journal.recover(rows))
            assertEquals(2,journal.receipt.added.size)
            assertFalse(ImportJournal.mayUndo(journal.receipt,rows,later.zone))
        }
    }

    @Test fun completedUndoKeepsCountAcrossRestartsIncludingCommitWindow() {
        val receipt=importRows()
        val reversal=undo(receipt,receipt.records)
        val rows=(receipt.records.associateBy{it.key}+reversal.records.associateBy{it.key}).values.toList()
        assertTrue(rows.filter{it.key.kind=="plants"}.all{it.isDeleted()})
        for(journal in listOf(ImportJournal(receipt,ImportPhase.Undone),ImportJournal(receipt,ImportPhase.Undoing,reversal))){
            val restored=restart(journal)
            assertEquals(ImportRecovery.Undone,restored.recover(rows))
            assertEquals(2,restored.receipt.added.size)
        }
        assertEquals(ImportRecovery.Imported,restart(ImportJournal(receipt,ImportPhase.Undoing,reversal)).recover(receipt.records))
    }

    @Test fun unfinishedOrAmbiguousIntentIsNotReportedAsZeroImported() {
        val receipt=importRows();val pending=restart(ImportJournal(receipt))
        assertEquals(ImportRecovery.NotWritten,pending.recover(emptyList()))
        assertEquals(ImportRecovery.UnknownAdd,pending.recover(receipt.records.take(1)))
        val reversal=undo(receipt,receipt.records)
        val mixed=(receipt.records.associateBy{it.key}+reversal.records.take(1).associateBy{it.key}).values.toList()
        assertEquals(ImportRecovery.UnknownUndo,restart(ImportJournal(receipt,ImportPhase.Undoing,reversal)).recover(mixed))
    }

    @Test fun completedImportCannotClaimSuccessOnAReopenedEmptyCollection() {
        val receipt = importRows()
        val finished = restart(ImportJournal(receipt, ImportPhase.Imported))
        assertEquals(ImportRecovery.UnknownAdd, finished.recover(emptyList()))
        assertEquals(ImportRecovery.UnknownAdd, finished.recover(receipt.records.filter { it.key.kind == "places" }))
        // A genuine later edit or ordinary deletion is not an interrupted import.
        assertEquals(ImportRecovery.Imported, finished.recover(receipt.records))
        val reversed = undo(receipt, receipt.records)
        val undone = restart(ImportJournal(receipt, ImportPhase.Undone))
        assertEquals(ImportRecovery.UnknownUndo, undone.recover(emptyList()))
        assertEquals(ImportRecovery.Undone, undone.recover((receipt.records.associateBy { it.key } +
            reversed.records.associateBy { it.key }).values.toList()))
    }

    @Test fun undoAfterAnotherPlantUsesNewFieldLeavesItsValueVisible() {
        val sheet = ImportSheet.read("Name;Batch note\nSynthetic basil;First")
        val unrelated = RawRecord.read(space, "plants",
            """{"id":"a0000000-0000-4000-8000-000000000099","nickname":"Existing plant"}""")
        val data = ImportPageLoader.snapshot(ctx, ImportKind.Plants, listOf("en-US"), listOf(unrelated), emptyList())
        val columns = ImportColumns.suggest(ImportKind.Plants, sheet, data.definitions, DateOrder.DayFirst,
            LocalDate(2026,10,14), false)
        val receipt = ImportActions.prepare(data, sheet, columns, DateOrder.DayFirst,
            setOf(sheet.rowId(ImportKind.Plants, 0)), ctx, CollectionRole.Editor)
        val field = receipt.records.single { it.key.kind == "ownFields" }
        val newer = unrelated.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("ownFields")),
            buildJsonObject { put(field.key.id.uppercase(), "Another plant's later note") })))
        val rows = receipt.records + newer
        val reopened = restart(ImportJournal(receipt, ImportPhase.Imported))
        val before = OwnFieldsPageLoader.rows(space, listOf(field), listOf(newer), later.zone, false)
        assertEquals(1, before.single().uses)
        assertEquals(ImportRecovery.Imported, reopened.recover(rows))
        assertFalse(ImportJournal.mayUndo(reopened.receipt, rows, later.zone))
        assertFailsWith<IllegalArgumentException>{undo(reopened.receipt,rows)}
        assertEquals(before, OwnFieldsPageLoader.rows(space, listOf(field), listOf(newer), later.zone, false))
        assertEquals("Another plant's later note", newer.data["ownFields"]?.jsonObject?.values?.single()?.jsonPrimitive?.content)
        // The guard is specific to references to this field, not arbitrary later plants.
        assertTrue(ImportJournal.mayUndo(reopened.receipt, receipt.records + unrelated, later.zone))
    }
}
