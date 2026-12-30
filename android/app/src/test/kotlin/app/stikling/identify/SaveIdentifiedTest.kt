package app.stikling.identify

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SaveIdentifiedTest {
    private val store = MemoryRecordStore()
    private val active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
    private fun row(kind: String, extra: String = "") = RawRecord.read(active.space, kind,
        """{"id":"${id(1)}","nickname":"Gift","startedOn":"2025-01-02","future":{"keep":true}$extra}""")

    @Test
    fun aKnownParentAndAFinishedBatchAreLeftAlone() = runBlocking {
        val parent = row("plants", ""","genus":"Aloe"""")
        val inherited = row("propagations", ""","parentPlantId":"${id(1)}"""")
        val ended = row("propagations", ""","stage":"Done"""")
        store.saveLocal(listOf(parent))
        for (batch in listOf(inherited, ended)) {
            store.saveLocal(listOf(batch))
            assertTrue(runCatching { saveIdentified(store, active, batch, "Ficus", "elastica") { true } }.isFailure)
            assertEquals(batch.data, store.find(batch.key)!!.data)
        }
    }

    @Test
    fun aDeletedParentNamesNothing() = runBlocking {
        store.saveLocal(listOf(row("plants", ""","genus":"Aloe","deletedAt":"2025-02-03T10:00:00+00:00"""")))
        val batch = row("propagations", ""","parentPlantId":"${id(1)}"""")
        store.saveLocal(listOf(batch))
        saveIdentified(store, active, batch, "Ficus", "elastica") { true }
        val saved = store.find(batch.key)!!.data
        assertEquals("Ficus", saved.getValue("genus").jsonPrimitive.content)
        assertEquals(batch.data["parentPlantId"], saved["parentPlantId"])
    }

    @Test
    fun pagePicksSaveAGuessAndKeepNewerUnrelatedFields() = runBlocking {
        for (kind in listOf("plants", "propagations")) {
            val opened = row(kind)
            store.saveLocal(listOf(row(kind, ""","notes":"newer"""")))
            saveIdentified(store, active, opened, "Aloe", "vera") { true }
            val saved = store.find(opened.key)!!.data
            assertEquals("Cf", saved.getValue("nameQualifier").jsonPrimitive.content)
            assertEquals("Aloe", saved.getValue("genus").jsonPrimitive.content)
            assertEquals("vera", saved.getValue("species").jsonPrimitive.content)
            assertEquals("newer", saved.getValue("notes").jsonPrimitive.content)
            assertEquals(opened.data["future"], saved["future"])
            assertTrue(runCatching { saveIdentified(store, active, opened, "Ficus", "elastica") { true } }.isFailure)
            assertEquals(saved, store.find(opened.key)!!.data)
        }
        // An unsure guess is not a confirmed identification.
        assertTrue(store.list(active.space, "timeline").isEmpty())
    }

    @Test
    fun onlyCurrentEditorsCanPickAndAffStaysAff() = runBlocking {
        val opened = row("plants", ""","genus":"Aloe","species":"vera","cultivar":"Gold","nameQualifier":"Aff"""")
        store.saveLocal(listOf(opened))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertTrue(runCatching { saveIdentified(store, active.copy(role = role), opened, "Aloe", "vera") { true } }.isFailure)
        }
        assertTrue(runCatching { saveIdentified(store, active, opened, "Aloe", "vera") { false } }.isFailure)
        assertEquals(opened.data, store.find(opened.key)!!.data)
        saveIdentified(store, active, opened, "Aloe", "vera") { true }
        val saved = store.find(opened.key)!!.data
        assertEquals("Aff", saved.getValue("nameQualifier").jsonPrimitive.content)
        assertEquals("Gold", saved.getValue("cultivar").jsonPrimitive.content)
    }
}
