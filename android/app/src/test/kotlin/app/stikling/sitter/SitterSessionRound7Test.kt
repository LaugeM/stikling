package app.stikling.sitter

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.*
import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SitterSessionRound7Test {
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val kind = RecordKinds.sitterSheets.name
    private val key = RecordKey(owner.space, kind, SITTER_SHEET_ID)
    private var current = true
    private var changes = 0
    @get:Rule val temp = TemporaryFolder()
    private val notes by lazy { SitterNotes(temp.root, owner.space) }
    private val session by lazy { SitterSession(store, owner, { current }, { changes++ }, notes) }

    private fun row(note: String) =
        """{"id":"$SITTER_SHEET_ID","generalNote":"$note","hiddenFuture":{"nested":17},"updatedAt":"2026-01-10T12:00:00Z"}"""

    @Test
    fun changingOnlyTheNotePreservesUnknownsAndDuplicateSaveIsANoop() = runBlocking {
        val start = row("old")
        store.saveLocal(listOf(RawRecord.read(owner.space, kind, start)))
        session.save("generalNote", start, "old", "mine")
        session.save("generalNote", start, "old", "mine")
        val d = store.find(key)!!.data
        assertEquals("old", d.webField("generalNote")?.jsonPrimitive?.content)
        assertEquals(17, d["hiddenFuture"]?.jsonObject?.get("nested")?.jsonPrimitive?.int)
        assertEquals("mine", session.load().choices.generalNote)
        assertEquals(0, changes)
    }

    @Test
    fun privateTextNeverEntersTheCollectionEvenAfterChangingLayout() = runBlocking {
        for (field in SitterNotes.fields) session.save(field, null, null, "private $field")
        assertNull(store.find(key))
        assertEquals(0, changes)
        session.save("layout", null, "Labels", "Chart")
        assertFalse(store.find(key)!!.json.contains("private"))
        val reopened =
            SitterSession(store, owner, { true }, {}, SitterNotes(temp.root, owner.space))
        for (field in SitterNotes.fields) assertEquals(
            "private $field",
            reopened.load().choices.field(field),
        )
        assertTrue(
            runCatching { reopened.save("generalNote", null, null, "other") }.exceptionOrNull()
                is AskFirst
        )
    }

    @Test
    fun aConcurrentFirstSheetCannotSilentlyOverwriteAUserNote() = runBlocking {
        store.saveLocal(listOf(RawRecord.read(owner.space, kind, row("other"))))
        val e = runCatching { session.save("generalNote", null, null, "mine") }.exceptionOrNull()
        assertTrue(e is AskFirst)
        assertEquals(
            "other",
            store.find(key)?.data?.webField("generalNote")?.jsonPrimitive?.content,
        )
        assertEquals(0, changes)
    }

    @Test
    fun noSaveIntoPreviousCollectionAfterSwitch() = runBlocking {
        current = false
        assertTrue(runCatching { session.save("generalNote", null, null, "mine") }.isFailure)
        assertNull(store.find(key))
        assertEquals(0, changes)
    }

    @Test
    fun togglesMergeWithANoteChangedElsewhere() = runBlocking {
        val start = row("old")
        store.saveLocal(listOf(RawRecord.read(owner.space, kind, row("new"))))
        session.save("photos", start, "true", "false")
        val d = store.find(key)!!.data
        assertEquals("new", d.webField("generalNote")?.jsonPrimitive?.content)
        assertTrue(d.webField("hidePhotos")!!.jsonPrimitive.boolean)
    }

    @Test
    fun signedInViewerAndHelperCannotReadOrWriteTheSitterEditor() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val subject = ActiveRecords(login = Login("synthetic"), role = role)
            val readOnly =
                SitterSession(store, subject, { true }, { error("must not write") }, notes)
            assertTrue(runCatching { readOnly.load() }.isFailure)
            assertTrue(runCatching { readOnly.save("generalNote", null, null, "no") }.isFailure)
            assertNull(store.find(key))
        }
    }

    @Test
    fun deletionAfterOpeningRequiresExplicitRecovery() = runBlocking {
        val start = row("old")
        val removed = start.dropLast(1) + """, "deletedAt":"2026-03-10T12:00:00Z"}"""
        store.saveLocal(listOf(RawRecord.read(owner.space, kind, removed)))
        assertTrue(
            runCatching { session.save("generalNote", start, "old", "mine") }.exceptionOrNull()
                is AskFirst
        )
        assertEquals(removed, store.find(key)?.json)
    }
}
