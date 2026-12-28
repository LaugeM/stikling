package app.stikling.storage

import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class FileMediaStorePersistenceTest {

    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val secondId = "550e8400-e29b-41d4-a716-446655440001"
    private val queued = Instant.fromEpochMilliseconds(1_700_000_000_123)

    private val folder = Files.createTempDirectory("stikling-file-media-store-")
    private val root = folder.resolve("media")

    private fun store() = FileMediaStore(root, Dispatchers.IO) { queued }

    private fun temporaryFiles(): List<Path> =
        Files.newDirectoryStream(root.resolve("tmp")).use { it.toList() }

    @AfterTest
    fun deleteFolder() {
        check(folder.toFile().deleteRecursively())
    }

    @Test
    fun stagedPhotosAndUploadsStayPrivateAcrossBatchesUntilCommit() = runBlocking {
        val media = store()
        val ids = (1..18).map { id.dropLast(2) + it.toString().padStart(2, '0') }
        media.duringRestore(collection) {
            for (photo in ids) media.putPhoto(collection, photo, photo.encodeToByteArray(), byteArrayOf(3))
            media.flushRestore(collection)
            assertFalse(media.hasPhoto(collection, ids.first(), PhotoSize.Full))
            assertTrue(media.photoUploads(collection, null, 50).isEmpty())
            assertFailsWith<IllegalStateException> { media.putFile(collection, id, byteArrayOf(1)) }
        }
        val reopened = store()
        assertEquals(ids, reopened.photoUploads(collection, null, 50).map { it.id })
        for (photo in ids) {
            assertContentEquals(photo.encodeToByteArray(), reopened.photo(collection, photo, PhotoSize.Full))
            assertContentEquals(byteArrayOf(3), reopened.photo(collection, photo, PhotoSize.Thumbnail))
        }
    }

    @Test
    fun aNewStoreOnTheSameRootReadsWhatWasWritten() = runBlocking {
        val first = store()
        first.putPhoto(collection, id, byteArrayOf(1, 2), byteArrayOf(3))
        first.putFile(collection, secondId, byteArrayOf(4, 5))

        val second = store()
        assertContentEquals(byteArrayOf(1, 2), second.photo(collection, id, PhotoSize.Full))
        assertContentEquals(byteArrayOf(3), second.photo(collection, id, PhotoSize.Thumbnail))
        assertContentEquals(byteArrayOf(4, 5), second.file(collection, secondId))
        val photos = second.photoUploads(collection, null, 10)
        assertEquals(listOf(id to queued), photos.map { it.id to it.queuedAt })
        assertEquals(listOf(secondId to queued), second.fileUploads(collection, null, 10).map { it.id to it.queuedAt })
        // The mark is kept too, so a store opened later can take the entry off the list
        second.unlistPhotoUploads(collection, photos)
        assertTrue(store().photoUploads(collection, null, 10).isEmpty())
    }

    @Test
    fun theFirstWriteClearsWhatACrashLeftBehind() = runBlocking {
        val leftover = root.resolve("tmp").resolve("half-written")
        Files.createDirectories(leftover.parent)
        Files.write(leftover, byteArrayOf(1))

        val store = store()
        assertTrue(Files.exists(leftover))
        store.putFetchedFile(collection, id, byteArrayOf(2))
        assertFalse(Files.exists(leftover))
    }

    @Test
    fun noTemporaryFileIsLeftAfterAWrite() = runBlocking {
        val store = store()
        store.putPhoto(collection, id, byteArrayOf(1), byteArrayOf(2))
        store.putPhoto(collection, id, byteArrayOf(3), byteArrayOf(4))
        store.putFile(collection, id, byteArrayOf(5))
        assertTrue(temporaryFiles().isEmpty())
    }

    @Test
    fun anEntryThatCannotBeReadCountsAsQueuedLongAgo() = runBlocking {
        val store = store()
        store.putFile(collection, id, byteArrayOf(1))
        Files.write(root.resolve("local").resolve("file-uploads").resolve(id), byteArrayOf(-1, 0))
        val listed = store.fileUploads(collection, null, 10)
        assertEquals(listOf(id to Instant.fromEpochMilliseconds(0)), listed.map { it.id to it.queuedAt })
        store.unlistFileUploads(collection, listed)
        assertTrue(store.fileUploads(collection, null, 10).isEmpty())
    }

    @Test
    fun aFileWithANameNoRecordCanHaveNeverStopsTheClearing() = runBlocking {
        val store = store()
        store.putFetchedPhoto(collection, id, PhotoSize.Full, byteArrayOf(1))
        store.putPhoto(collection, secondId, byteArrayOf(2), null)
        store.putFetchedFile(collection, secondId, byteArrayOf(3))
        val empty = "00000000-0000-0000-0000-000000000000"
        for (name in listOf("photos/$id.full.part", "photos/x", "photos/$empty.full", "files/x y", "files/$empty", "photo-uploads/x")) {
            val file = root.resolve("local").resolve(name)
            Files.createDirectories(file.parent)
            Files.write(file, byteArrayOf(9))
        }
        val asked = mutableSetOf<String>()
        store.clearSent(collection) { asked += it.id; it.kind == "files" }
        assertEquals(setOf(id, secondId), asked)
        val left = root.resolve("local").toFile().walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        // What is on the list, and what has a record.
        assertEquals(setOf("$secondId.full", secondId), left)
    }

    @Test
    fun aCollectionIdThatIsNotAPlainNameIsRejected() = runBlocking {
        val store = store()
        for (name in listOf("../x", "a/b", "a\\b", ".", "..", "tmp", "TMP", "a".repeat(101))) {
            val space = RecordSpace(RecordOwner.Collection, name)
            assertFailsWith<IllegalArgumentException> { store.putFile(space, id, byteArrayOf(1)) }
            assertFailsWith<IllegalArgumentException> { store.fileUploads(space, null, 1) }
            assertFailsWith<IllegalArgumentException> { store.clear(space) }
        }
        assertFalse(Files.exists(root))
        assertFalse(Files.exists(folder.resolve("x")))
    }
}
