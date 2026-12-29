package app.stikling.imports

import app.stikling.core.imports.ImportKind
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.signedInCollection
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun owner(person: String, collection: String) =
        Json.encodeToString(listOf(signedInCollection(person, collection).id, person, "Editor", "true"))

    private fun draft(root: File, header: String, name: String = UUID.randomUUID().toString()): File =
        File(root, name).also { it.writeText(header + "\nsynthetic private data") }

    @Test fun removingOneCollectionDeletesItsReceiptsAndLegacyDraftsButNotOthers() {
        val root = folder.newFolder()
        val receipts = File(root, "import-receipts").apply { mkdir() }
        val removed = owner("one", "garden")
        val kept = owner("one", "garden-other")
        val another = owner("two", "garden")
        val deleted = mutableListOf<File>()
        val survivors = mutableListOf<File>()
        for (kind in ImportKind.entries) {
            val token = importReceiptToken(removed, kind)
            deleted += draft(receipts, removed + kind.name, token)
            deleted += draft(receipts, removed + kind.name, "$token.bak")
            deleted += File(receipts, "$token.new").also { it.writeText("interrupted partial write") }
            deleted += draft(root, removed + kind.name)
            survivors += draft(receipts, kept + kind.name, importReceiptToken(kept,kind))
            survivors += draft(receipts, another + kind.name, importReceiptToken(another,kind))
        }
        deleted += draft(root, removed)
        survivors += draft(root, kept)
        survivors += draft(root, another)
        val snapshot = survivors.associateWith { it.readText() }
        forgetImportFiles(root, signedInCollection("one", "garden"))
        assertTrue(deleted.none { it.exists() })
        snapshot.forEach { (file, before) -> assertEquals(before, file.readText()) }
        // Idempotence: a new import has no previous result to load.
        forgetImportFiles(root, signedInCollection("one", "garden"))
        for (kind in ImportKind.entries)
            assertFalse(File(receipts, importReceiptToken(removed, kind)).exists())
    }

    @Test fun removingPersonAlsoCleansOrphanCollectionDraftsWithoutDeletingOtherAccounts() {
        val root = folder.newFolder()
        val receipts = File(root, "import-receipts").apply { mkdir() }
        val goneOwner = owner("one","old")
        val gone = draft(receipts, goneOwner + ImportKind.Plants.name, importReceiptToken(goneOwner,ImportKind.Plants))
        val kept = draft(root, owner("one-more","old"))
        val local = draft(root, Json.encodeToString(listOf("local", null, null, "false")))
        forgetImportFiles(root, RecordSpace(RecordOwner.Person,"one"))
        assertFalse(gone.exists())
        assertTrue(kept.exists())
        assertTrue(local.exists())
    }
}
