package app.stikling.treatments

import app.stikling.ActiveRecords
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TreatmentPlanFieldSpellingTest {
    @Test fun renamingAPlanKeepsItsOwnNoteAndAnUnrelatedFieldFromAnotherVersion() = runBlocking {
        val store = MemoryRecordStore()
        val owner = ActiveRecords()
        val session = TreatmentSession(store, owner, "da", { true }, {}, zone = TimeZone.UTC)
        val id = "abcd0000-0000-0000-0000-000000000001"
        val step = "abcd0000-0000-0000-0000-000000000002"
        // U+017F is an extension field to System.Text.Json, not a spelling of S.
        val before = RawRecord.read(owner.space, "treatmentPlans",
            """{"id":"$id","name":"Inspect","NOTES":"My handwritten note","noteſ":"From another version","steps":[{"id":"$step","what":"Look"}]}""")
        store.saveLocal(listOf(before))
        val opened = session.plans().plans.single()
        assertEquals("My handwritten note", opened.draft.notes)
        assertTrue(session.savePlan(id, before.json, opened.draft.copy(name = "Inspect leaves")))
        val saved = store.find(before.key)!!.data
        assertEquals(JsonPrimitive("Inspect leaves"), saved.webField("name"))
        assertEquals(JsonPrimitive("My handwritten note"), saved.webField("notes"))
        assertEquals(JsonPrimitive("From another version"), saved["noteſ"])
    }
}
