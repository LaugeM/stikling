package app.stikling.account

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountDataDocumentsTest {
    private val dated = "stikling-data-2026-10-12.zip"
    private val content = byteArrayOf(3, 5, 7)

    private data class Entry(val id: String, var name: String, var mime: String, val bytes: File, var renamed: Boolean = false)

    /** Stable IDs and MIME type on rename, unlike filename-based local storage. This provider
     * replaces an existing display name, and can return a partial view of the folder. */
    private class SyntheticDocuments(val dir: File) : DocumentsProvider() {
        val entries = mutableListOf<Entry>()
        var partialListing = false
        var childQueries = 0
        var replaced = 0
        var appendZip = false
        var noFinalMetadata = false
        var changeFinalMime = false
        var visibleName: (String) -> String = { it }
        var beforeRename: () -> Unit = {}
        private var serial = 0

        fun newDoc(name: String, mime: String): Entry {
            val id = (++serial).toString()
            return Entry(id, name, mime, File(dir, id)).also { check(it.bytes.createNewFile()); entries += it }
        }

        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: emptyArray())
        private fun rows(found: List<Entry>, projection: Array<out String>?): MatrixCursor {
            val cols = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
            return MatrixCursor(cols).apply {
                for (doc in found) newRow().apply {
                    add(Document.COLUMN_DOCUMENT_ID, doc.id)
                    add(Document.COLUMN_DISPLAY_NAME, doc.name)
                    add(Document.COLUMN_MIME_TYPE, doc.mime)
                    add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE)
                }
            }
        }
        override fun queryDocument(documentId: String, projection: Array<out String>?) =
            rows(entries.filter { it.id == documentId && !(noFinalMetadata && it.renamed) }, projection)
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): MatrixCursor {
            childQueries++
            return rows(if (partialListing) emptyList() else entries, projection).apply {
                setExtras(Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, partialListing) })
            }
        }
        override fun isChildDocument(parentDocumentId: String, documentId: String) = parentDocumentId == "picked"
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            ParcelFileDescriptor.open(entries.single { it.id == documentId }.bytes, ParcelFileDescriptor.parseMode(mode))
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            check(parentDocumentId == "picked")
            return newDoc(if (appendZip && mimeType == "application/zip") "$displayName.zip" else displayName, mimeType).id
        }
        override fun renameDocument(documentId: String, displayName: String): String {
            beforeRename()
            val doc = entries.single { it.id == documentId }
            val actual = visibleName(displayName)
            for (victim in entries.filter { it.name == actual && it !== doc }) {
                replaced++
                deleteDocument(victim.id)
            }
            doc.name = actual
            doc.renamed = true
            if (changeFinalMime) doc.mime = "application/octet-stream"
            return doc.id
        }
        override fun deleteDocument(documentId: String) {
            val doc = entries.single { it.id == documentId }
            check(doc.bytes.delete())
            entries.remove(doc)
        }
    }

    private fun withProvider(test: suspend (PickedAccountFolder, SyntheticDocuments) -> Unit) = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "synthetic-export-").toFile()
        val providerAuthority = "example.invalid.synthetic.documents"
        val provider = SyntheticDocuments(dir)
        provider.attachInfo(ctx, ProviderInfo().apply {
            authority = providerAuthority
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
        ShadowContentResolver.registerProviderInternal(providerAuthority, provider)
        try {
            test(PickedAccountFolder(ctx.contentResolver, DocumentsContract.buildTreeDocumentUri(providerAuthority, "picked")), provider)
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun staleListingAndACompetingDatedFileNeverReplaceAnExistingExport(): Unit = withProvider { folder, provider ->
        provider.partialListing = true
        val hidden = provider.newDoc(dated, "application/zip").apply { bytes.writeText("existing copy") }
        val competingName = dated.removeSuffix(".zip") + " (2).zip"
        provider.beforeRename = { provider.newDoc(competingName, "application/zip").bytes.writeText("competing copy") }
        provider.appendZip = true // A provider can append .zip before the first byte is written.
        val receipt = saveAccountZip(folder, dated, { stream ->
            val part = provider.entries.single { it !== hidden }
            assertTrue(part.name.startsWith("partial-") && part.name.endsWith(".partial.zip"))
            assertEquals("application/zip", part.mime)
            stream.write(content)
        }, { it() }) as AccountZipReceipt.Confirmed
        val suffix = receipt.name.removePrefix(dated.removeSuffix(".zip") + "-").removeSuffix(".zip")
        assertEquals(suffix, UUID.fromString(suffix).toString())
        assertEquals(0, provider.childQueries)
        assertEquals(0, provider.replaced)
        assertEquals("existing copy", hidden.bytes.readText())
        assertEquals("competing copy", provider.entries.single { it.name == competingName }.bytes.readText())
        val finished = provider.entries.filter { it.mime == "application/zip" }.single { it.name == receipt.name }
        assertArrayEquals(content, finished.bytes.readBytes())
    }

    @Test
    fun reportsTheProvidersActualZipNameAndNeverGuessesItOrItsMime(): Unit = withProvider { folder, provider ->
        provider.visibleName = { "provider-${provider.entries.size}.zip" }
        suspend fun save() = saveAccountZip(folder, dated, { it.write(content) }, { it() })
        assertEquals(AccountZipReceipt.Confirmed("provider-1.zip"), save())
        provider.noFinalMetadata = true
        assertEquals(AccountZipReceipt.CheckFolder, save())
        provider.noFinalMetadata = false
        provider.changeFinalMime = true
        assertEquals(AccountZipReceipt.CheckFolder, save())
        // Once written and renamed, a complete file is not deleted for missing metadata.
        assertEquals(3, provider.entries.size)
        assertTrue(provider.entries.all { it.bytes.readBytes().contentEquals(content) })
    }
}
