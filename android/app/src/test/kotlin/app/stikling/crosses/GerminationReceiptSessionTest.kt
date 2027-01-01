package app.stikling.crosses

import app.stikling.ActiveRecords
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test

class GerminationReceiptSessionTest {
    @Test fun changedResultSurvivesRetryAndANewTestNeedsANewId() = runBlocking<Unit> {
        val store = MemoryRecordStore()
        val s = BreedingSession(store, ActiveRecords(), "en", { true }, {}, zone = TimeZone.UTC)
        val lot = "dc220000-0000-4000-8000-000000000033"
        val id = "dc220000-0000-4000-8000-000000000034"
        val other = "dc220000-0000-4000-8000-000000000035"
        store.saveLocal(listOf(RawRecord.read(s.space, "seedLots", """{"id":"$lot","genus":"Test"}""")))
        s.test(lot,id,s.today,8,2,"A")
        val key=RecordKey(s.space,"germinationTests",id)
        val original=store.find(key)!!
        s.test(lot,id,s.today,8,2,"A")
        assertEquals(original,store.find(key))
        assertTrue(runCatching { s.test(lot,id,s.today,8,3,"B") }.exceptionOrNull() is GerminationReceiptChanged)
        assertEquals(original,store.find(key))
        s.test(lot,other,s.today,8,3,"B")
        assertEquals(2,store.list(s.space,"germinationTests").size)
    }
}
