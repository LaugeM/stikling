package app.stikling.storage.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.FileMediaStore
import app.stikling.storage.SqlRecordStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.storage.db.RecordDatabase
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest

class RestoreRecoveryTest : TempFolders() {
    @Test
    fun onlyACommittedRemovalFreesThePhotoAndUploadOnRestart() = runTest {
        for (commit in listOf(false, true)) {
            val root = folder()
            val snapshot = folder()
            val store = MemoryRecordStore()
            val media = FileMediaStore(root.toPath(), Dispatchers.IO)
            val id = uuid(2)
            media.putPhoto(collection, id, byteArrayOf(1), byteArrayOf(2))
            val deletion = RawRecord.read(collection, "photos", """{"id":"$id","deletedAt":"$LATER","updatedAt":"$LATER"}""")
            media.duringRestore(collection) { batch ->
                media.removePhoto(collection, id)
                media.flushRestore(collection)
                if (commit) store.saveRestore(listOf(deletion), mapOf(deletion.key to null), batch) {}
                check(root.copyRecursively(snapshot, overwrite = true))
            }
            val fresh = FileMediaStore(snapshot.toPath(), Dispatchers.IO)
            assertEquals(true, fresh.hasPhoto(collection, id, PhotoSize.Full))
            repeat(2) { fresh.recoverRestores(store) }
            for (size in PhotoSize.entries) assertEquals(!commit, fresh.hasPhoto(collection, id, size))
            assertEquals(!commit, fresh.photoUploads(collection, null, 10).isNotEmpty())
        }
    }

    @Test
    fun aFailedFlushAbortsBeforeTheRecordsAndReceiptAreSaved() = runTest {
        val source = Device()
        source.photo(2, plant = 5)
        source.images(2)
        val out = folder()
        val zip = File(out, export(source, out).fileNames.single())
        val store = MemoryRecordStore()
        val files = FileMediaStore(folder().toPath(), Dispatchers.IO)
        val media = object : MediaStore by files {
            override suspend fun flushRestore(space: RecordSpace) {
                files.flushRestore(space)
                throw IOException("Flush failed")
            }
        }
        assertFailsWith<IOException> { restore(zip, Device(store, media)) }
        assertNull(store.committedRestore(collection))
        assertEquals(emptyList(), store.list(collection, "photos"))
        assertNull(files.photo(collection, uuid(2), PhotoSize.Full))
        assertEquals(emptyList(), files.photoUploads(collection, null, 10))
    }

    @Test
    fun deathBeforeCommitLeavesOldAttachmentAndUploadIntact() = runTest { restart(false) }

    @Test
    fun deathAfterCommitInstallsMediaAndFinishesDeletesOnRestart() = runTest { restart(true) }

    @Test
    fun aRestartFinishesEvenWhenTheCollectionsOwnFoldersNeverReachedTheDisk() = runTest { restart(true, foldersLost = true) }

    private suspend fun restart(commit: Boolean, foldersLost: Boolean = false) {
        val source = Device()
        source.file(1, plant = 5, deletedAt = LATER, updatedAt = LATER)
        source.photo(2, plant = 5)
        source.images(2)
        val out = folder()
        val zip = File(out, export(source, out).fileNames.single())
        val url = "jdbc:sqlite:${folder().resolve("records.db").absolutePath}"
        val root = folder()
        val snapshot = folder()
        val driver = JdbcSqliteDriver(url)
        val media = FileMediaStore(root.toPath(), Dispatchers.IO)
        val original = pdf("only copy")
        media.putFile(collection, uuid(1), original)
        val uploads = media.fileUploads(collection, null, 10)
        try {
            RecordDatabase.Schema.create(driver)
            val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
            Device(store, media).file(1, plant = 5)
            val interrupted = object : RecordStore by store {
                override suspend fun saveRestore(
                    records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                    batch: RestoreBatch?, checkActive: () -> Unit,
                ) {
                    if (commit) store.saveRestore(records, originals, batch, checkActive)
                    // Take the exact disk image before any finally block runs in the old process.
                    check(root.copyRecursively(snapshot, overwrite = true))
                    if (foldersLost) {
                        // Empty until the files are moved in, so a power cut can lose them.
                        for (name in listOf("photos", "photo-uploads")) check(snapshot.resolve("${collection.id}/$name").delete())
                    }
                    if (!commit) error("Interrupted")
                }
            }
            if (commit) restore(zip, Device(interrupted, media))
            else assertFailsWith<IllegalStateException> { restore(zip, Device(interrupted, media)) }
        } finally {
            driver.close()
        }

        val reopened = JdbcSqliteDriver(url)
        try {
            val store = SqlRecordStore(RecordDatabase(reopened), Dispatchers.IO)
            val fresh = FileMediaStore(snapshot.toPath(), Dispatchers.IO)
            assertContentEquals(original, fresh.file(collection, uuid(1)))
            assertEquals(uploads, fresh.fileUploads(collection, null, 10))
            assertNull(fresh.photo(collection, uuid(2), PhotoSize.Full))
            repeat(2) { fresh.recoverRestores(store) }
            if (commit) {
                assertNull(fresh.file(collection, uuid(1)))
                assertEquals(emptyList(), fresh.fileUploads(collection, null, 10))
                assertSameImages(source.media, fresh, uuid(2))
                assertEquals(listOf(uuid(2)), fresh.photoUploads(collection, null, 10).map { it.id })
            } else {
                assertContentEquals(original, fresh.file(collection, uuid(1)))
                assertEquals(uploads, fresh.fileUploads(collection, null, 10))
                assertNull(fresh.photo(collection, uuid(2), PhotoSize.Full))
                assertEquals(emptyList(), fresh.photoUploads(collection, null, 10))
            }
        } finally {
            reopened.close()
        }
    }
}
