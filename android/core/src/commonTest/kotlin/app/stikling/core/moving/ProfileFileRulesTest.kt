package app.stikling.core.moving

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive

/** Synthetic web records. Both subjects deliberately have the same id. */
class ProfileFileRulesTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val now = Instant.parse("2026-03-03T10:00:00Z")
    private fun id(n: Int) = "80000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun rules(role: CollectionRole = CollectionRole.Editor) =
        FileMetadataWrites(WriteContext(space, now, TimeZone.UTC, null) { error("unexpected id") }, role)
    private fun row(n: Int, type: String, who: Int = 1, removed: Boolean = false) = RawRecord.read(space, "files",
        """{"id":"${id(n)}","subjectId":"${id(who)}","subjectType":$type,"name":"File $n","size":10,"future":17,
           "deletedAt":${if (removed) "\"$now\"" else "null"}}""")
    private val profiles = listOf(FileSubject.Plant, FileSubject.Propagation)

    @Test fun eitherProfileCanReadOnlyItsOwnLiveRowsWithNumericAndTextWebSpellings() {
        val rows = listOf(row(1, "0"), row(2, "\"Propagation\""), row(3, "\"Order\""),
            row(4, "\"Plant\"", 2), row(5, "1", removed = true), row(6, "\"1\""))
        for (role in CollectionRole.entries) {
            assertEquals(listOf(id(1)), rules(role).forSubject(rows, FileSubject.Plant, id(1)).map { it.id })
            assertEquals(listOf(id(2), id(6)), rules(role).forSubject(rows, FileSubject.Propagation, id(1)).map { it.id })
            assertEquals(listOf(id(3)), rules(role).forOrder(rows, id(1)).map { it.id })
        }
    }

    @Test fun newRecordsUseTheWebWireShapeAndOnlyCountFilesOnThisSubject() {
        for (type in profiles) {
            val same = (1..19).map { row(it, type.ordinal.toString()) }
            val other = (30..59).map { row(it, "\"Order\"") }
            val fresh = (rules().add(same + other, type, id(1), id(80), "  Label  ", "application/pdf", 7)
                .single() as RecordWrite.New).record
            for ((k, v) in mapOf("subjectType" to type.name, "subjectId" to id(1), "name" to "Label",
                "contentType" to "application/pdf", "size" to "7")) {
                assertEquals(v, fresh.data.webField(k)?.jsonPrimitive?.content, k)
            }
            assertFails { rules().add(same + other + fresh, type, id(1), id(81), "Full", "application/pdf", 7) }
        }
    }

    @Test fun renamingAsksOnConcurrentEditPreservesUnknownFieldsAndCannotCrossSubjects() {
        for (type in profiles) {
            val own = row(9, type.ordinal.toString())
            fun rename(rules: FileMetadataWrites, rows: List<RawRecord>, opening: String) =
                rules.renameOnSubject(rows, type, id(1), id(9), opening, "Receipt", EditAnswers())
            assertFailsWith<AskFirst> { rename(rules(), listOf(own), "Original") }
            val edit = rename(rules(), listOf(own), "File 9").writes.single() as RecordWrite.Edit
            val after = own.edit(edit.edits)
            assertEquals(own.data.webField("future"), after.data.webField("future"))
            assertTrue(rename(rules(), listOf(after), "File 9").writes.isEmpty())
            assertFalse(rename(rules(), listOf(row(9, "\"Order\"")), "File 9").renamed)
            assertFalse(rename(rules(), listOf(row(9, type.ordinal.toString(), removed = true)), "File 9").renamed)
            for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
                assertFails { rename(rules(role), listOf(own), "File 9") }
                assertFails { rules(role).add(emptyList(), type, id(1), id(3), "Denied", "application/pdf", 10) }
            }
        }
    }
}
