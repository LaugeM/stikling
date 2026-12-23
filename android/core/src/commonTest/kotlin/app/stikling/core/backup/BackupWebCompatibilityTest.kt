package app.stikling.core.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.TimeZone

class BackupWebCompatibilityTest {
    private val id = "a0000000-0000-0000-0000-000000000001"
    private val fileId = "b0000000-0000-0000-0000-000000000001"

    @Test
    fun theLastSpellingOfAListNameContainsTheRecordsToRestore() {
        val backup = BackupFile.read(
            """{"plants":[],"Plants":[{"id":"$id","nickname":"Fern"}],"futureList":[7]}""", TimeZone.UTC,
        )
        assertEquals(1, backup.records(BackupLists.plants).size)
        assertEquals(setOf("futureList"), backup.unknown.keys)
        assertEquals(backup.records(BackupLists.plants), BackupFile.read(backup.json(), TimeZone.UTC).records(BackupLists.plants))
    }

    @Test
    fun thePlanCountsTheQuotedSizeOfAFileBelongingToAnOrder() {
        val backup = BackupFile.read(
            """{"plants":[{"id":"$id"}],"files":[{"id":"$fileId","subjectType":"Order","subjectId":"$id","size":"150"}]}""",
            TimeZone.UTC,
        )
        val parts = BackupParts.plan(backup, maxBytes = 100).parts
        assertEquals(2, parts.size)
        assertEquals(setOf(fileId), parts.last().fileIds)
    }

    @Test
    fun aSizeLargerThanAnIntIsCountedForAnAttachedFile() {
        val backup = BackupFile.read(
            """{"plants":[{"id":"$id"}],"files":[{"id":"$fileId","subjectType":"Plant","subjectId":"$id","size":2147483648}],
                "propagations":[{"id":"c0000000-0000-0000-0000-000000000001"}]}""",
            TimeZone.UTC,
        )
        val parts = BackupParts.plan(backup).parts
        assertEquals(2, parts.size)
        assertEquals(setOf(fileId), parts.first().fileIds)
    }
}
