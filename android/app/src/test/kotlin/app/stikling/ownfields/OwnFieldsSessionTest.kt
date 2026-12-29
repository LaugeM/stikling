package app.stikling.ownfields

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.fields.FieldKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class OwnFieldsSessionTest {
    private val memory = MemoryRecordStore()
    private var saves = 0
    private var failAfter = false
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            saves++
            memory.saveLocal(records)
            if (failAfter) error("synthetic: committed but not acknowledged")
        }
    }
    private var current = true
    private val session = OwnFieldsSession(store, ActiveRecords(), false, { current })
    private val add = FieldEdit.Add("Clone label", FieldKind.Choice, "Green\nGold", false, true)
    private val space = MainSpaces.collection
    private val plant = "abcdef00-1234-4567-89ab-000000000001"
    private val then = "2024-01-03T11:00:00Z"

    @Test fun chooserIsSavedOnceEvenIfItsAcknowledgementWasLost() = runBlocking {
        failAfter = true
        assertTrue(runCatching { session.apply(add) }.isFailure)
        failAfter = false
        assertFalse(session.apply(add))
        assertEquals(1, saves)
        val r = session.load().single()
        assertEquals("Clone label", r.name); assertEquals(listOf("Green", "Gold"), r.choices)
        assertTrue(r.severalPicks)
    }

    @Test fun renameChoiceWritesPlantAndDefinitionTogetherAndPreservesAnUnknownProperty() = runBlocking {
        session.apply(add)
        val id = session.load().single().id
        val input = """{"id":"PLANT","nickname":"Lily","createdAt":"STAMP","updatedAt":"STAMP","ownFields":{"FIELD":"Green"},"future":{"untouched":true}}"""
            .replace("PLANT", plant).replace("FIELD", id).replace("STAMP", then)
        memory.saveLocal(listOf(RawRecord.read(space, "plants", input)))
        val before = saves
        assertTrue(session.apply(FieldEdit.RenameChoice(id, "Green", "Jade")))
        assertEquals(before + 1, saves)
        assertEquals(listOf("Jade", "Gold"), session.load().single().choices)
        val data = memory.list(space, "plants").single().data
        assertTrue(data["ownFields"].toString().contains("Jade"))
        assertEquals("""{"untouched":true}""", data["future"].toString())
        session.apply(FieldEdit.Remove(id))
        assertTrue(session.load().isEmpty())
        assertTrue(memory.list(space,"plants").single().data["ownFields"].toString().contains("Jade"))
    }

    @Test fun replayAfterCommitAndRemoteRemovalDoesNotBringTheFieldBack() = runBlocking {
        val original = add.copy(witness = session.catalog().witness)
        session.apply(original); val id = session.load().single().id
        session.apply(FieldEdit.Remove(id))
        val before = saves
        assertTrue(runCatching { session.apply(original) }.exceptionOrNull() is FieldCatalogChanged)
        assertTrue(session.load().isEmpty()); assertEquals(before, saves)
        // Opening a fresh Add is an intentional revival, matching the web.
        assertTrue(session.apply(add.copy(witness=session.catalog().witness)))
        assertEquals(id, session.load().single().id)
    }

    @Test fun staleChoiceAndRenameCannotMutateAChangedField() = runBlocking {
        session.apply(add); val id = session.load().single().id
        session.apply(FieldEdit.RemoveChoice(id, "Green"))
        val before = saves
        assertTrue(runCatching { session.apply(FieldEdit.RenameChoice(id,"Green","Amber")) }.exceptionOrNull() is FieldCatalogChanged)
        assertEquals(before,saves)
        val opened = session.catalog().records.getValue(id)
        session.apply(FieldEdit.Rename(opened, "Other device"))
        val conflict = runCatching { session.apply(FieldEdit.Rename(opened, "Older draft")) }.exceptionOrNull()
        assertTrue((conflict as? AskFirst)?.question is EditQuestion.Newer)
        assertTrue(runCatching { session.apply(FieldEdit.Remove(id,"Clone label")) }.exceptionOrNull() is FieldCatalogChanged)
        assertEquals("Other device",session.load().single().name)
    }

    @Test fun staleEditsNeverReviveADeletedDefinition() = runBlocking {
        session.apply(add)
        val id = session.load().single().id
        val opened = session.catalog().records.getValue(id)
        session.apply(FieldEdit.Remove(id))
        val before = saves
        val conflict = runCatching { session.apply(FieldEdit.Rename(opened, "not a new field")) }.exceptionOrNull()
        assertEquals(EditQuestion.Deleted, (conflict as? AskFirst)?.question)
        assertEquals(before, saves); assertTrue(session.load().isEmpty())
    }

    @Test fun roleOrOwnerChangeRejectsReadsAndWritesBeforeTheStoreCanChange() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val restricted = OwnFieldsSession(store, ActiveRecords(Login("someone"), role=role), false, { true })
            assertTrue(runCatching { restricted.load() }.exceptionOrNull() is CancellationException)
            assertTrue(runCatching { restricted.apply(add) }.exceptionOrNull() is CancellationException)
        }
        current = false
        assertTrue(runCatching { session.apply(add) }.exceptionOrNull() is CancellationException)
        assertEquals(0, saves)
    }
    private suspend fun seedPlant(id: String, value: String) {
        val input = """{"id":"PLANT","nickname":"Lily","createdAt":"STAMP","updatedAt":"STAMP","ownFields":{"FIELD":VALUE}}"""
            .replace("PLANT", plant).replace("FIELD", id).replace("STAMP", then)
            .replace("VALUE", kotlinx.serialization.json.JsonPrimitive(value).toString())
        memory.saveLocal(listOf(RawRecord.read(space, "plants", input)))
    }

    @Test fun delayedKindChangeCannotOverwriteNewerKind() = runBlocking {
        session.apply(FieldEdit.Add("Reading", FieldKind.Text, "", false, false))
        val id = session.load().single().id
        val delayed = FieldEdit.Kind(id, FieldKind.Number, FieldKind.Text)
        session.apply(FieldEdit.Kind(id, FieldKind.Date, FieldKind.Text))
        val before = saves
        val ask = runCatching { session.apply(delayed) }.exceptionOrNull() as AskFirst
        val conflict = (ask.question as EditQuestion.Newer).conflicts.single()
        assertEquals("kind", conflict.unit.name)
        assertFalse(session.apply(delayed, EditAnswers().pick(conflict, EditChoice.Newer)))
        assertEquals(FieldKind.Date, session.load().single().kind)
        assertEquals(before, saves)
        assertTrue(session.apply(delayed, EditAnswers().pick(conflict, EditChoice.Mine)))
        assertFalse(session.apply(FieldEdit.Kind(id, FieldKind.Number, FieldKind.Date)))
    }

    @Test fun unrelatedFieldChangesDoNotBlockRequestedKind() = runBlocking {
        session.apply(FieldEdit.Add("Reading", FieldKind.Text, "", false, false))
        val id = session.load().single().id
        val delayed = FieldEdit.Kind(id, FieldKind.Number, FieldKind.Text)
        session.apply(FieldEdit.Add("Unrelated", FieldKind.Date, "", false, false))
        assertTrue(session.apply(delayed))
        assertEquals(FieldKind.Number, session.load().first { it.id == id }.kind)
    }

    @Test fun replayAfterCommitAndRemoteRemovalDoesNotRecreateChoice() = runBlocking {
        session.apply(add.copy(choices = "Green"))
        val id = session.load().single().id
        val delayed = FieldEdit.AddChoice(id, "Gold", session.catalog().fieldOrigins.getValue(id))
        failAfter = true
        assertTrue(runCatching { session.apply(delayed) }.isFailure)
        failAfter = false
        assertFalse(session.apply(delayed))
        session.apply(FieldEdit.RemoveChoice(id, "Gold"))
        val before = saves
        assertTrue(runCatching { session.apply(delayed) }.exceptionOrNull() is FieldCatalogChanged)
        assertEquals(listOf("Green"), session.load().single().choices)
        assertEquals(before, saves)
        assertTrue(session.apply(delayed.copy(origin = session.catalog().fieldOrigins.getValue(id))))
        assertEquals(listOf("Green", "Gold"), session.load().single().choices)
    }

    @Test fun mergeIntoExistingChoiceIsNotAssumedToHaveBeenSaved() = runBlocking {
        session.apply(add)
        val id = session.load().single().id
        seedPlant(id, "Green")
        val delayed = FieldEdit.RenameChoice(id, "Green", "Gold")
        session.apply(FieldEdit.RemoveChoice(id, "Green"))
        val before = saves
        assertTrue(runCatching { session.apply(delayed) }.exceptionOrNull() is FieldCatalogChanged)
        assertEquals(before, saves)
        assertEquals(listOf("Gold"), session.load().single().choices)
        assertTrue(memory.list(space,"plants").single().data["ownFields"].toString().contains("Green"))
    }

    @Test fun freshMultiplePicksDemandConfirmationWithoutWriting() = runBlocking {
        session.apply(add)
        val id = session.load().single().id
        val delayed = FieldEdit.Several(id, false)
        assertFalse(session.load().single().confirmsTurningOffSeveral(false))
        seedPlant(id, "Green\nGold")
        val before = saves
        val problem = runCatching { session.apply(delayed) }.exceptionOrNull()
        assertTrue(problem is FieldSeveralConfirmationRequired)
        assertEquals(1, (problem as FieldSeveralConfirmationRequired).count)
        assertEquals(before, saves)
        assertTrue(session.load().single().severalPicks)
        assertTrue(session.apply(delayed.copy(confirmed = true)))
        assertFalse(session.load().single().severalPicks)
        assertTrue(memory.list(space,"plants").single().data["ownFields"].toString().contains("Green"))
        assertFalse(session.apply(delayed.copy(confirmed = true)))
    }

    @Test fun openingSurvivesDeletionBeforeFirstKeystrokeAndRestoresOnlyAfterExplicitChoice() = runBlocking {
        session.apply(add)
        val catalog = session.catalog()
        val row = catalog.records.values.single()
        val original = FieldOpening("token", row.key.id, row, catalog.witness)
        // The snapshot is saved while the edit sheet is still untouched.
        val state = original.saved("owner") { _, json -> json }
        session.apply(FieldEdit.Remove(row.key.id))
        val current = session.catalog()
        assertTrue(current.rows.isEmpty())
        val restored = FieldOpening.restore(state, "owner", space) { _, json -> json }!!
        assertEquals("Clone label", restored.name)
        assertEquals(row, restored.source)
        assertEquals(null, FieldOpening.restore(state, "other collection", space) { _, json -> json })
        val lost = FieldOpening.restore(state, "owner", space) { _, _ -> null }!!
        assertEquals(row.key.id, lost.id); assertEquals(null, lost.source)
        val command = FieldEdit.Rename(restored.source!!, "After restore")
        val before = saves
        assertEquals(EditQuestion.Deleted, (runCatching { session.apply(command) }.exceptionOrNull() as AskFirst).question)
        assertEquals(before, saves)
        assertTrue(session.load().isEmpty())
        var committed: RawRecord? = null
        assertTrue(session.apply(command, EditAnswers(bringBack = true)) { committed = it })
        val next = restored.renamed(checkNotNull(committed))
        assertEquals("After restore", next.name)
        assertEquals(row.key.id, next.id)
        assertEquals(listOf("Green", "Gold"), session.load().single().choices)
        assertEquals(before + 1, saves)
    }

    @Test fun openingSurvivesRenameBeforeFirstKeystrokeAndNoopUsesExactNewerSnapshot() = runBlocking {
        session.apply(add)
        val catalog = session.catalog()
        val row = catalog.records.values.single()
        val opening = FieldOpening("token", row.key.id, row, catalog.witness)
        session.apply(FieldEdit.Rename(row, "On another device"))
        val before = saves
        val restored = FieldOpening.restore(opening.saved("owner") { _, json -> json }, "owner", space) { _, json -> json }!!
        assertEquals("Clone label", restored.name)
        val draft = FieldEdit.Rename(restored.source!!, "My new name")
        val ask = runCatching { session.apply(draft) }.exceptionOrNull() as AskFirst
        val conflict = (ask.question as EditQuestion.Newer).conflicts.single()
        assertEquals("On another device", conflict.newer["name"]?.jsonPrimitive?.content)
        var committed: RawRecord? = null
        assertFalse(session.apply(draft, EditAnswers().pick(conflict, EditChoice.Newer)) { committed = it })
        val next = restored.renamed(checkNotNull(committed))
        assertEquals("On another device", next.name)
        assertEquals(before, saves)
        // A later rename starts from the actual accepted record without a spurious conflict.
        assertTrue(session.apply(FieldEdit.Rename(next.source!!, "After that")))
        assertEquals(before + 1, saves)
    }


    @Test fun aRenameThatWouldOverfillAPlantsPicksSaysWhichRuleItBroke() = runBlocking {
        val long = listOf("a", "b", "c", "d").map { it.repeat(40) } + "e".repeat(35)
        session.apply(FieldEdit.Add("Season", FieldKind.Choice, long.joinToString("\n"), false, true))
        val id = session.load().single().id
        val picks = kotlinx.serialization.json.JsonPrimitive(long.joinToString("\n")).toString()
        val input = """{"id":"$plant","nickname":"Lily","createdAt":"$then","updatedAt":"$then","ownFields":{"$id":$picks}}"""
        memory.saveLocal(listOf(RawRecord.read(space, "plants", input)))
        val before = saves
        val refused = runCatching { session.apply(FieldEdit.RenameChoice(id, long.last(), "f".repeat(40))) }.exceptionOrNull()
        assertTrue(refused is app.stikling.core.fields.FieldChoiceRefused.RenameTooLong)
        assertEquals(before, saves)
    }
}
