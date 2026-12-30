package app.stikling.core.moving

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.ImageFormat
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class OrderAttachmentActionsTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val order = "abcdef00-1234-4567-89ab-000000000001"
    private val file = "abcdef00-1234-4567-89ab-000000000002"
    private val c = WriteContext(space, Instant.parse("2026-03-03T10:00:00Z"), TimeZone.UTC, null) { error("Unexpected id.") }

    private fun row(name: String, type: String = "Order", subject: String = order, deleted: String = "null") =
        RawRecord.read(space, "files", """{"id":"$file","subjectId":"$subject","SubjectType":"$type","name":"shadow","Name":"$name",
            "ContentType":"application/pdf","size":12,"future":{"stamp":9},"deletedAt":$deleted}""")
    private fun rename(row: RawRecord, draft: String = "Mine", answers: EditAnswers = EditAnswers(), role: CollectionRole = CollectionRole.Editor) =
        FileMetadataWrites(c, role).renameOnOrder(listOf(row), order, file, "Invoice", draft, answers)

    @Test fun changingANameKeepsEveryOtherFieldAndRepeatingTheSaveDoesNothing() {
        val row = row("Invoice")
        val write = rename(row, "\u0085Invoice 42\u00a0").writes.single() as RecordWrite.Edit
        val saved = row.edit(write.edits)
        assertEquals("Invoice 42", saved.data.webField("name")?.jsonPrimitive?.content)
        for (field in listOf("subjectId", "subjectType", "contentType", "size", "future"))
            assertEquals(row.data.webField(field), saved.data.webField(field), field)
        assertTrue(rename(saved, "Invoice 42").writes.isEmpty())
    }

    @Test fun renamingAsksForBothDifferentNamesButNeverResurrectsAFile() {
        val newer = row("The shop")
        val q = assertFailsWith<AskFirst> { rename(newer) }.question as EditQuestion.Newer
        val conflict = q.conflicts.single()
        assertEquals("name", conflict.unit.name)
        assertTrue(rename(newer, "Invoice").writes.isEmpty())
        assertTrue(rename(newer, answers = EditAnswers().pick(conflict, EditChoice.Newer)).writes.isEmpty())
        val mine = EditAnswers().pick(conflict, EditChoice.Mine)
        assertEquals(1, rename(newer, answers = mine).writes.size)
        assertFailsWith<AskFirst> { rename(row("Changed again"), answers = mine) }
        for (absent in listOf(row("Other", "Plant"), row("Other", subject = file), row("Gone", deleted = "\"${c.now}\""))) {
            assertEquals(FileRename(false, emptyList()), rename(absent, answers = mine.copy(bringBack = true)))
        }
    }

    @Test fun readersCannotRenameAndTheLimitCountsUtf16AfterTrimming() {
        val row = row("Invoice")
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) assertFails { rename(row, role = role) }
        assertFails { rename(row, "\u0085") }
        val longest = "🌿".repeat(100)
        assertTrue(rename(row, " $longest ").renamed)
        assertFails { rename(row, longest + "!") }
    }

    @Test fun aNewNameChangesTheOrderOfFilesAddedTogetherInTheDisplayLanguage() {
        val rules = FileMetadataWrites(c, CollectionRole.Editor)
        val zulu = row("Zulu")
        val secondId = "abcdef00-1234-4567-89ab-000000000003"
        val beta = RawRecord.read(space, "files", row("Beta").json.replace(file, secondId))
        val both = listOf(zulu, beta)
        val edit = rules.renameOnOrder(both, order, secondId, "Beta", "Åble", EditAnswers()).writes.single() as RecordWrite.Edit
        val renamed = listOf(zulu, beta.edit(edit.edits))
        assertEquals(listOf("Åble", "Zulu"), rules.forOrder(renamed, order, "en").map { it.name })
        assertEquals(listOf("Zulu", "Åble"), rules.forOrder(renamed, order, "da").map { it.name })
    }

    @Test fun aCopyGetsTheRealExtensionAndNeverOffersAPathAsItsName() {
        assertEquals("Kvittering.PDF", AttachmentName.forDevice("Kvittering.PDF", ImageFormat.Pdf))
        assertEquals("Receipt.jpg.pdf", AttachmentName.forDevice("Receipt.jpg", ImageFormat.Pdf))
        assertEquals("Label.webp", AttachmentName.forDevice("Label.JPEG", ImageFormat.WebP))
        assertEquals("Label.jpg", AttachmentName.forDevice("Label.tiff", ImageFormat.Jpeg))
        assertEquals("File.pdf", AttachmentName.forDevice(" ", ImageFormat.Pdf))
        assertEquals("Folder_Tag_1.webp", AttachmentName.forDevice("Folder/Tag\\1.png", ImageFormat.WebP))
    }
}
