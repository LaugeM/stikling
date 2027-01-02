package app.stikling.core.backup

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class RestoreLocalStampsTest {
    private val id = "a1000000-0000-4000-8000-000000000001"
    private val early = "2024-01-01T00:00:00Z"
    private val middle = "2025-01-01T00:00:00Z"
    private val late = "2026-01-01T00:00:00Z"

    // Plan a real restore, not just a timestamp comparison. Skipping means no write of
    // either the older version or its tombstone; the local unknown fields stay untouched.
    private suspend fun plan(local: String, removedInFile: Boolean = false): RestorePlan {
        val store = TodayStore(Json.parseToJsonElement("""{"plants":[{"id":"$id","futureHint":{"leaf":4},$local}]}""").jsonObject)
        val deleted = if (removedInFile) ""","deletedAt":"$middle"""" else ""
        val file = BackupFile.read("""{"plants":[{"id":"$id","updatedAt":"$middle"$deleted}]}""", TimeZone.UTC)
        return BackupRestore.plan(store, file, store.space, store.person, Instant.parse(late), TimeZone.UTC)
    }

    @Test fun anOlderBackupOrItsTombstoneCannotReplaceTheLaterLocalSpelling() = runTest {
        for (local in listOf(""""UpdatedAt":"$late"""", """"updatedAt":"$early","UPDATEDAT":"$late"""")) {
            for (gone in listOf(false, true)) {
                val plan = plan(local, gone)
                assertEquals(MergeCounts(0, 0, 0, 1), plan.result.counts)
                assertTrue(plan.records.isEmpty())
            }
        }
    }

    @Test fun theLastDeletionFieldDecidesWhetherToBringBackOrKeepThePlant() = runTest {
        val live = plan(""""updatedAt":"$late","deletedAt":"$early","DeletedAt":null""")
        assertTrue(live.records.isEmpty())
        val removed = plan(""""updatedAt":"$late","deletedAt":null,"DeletedAt":"$early"""")
        assertEquals(1, removed.result.counts.broughtBack)
        assertEquals(id, removed.records.single().key.id)
    }
}
