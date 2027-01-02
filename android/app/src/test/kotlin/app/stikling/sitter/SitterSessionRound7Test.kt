package app.stikling.sitter

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SitterLayout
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
    private val memory = MemoryRecordStore()
    private var fails = false
    /** The device refuses the write, as a full phone does. */
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) =
            if (fails) error("The database failed") else memory.saveLocal(records)
    }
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
    fun choicesGoOnTheNewestSheetTogetherAndKeepWhatIsThere() = runBlocking {
        val start = row("old")
        memory.saveLocal(listOf(RawRecord.read(owner.space, kind, start)))
        // Somebody changed the notes elsewhere while this phone had the sheet open
        memory.saveLocal(listOf(RawRecord.read(owner.space, kind, row("elsewhere"))))
        session.saveChoices(
            listOf(
                PendingChoice("layout", "Chart"),
                PendingChoice("photos", "false"),
            ),
        )
        val choices = session.load().choices
        assertEquals(SitterLayout.Chart, choices.layout)
        assertTrue(choices.hidePhotos)
        assertEquals("elsewhere", store.find(key)!!.data.webField("generalNote")?.jsonPrimitive?.content)
        assertEquals(1, changes)
    }

    @Test
    fun aChoiceTheDeviceCouldNotKeepStaysShownAndIsKeptWhenTriedAgain() = runBlocking {
        memory.saveLocal(listOf(RawRecord.read(owner.space, kind, row("old"))))
        fails = true
        assertTrue(
            runCatching { session.saveChoices(listOf(PendingChoice("layout", "Chart"))) }.isFailure
        )
        assertEquals(row("old"), store.find(key)!!.json)
        assertEquals(SitterLayout.Labels, session.load().choices.layout)
        // The sheet the person sees still uses the choice while it is waiting
        val stored = session.load()
        val shown = stored.showing(listOf(PendingChoice("layout", "Chart")))
        assertEquals(SitterLayout.Chart, shown.choices.layout)
        assertFalse(stored.shows(PendingChoice("layout", "Chart")))
        fails = false
        session.saveChoices(listOf(PendingChoice("layout", "Chart")))
        assertEquals(SitterLayout.Chart, session.load().choices.layout)
        assertTrue(session.load().shows(PendingChoice("layout", "Chart")))
    }

    @Test
    fun aDeletedSheetIsAskedAboutBeforeAChoiceMakesItAgain() = runBlocking {
        val removed = row("old").dropLast(1) + """, "deletedAt":"2026-03-10T12:00:00Z"}"""
        memory.saveLocal(listOf(RawRecord.read(owner.space, kind, removed)))
        val e = runCatching { session.saveChoices(listOf(PendingChoice("layout", "Chart"))) }.exceptionOrNull()
        assertTrue(e is AskFirst)
        assertEquals(removed, store.find(key)!!.json)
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
