package app.stikling.storage

import app.stikling.core.media.MediaUpload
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
    fun aNewStoreOnTheSameRootReadsWhatWasWritten() = runBlocking {
        val first = store()
        first.putPhoto(collection, id, byteArrayOf(1, 2), byteArrayOf(3))
        first.putFile(collection, secondId, byteArrayOf(4, 5))

        val second = store()
        assertContentEquals(byteArrayOf(1, 2), second.photo(collection, id, PhotoSize.Full))
        assertContentEquals(byteArrayOf(3), second.photo(collection, id, PhotoSize.Thumbnail))
        assertContentEquals(byteArrayOf(4, 5), second.file(collection, secondId))
        assertEquals(listOf(MediaUpload(id, queued)), second.photoUploads(collection, null, 10))
        assertEquals(listOf(MediaUpload(secondId, queued)), second.fileUploads(collection, null, 10))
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
        assertEquals(
            listOf(MediaUpload(id, Instant.fromEpochMilliseconds(0))),
            store.fileUploads(collection, null, 10),
        )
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
