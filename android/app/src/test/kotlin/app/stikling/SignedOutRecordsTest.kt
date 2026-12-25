package app.stikling

import app.stikling.core.storage.MainSpaces
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignedOutRecordsTest {
    private suspend fun holds(fields: String) = MemoryRecordStore().let { store ->
        store.saveLocal(listOf(record("plants", """{"id":"${id(1)}",$fields}""")))
        store.holdsRecords(MainSpaces.collection)
    }

    @Test
    fun aRecordTheWebStillReadsCountsAsThere() = runBlocking {
        assertTrue(holds(""""deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null"""))
        assertFalse(holds(""""deletedAt":"2026-01-01T00:00:00Z""""))
    }
}
