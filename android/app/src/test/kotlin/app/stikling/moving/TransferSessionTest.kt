package app.stikling.moving

import app.stikling.core.settings.DateStyle
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.compare.allowedCover
import app.stikling.compare.readFriendResponse
import app.stikling.core.compare.CompareSpare
import app.stikling.core.fields.OwnFieldsPageLoader
import kotlinx.datetime.TimeZone
import app.stikling.core.imports.*
import app.stikling.core.moving.*
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.imports.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TransferSessionTest {
    private val store=MemoryRecordStore()
    private var allow=true
    private var notified=0
    private val dst=MainSpaces.collection
    private val roomId="12345678-1000-4000-8000-000000000001"
    private val plantId="12345678-1000-4000-8000-000000000002"
    private fun session(role:CollectionRole?=null)=TransferSession(store,if(role==null)ActiveRecords() else ActiveRecords(login=Login("synthetic"),role=role),
        "en",PlantDictionary.Empty,{allow},{notified++})
    private fun rec(type:String,id:String,vararg fields:Pair<String,String>)=RawRecord.read(dst,type,buildJsonObject {
        put("id",id);fields.forEach{put(it.first,it.second)}
    }.toString())
    private class SyntheticFile(var text: String? = null) : ReceiptFile {
        override fun load() = text
        override fun save(text: String) { this.text = text }
        override fun clear() { text = null }
    }

    @Test fun aReceiptThatDidNotReachDiskStopsTheTransaction() = runBlocking {
        val missing = object : ReceiptFile {
            override fun save(text: String) = Unit
            override fun load(): String? = null
            override fun clear() = Unit
        }
        val s = session()
        val kind = ImportKind.Plants
        val plan = s.planImport(s.importing(kind),"Name\nMint",true,"",DateOrder.DayFirst,true)
        val checkpoint = ImportCheckpoint(missing,SyntheticFile())
        assertTrue(runCatching {
            s.add(kind,plan.sheet,plan.matches,plan.dates.order,plan.rows) {
                checkpoint.begin(ImportJournal(it).encode())
            }
        }.isFailure)
        assertTrue(store.list(dst,"plants").isEmpty())
    }

    @Test fun pickedAndPastedTextReportStorageFailureSeparatelyFromReadFailure() {
        val full = object : ReceiptFile {
            override fun save(text: String) = throw java.io.IOException("No space left")
            override fun load(): String? = null
            override fun clear() = Unit
        }
        assertEquals("Import.CantSave", full.storeSource("Name\nMint"))
        assertNull(SyntheticFile().storeSource("Name\nMint"))
    }

    @Test fun undoKeepsRoomsAndSpotsUsedByLaterRecords() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val plan = s.planImport(s.importing(kind),"Name;Room\nMint;Hall / Shelf",true,"",DateOrder.DayFirst,true)
        val added = s.add(kind,plan.sheet,plan.matches,plan.dates.order,plan.rows) {}
        val places = added.records.filter { it.key.kind == "places" }
        assertEquals(2, places.size)
        val journal = ImportJournal(added)
        for (place in places) {
            for (table in listOf("growLights","placeReadings","careIntervals")) {
                store.saveLocal(listOf(rec(table,plantId,"placeId" to place.key.id)))
                assertFalse(s.restoreImport(journal).second)
                assertTrue(runCatching { s.undo(added) }.isFailure)
                assertEquals(place,store.find(place.key))
                store.saveLocal(listOf(rec(table,plantId,"placeId" to roomId)))
                assertTrue(s.restoreImport(journal).second)
            }
        }
    }

    @Test fun failedOrMissingDraftNeverRestoresDefaultSelections() {
        val full = object : ReceiptFile {
            override fun save(text: String) = throw java.io.IOException()
            override fun load(): String = throw java.io.IOException()
            override fun clear() = Unit
        }
        assertEquals(LostDraft, full.saveDraft("selected", "key"))
        assertEquals(LostDraft, full.restoreDraft("key", "key"))
        assertEquals(LostDraft, SyntheticFile().restoreDraft("key", "key"))
        assertEquals(LostDraft, SyntheticFile("old").restoreDraft(LostDraft, "key"))
    }

    @Test fun emptyDocumentsAndLargeSheetsHaveExplicitErrors() {
        assertEquals("Account.ImportNoPlantsInFile", pickedSheetError("", true))
        assertEquals("Tidy.ImportNoRowsInFile", pickedSheetError(" \n", false))
        for (text in listOf("x;".repeat(100)+"x", "x\n".repeat(2001))) {
            assertEquals("SheetLimit", runCatching { readPhoneSheet(text,true) }.exceptionOrNull()?.message)
        }
        assertEquals("a;b", readPhoneSheet("Name;Acquired\n\"a;b\";20/12/2026",true).rows.single().first())
    }

    @Test fun deletionHiddenFromWebCannotPassTheImportLockOrBeChangedByUndo() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val source = "Kaldenavn;Mærke\nÆble;Blå"
        val at = "2026-10-14T11:59:00Z"
        fun field(exact: String?) = RawRecord.read(dst, "ownFields", buildJsonObject {
            put("id", roomId); put("name", "Mærke"); put("kind", "Choice")
            put("choices", buildJsonArray { add("Rød"); add("Grøn") }); put("updatedAt", at)
            put("deletedAt", JsonPrimitive(exact)); put("DeletedAt", JsonNull)
        }.toString())
        suspend fun plan(custom: String) = s.planImport(s.importing(kind), source, true, custom, DateOrder.DayFirst, true)
        store.saveLocal(listOf(field(null)))
        val approved = plan("")
        val custom = JsonArray(approved.matches.map(::encodeMatch)).toString()
        val gone = field(at)
        store.saveLocal(listOf(gone))
        val receipt = SyntheticFile()
        assertTrue(runCatching {
            s.add(kind, approved.sheet, approved.matches, approved.dates.order, approved.rows) { receipt.save(ImportJournal(it).encode()) }
        }.isFailure)
        assertNull(receipt.text)
        assertTrue(store.list(dst, "plants").isEmpty())
        assertEquals(0, notified)
        val fresh = plan(custom)
        assertNotEquals(approved.stamp, fresh.stamp)
        assertEquals(Column.AboutLine, fresh.matches.last().field)
        val saved = s.add(kind, fresh.sheet, fresh.matches, fresh.dates.order, fresh.rows) {}
        val plant = checkNotNull(store.find(saved.records.single { it.key.kind == "plants" }.key))
        assertEquals(JsonPrimitive("Mærke: Blå"), plant.data["notes"])
        assertEquals(gone, store.find(gone.key))
        s.undo(ImportJournal.decode(dst, ImportJournal(saved, ImportPhase.Imported).encode()).receipt)
        assertEquals(gone, store.find(gone.key))
    }

    @Test fun aRemovedDefinitionCannotBeReactivatedByAnOldImportApproval() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val source = "Kaldenavn;Mærke\nÆble;Blå"
        suspend fun plan(custom: String) = s.planImport(s.importing(kind), source, true, custom, DateOrder.DayFirst, true)
        val approved = plan("")
        val custom = JsonArray(approved.matches.map(::encodeMatch)).toString()
        val gone = RawRecord.read(dst, "ownFields",
            """{"id":"$roomId","name":"Mærke","kind":"Choice","choices":["Rød","Grøn"],"deletedAt":"2026-10-12T12:00:00Z"}""")
        store.saveLocal(listOf(gone))
        var receiptSaved = false
        assertTrue(runCatching {
            s.add(kind, approved.sheet, approved.matches, approved.dates.order, approved.rows) { receiptSaved = true }
        }.isFailure)
        assertFalse(receiptSaved)
        assertEquals(gone, store.find(gone.key))
        assertTrue(store.list(dst, "plants").isEmpty())
        assertEquals(0, notified)

        val fresh = plan(custom)
        assertNotEquals(approved.stamp, fresh.stamp)
        assertEquals(roomId, fresh.matches.last().own?.restoring?.id)
        val restoredDraft = plan(JsonArray(fresh.matches.map(::encodeMatch)).toString())
        assertEquals(fresh.stamp, restoredDraft.stamp)
        val saved = s.add(kind, fresh.sheet, fresh.matches, fresh.dates.order, fresh.rows) {}
        val field = checkNotNull(store.find(gone.key))
        assertEquals(listOf("Rød","Grøn","Blå"), field.data.getValue("choices").jsonArray.map { it.jsonPrimitive.content })
        val recovered = ImportJournal.decode(dst, ImportJournal(saved, ImportPhase.Imported).encode())
        s.undo(recovered.receipt)
        val removedAgain = checkNotNull(store.find(gone.key))
        assertTrue(removedAgain.isDeleted())
        assertEquals(gone.data["choices"], removedAgain.data["choices"])
        assertEquals(gone.data["kind"], removedAgain.data["kind"])
    }

    @Test fun syncedFieldMustBeReviewedEvenWithManuallyMatchedColumns() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val source = "Nickname;Mark\nMint;Blue"
        val first = s.planImport(s.importing(kind), source, true, "", DateOrder.DayFirst, true)
        val custom = JsonArray(first.matches.map(::encodeMatch)).toString()
        val approved = s.planImport(s.importing(kind), source, true, custom, DateOrder.DayFirst, true)
        val field = rec("ownFields", roomId, "name" to "Mark", "kind" to "Number")
        store.saveLocal(listOf(field))

        var receiptSaved = false
        assertTrue(runCatching {
            s.add(kind, approved.sheet, approved.matches, approved.dates.order, approved.rows) { receiptSaved = true }
        }.isFailure)
        assertFalse(receiptSaved)
        assertTrue(store.list(dst, "plants").isEmpty())
        assertEquals(0, notified)
        val refreshed = s.planImport(s.importing(kind), source, true, custom, DateOrder.DayFirst, true)
        assertNotEquals(approved.stamp, refreshed.stamp)
        assertEquals(roomId, refreshed.matches.last().own?.existingId)
        assertEquals("ProblemOwnNumber", refreshed.rows.single().problems.single().resource)
        val added = s.add(kind, refreshed.sheet, refreshed.matches, refreshed.dates.order, refreshed.rows) {}
        val plant = added.records.single { it.key.kind == "plants" }
        assertEquals("Mark: Blue", plant.data.getValue("notes").jsonPrimitive.content)
        assertEquals(field, store.find(field.key))
    }

    @Test fun changedParentWithIdenticalNameRequiresAnotherReview() = runBlocking {
        val s=session()
        val kind=ImportKind.Propagations
        suspend fun plan() = s.planImport(s.importing(kind),"Name;Parent\nCutting;Mint",true,"",DateOrder.DayFirst,true)
        store.saveLocal(listOf(rec("plants",plantId,"nickname" to "Mint")))
        val before=plan()
        store.saveLocal(listOf(rec("plants",plantId,"nickname" to "Old"),rec("plants",roomId,"nickname" to "Mint")))
        val after=plan()
        assertEquals(before.rows.single().parentName,after.rows.single().parentName)
        assertNotEquals(before.stamp,after.stamp)
        assertTrue(runCatching { s.add(kind,before.sheet,before.matches,before.dates.order,before.rows){} }.isFailure)
        assertTrue(store.list(dst,"propagations").isEmpty())
    }

    @Test fun laterReferencesPreventUndoEvenWhenTheSubjectIsUnchanged() = runBlocking {
        val s=session()
        for (kind in ImportKind.entries) {
            val plan=s.planImport(s.importing(kind),"Name\nMint",true,"",DateOrder.DayFirst,true)
            val added=s.add(kind,plan.sheet,plan.matches,plan.dates.order,plan.rows) {}
            val journal=ImportJournal(added,ImportPhase.Imported)
            assertTrue(journal.finishedOnEarlierVisit(0))
            assertFalse(journal.finishedOnEarlierVisit(3))
            assertFalse(ImportJournal(added).finishedOnEarlierVisit(0))
            assertEquals("Account.ImportUndoFailed",importResultError("Account.ImportUndoFailed",ImportRecovery.Imported))
            assertTrue(s.restoreImport(journal).second)
            for (table in listOf("photos","timeline","careLogs","propagations","measurements")) {
                val key = if (kind == ImportKind.Plants) plantId else roomId
                val child=rec(table,key,"parentPlantId" to added.added.single().uppercase())
                store.saveLocal(listOf(child))
                assertFalse(s.restoreImport(journal).second)
                assertTrue(runCatching { s.undo(added) }.isFailure)
                store.saveLocal(listOf(rec(table,key,"nickname" to "Unrelated")))
                assertTrue(s.restoreImport(journal).second)
            }
        }
    }

    @Test fun yearZeroCannotBeWrittenToAnEmptyRoom() = runBlocking {
        val s=session()
        store.saveLocal(listOf(rec("places",roomId,"name" to "Shelf")))
        val opened=s.moveRead()
        val form=MovingDayForm.start(opened.page).copy(day=LocalDate(0,1,1))
        assertFalse(form.ready(opened.page))
        assertTrue(runCatching { s.commitMove(opened.stamp,form) }.isFailure)
        assertEquals(0,notified)
    }

    @Test fun coldStartFindsCommittedBatchWithoutSavedNavigationAndRejectsDuplicateOrStaleReset() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val sheet = ImportSheet.read("Name;Room\nSynthetic mint;Synthetic room\nSynthetic cactus;Synthetic room")
        val data = s.importing(kind)
        val order = DateOrder.DayFirst
        val matches = ImportColumns.suggest(kind, sheet, data.definitions, order, LocalDate(2026,1,1), false)
        val preview = s.preview(data, sheet, matches, order)
        val disk = SyntheticFile()
        val original = ImportCheckpoint(disk, SyntheticFile())
        val stale = ImportCheckpoint(disk, SyntheticFile())
        assertNull(original.load()); assertNull(stale.load())
        // Abort before storage changes, after obtaining the receipt.
        assertTrue(runCatching {
            s.add(kind, sheet, matches, order, preview) { r ->
                original.begin(ImportJournal(r).encode()); error("synthetic process exit before commit")
            }
        }.isFailure)
        val afterAbort = ImportCheckpoint(disk, SyntheticFile())
        val pending = ImportJournal.decode(dst, checkNotNull(afterAbort.load()))
        assertEquals(ImportRecovery.NotWritten, s.restoreImport(pending).first)
        assertTrue(store.list(dst, "plants").isEmpty()); assertEquals(0, notified)
        afterAbort.clear()
        // The atomic batch succeeds, but no final "Imported" receipt or saved navigation bundle is written.
        val done = s.add(kind, sheet, matches, order, preview) { afterAbort.begin(ImportJournal(it).encode()) }
        val cold = ImportCheckpoint(disk, SyntheticFile())
        val recovered = ImportJournal.decode(dst, checkNotNull(cold.load()))
        assertEquals(ImportRecovery.Imported to true, session().restoreImport(recovered))
        assertEquals(done.added, recovered.receipt.added)
        assertEquals(2, store.list(dst, "plants").size)
        assertTrue(runCatching { stale.clear() }.isFailure)
        assertTrue(runCatching { stale.begin("second batch") }.isFailure)
        assertTrue(runCatching { s.add(kind, sheet, matches, order, preview) { stale.begin(ImportJournal(it).encode()) } }.isFailure)
        assertEquals(1, notified)
        val undo = session().undo(recovered.receipt) { cold.save(ImportJournal(recovered.receipt, ImportPhase.Undoing, it).encode()) }
        val afterUndo = ImportCheckpoint(disk, SyntheticFile())
        val restoredUndo = ImportJournal.decode(dst, checkNotNull(afterUndo.load()))
        assertEquals(ImportRecovery.Undone to false, session().restoreImport(restoredUndo))
        assertEquals(undo.records.map { it.key }, restoredUndo.reversal!!.records.map { it.key })
        assertEquals(2, notified)
    }

    @Test fun olderBundleIsAdoptedOnceAndNeverReplacesANewerReceipt() {
        val anchored = SyntheticFile()
        val legacy = SyntheticFile("old pending")
        val before = ImportCheckpoint(anchored, legacy)
        assertEquals("old pending", before.load())
        assertNull(legacy.text)
        before.save("verified result")
        assertEquals("verified result", ImportCheckpoint(anchored, SyntheticFile("stale draft")).load())
    }

    @Test fun changingAPlantWhileTheMoveIsOpenDoesNotOverwriteIt()=runBlocking{
        val s=session();val room=rec("places",roomId,"name" to "Shelf")
        val plant=rec("plants",plantId,"nickname" to "First","placeId" to roomId)
        store.saveLocal(listOf(room,plant));val opened=s.moveRead()
        val form=MovingDayForm.start(opened.page)
        val edited=rec("plants",plantId,"nickname" to "Second","placeId" to roomId,"futureExtension" to "kept")
        store.saveLocal(listOf(edited))
        assertTrue(runCatching{s.commitMove(opened.stamp,form)}.isFailure)
        assertEquals(edited,store.find(edited.key));assertEquals(0,notified)
    }
    @Test fun switchedCollectionIsCheckedAgainInWriteLock()=runBlocking{
        val s=session();store.saveLocal(listOf(rec("places",roomId,"name" to "Shelf")))
        val opened=s.moveRead();allow=false
        assertTrue(runCatching{s.commitMove(opened.stamp,MovingDayForm.start(opened.page))}.isFailure);assertEquals(0,notified)
    }
    @Test fun readersCannotOpenImportButCanCompare()=runBlocking{
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)){val s=session(role)
            assertTrue(runCatching{s.importing(ImportKind.Plants)}.isFailure)
            assertTrue(runCatching{s.moving()}.isFailure);assertFalse(s.comparing().mayEdit)}
    }
    @Test fun sameRowsCannotBeImportedAgainAndUndoKeepsNewerEdits()=runBlocking{
        val s=session();val kind=ImportKind.Plants;val sheet=ImportSheet.read("Name\nSynthetic Coleus")
        val data=s.importing(kind);val order=DateOrder.DayFirst;val matches=ImportColumns.suggest(kind,sheet,data.definitions,order,LocalDate(2026,1,1),false)
        val selected=s.preview(data,sheet,matches,order)
        val done=s.add(kind,sheet,matches,order,selected){}
        assertEquals(1,done.added.size)
        assertTrue(runCatching{s.add(kind,sheet,matches,order,selected){}}.isFailure)
        val saved=done.records.single { it.key.kind=="plants" }
        val newer=RawRecord.read(dst,"plants",JsonObject(saved.data+("nickname" to JsonPrimitive("Newer"))).toString())
        store.saveLocal(listOf(newer))
        assertTrue(runCatching{s.undo(done)}.isFailure);assertEquals(newer,store.find(newer.key));assertEquals(1,notified)
    }
    @Test fun publicPageReadsOnlyPublicFieldsAndRejectsUnsafeContact(){
        val text="""{"list":{"title":"Friend","plants":[{"name":"Ficus","genus":"Ficus","type":"Plant","spare":"UpForSwap","privateNoise":"ignored"}],"wishes":[],"wishlistShared":true,"swapContact":"file:///bad","unreadLines":["?"]}}"""
        val result=readFriendResponse(text)
        assertEquals("Friend",result.title);assertNull(result.contact);assertEquals(CompareSpare.UpForSwap,result.plants.single().spare)
        assertEquals(listOf("?"),result.unread)
    }
    @Test fun thumbnailsCanOnlyUseTheSamePublicPageAndId(){
        val id="10000000-0000-4000-8000-000000000001"
        val good="https://share.stikling.app/@aloe/photos/"+id+"/thumb"
        assertEquals(good,allowedCover("@aloe",id,good))
        assertNull(allowedCover("@other",id,good))
        assertNull(allowedCover("@aloe",id,good.replace("share.stikling.app","example.invalid")))
        assertNull(allowedCover("@aloe",id,good+"?redirect=x"))
    }

    @Test fun restoredImportAndUndoRetainCountsAndCannotRemoveRenamedRoom()=runBlocking{
        val s=session();val kind=ImportKind.Plants
        val sheet=ImportSheet.read("Name;Room\nSynthetic Ficus;Bench\nSynthetic Mint;Bench")
        val data=s.importing(kind);val order=DateOrder.DayFirst
        val matches=ImportColumns.suggest(kind,sheet,data.definitions,order,LocalDate(2026,1,1),false)
        val done=s.add(kind,sheet,matches,order,s.preview(data,sheet,matches,order)){}
        val room=done.records.single{it.key.kind=="places"}
        val newer=room.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("name")),JsonPrimitive("Renamed elsewhere"))))
        store.saveLocal(listOf(newer))
        val recovered=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Imported).encode())
        assertEquals(2,recovered.receipt.added.size)
        assertEquals(ImportRecovery.Imported to false,s.restoreImport(recovered))
        assertTrue(runCatching{s.undo(recovered.receipt)}.isFailure)
        assertEquals(newer,store.find(room.key))
        assertEquals(2,store.list(dst,"plants").size)
        assertEquals(1,notified)
        store.saveLocal(listOf(room))
        val reversed=s.undo(done)
        val interrupted=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Undoing,reversed).encode())
        assertEquals(2,interrupted.receipt.added.size)
        assertEquals(ImportRecovery.Undone to false,s.restoreImport(interrupted))
        val finished=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Undone).encode())
        assertEquals(2,finished.receipt.added.size)
        assertEquals(ImportRecovery.Undone to false,s.restoreImport(finished))
        assertEquals(2,notified)
    }

    @Test fun undoAfterFreshNavigationCannotEraseAnotherPlantsNewField() = runBlocking {
        val existing = rec("plants", plantId, "nickname" to "Pre-existing plant")
        store.saveLocal(listOf(existing))
        val s = session()
        val kind = ImportKind.Plants
        val sheet = ImportSheet.read("Name;Batch note\nSynthetic mint;Original")
        val data = s.importing(kind)
        val columns = ImportColumns.suggest(kind, sheet, data.definitions, DateOrder.DayFirst,
            LocalDate(2026,1,1), false)
        val added = s.add(kind, sheet, columns, DateOrder.DayFirst, s.preview(data,sheet,columns,DateOrder.DayFirst)){}
        val field = added.records.single { it.key.kind == "ownFields" }
        val newer = existing.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("ownFields")),
            buildJsonObject { put(field.key.id, "Later value") })))
        store.saveLocal(listOf(newer))
        val recovered = ImportJournal.decode(dst, ImportJournal(added, ImportPhase.Imported).encode())
        val fresh = session()
        val visible = OwnFieldsPageLoader(store, dst, TimeZone.UTC)
        assertEquals(2, visible.load(CollectionRole.Editor, false).single().uses)
        assertEquals(ImportRecovery.Imported to false, fresh.restoreImport(recovered))
        assertTrue(runCatching { fresh.undo(recovered.receipt) }.isFailure)
        assertEquals(1,notified)
        assertEquals(newer, store.find(newer.key))
        assertEquals(field, store.find(field.key))
        assertEquals(2, visible.load(CollectionRole.Editor,false).single().uses)
    }

    @Test fun finalizedReceiptWithNoRecordsCannotBeRestoredAsSuccessfulImport() = runBlocking {
        val s = session()
        val kind = ImportKind.Plants
        val sheet = ImportSheet.read("Name\nSynthetic aloe")
        val data = s.importing(kind)
        val columns = ImportColumns.suggest(kind, sheet, data.definitions, DateOrder.DayFirst,
            LocalDate(2026,1,1), false)
        val added = s.add(kind,sheet,columns,DateOrder.DayFirst,s.preview(data,sheet,columns,DateOrder.DayFirst)){}
        val oldJournal = ImportJournal.decode(dst, ImportJournal(added, ImportPhase.Imported).encode())
        val empty = TransferSession(MemoryRecordStore(), ActiveRecords(), "en", PlantDictionary.Empty, {true},{})
        assertEquals(ImportRecovery.UnknownAdd to false, empty.restoreImport(oldJournal))
    }

    @Test fun datesFollowTheChosenOrderAndKeepAMonthOrYearAlone() {
        fun dates(style: DateStyle, language: String) = TransferSession(MemoryRecordStore(),
            ActiveRecords(), language, PlantDictionary.Empty, { true }, {}, dateStyle = style)
        val first = dates(DateStyle.DayFirst, "da")
        assertEquals("3. dec. 2026", first.date("2026-12-03"))
        assertEquals("december 2026", first.date("2026-12"))
        assertEquals("2026", first.date("2026"))
        assertEquals("2026-12-03", dates(DateStyle.YearFirst, "en").date("2026-12-03"))
        assertEquals("Dec 3, 2026", dates(DateStyle.MonthFirst, "en").date("2026-12-03"))
    }
}
