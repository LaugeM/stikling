package app.stikling.storage.backup

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.EarlierRestoreUnfinishedException
import app.stikling.storage.FileMediaStore
import app.stikling.storage.RestoreCleanupException
import app.stikling.storage.contract.MemoryRecordStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue

/** What happens when the records of a restore have committed and moving its media into place fails. */
class RestoreCleanupTest : TempFolders() {

    private suspend fun backup(plant: Int, photo: Int): File {
        val source = Device()
        source.plant(plant)
        source.photo(photo, plant = plant)
        source.images(photo)
        val into = folder()
        return File(into, export(source, into).fileNames.single())
    }

    private suspend fun ids(store: RecordStore, kind: String) = store.list(collection, kind).map { it.key.id }

    @Test
    fun aFailedInstallAfterTheCommitBlocksTheNextRestoreWithItsOwnErrorUntilARestart() = runTest {
        val first = backup(plant = 1, photo = 2)
        val second = backup(plant = 3, photo = 4)
        val root = folder()
        val store = MemoryRecordStore()
        val device = Device(store, FileMediaStore(root.toPath(), Dispatchers.IO))
        // A non-empty directory where the thumbnail belongs makes moving the staged one fail.
        val blocker = root.resolve(collection.id).resolve("photos").resolve("${uuid(2)}.thumb")
        File(blocker, "keep").apply { parentFile.mkdirs() }.writeText("x")

        assertFailsWith<RestoreCleanupException> { restore(first, device) }
        assertEquals(listOf(uuid(1)), ids(store, "plants"))
        assertEquals(listOf(uuid(2)), ids(store, "photos"))

        // Nothing of the second backup was restored, and the person is told the first has to finish.
        assertFailsWith<EarlierRestoreUnfinishedException> { restore(second, device) }
        assertEquals(listOf(uuid(1)), ids(store, "plants"))
        assertEquals(listOf(uuid(2)), ids(store, "photos"))

        blocker.deleteRecursively()
        val reopened = FileMediaStore(root.toPath(), Dispatchers.IO)
        reopened.recoverRestores(store)
        assertNotNull(reopened.photo(collection, uuid(2), PhotoSize.Full))
        assertEquals(listOf(uuid(2)), reopened.photoUploads(collection, null, 10).map { it.id })
        assertEquals(emptyList(), File(root, "${collection.id}/restore").list().orEmpty().toList())

        restore(second, Device(store, reopened))
        assertEquals(listOf(uuid(1), uuid(3)), ids(store, "plants").sorted())
        assertContentEquals(webp("full 4"), reopened.photo(collection, uuid(4), PhotoSize.Full))
    }

    // Windows ignores permission flags on folders, and a superuser ignores them everywhere. Those tests
    // are reported as skipped there.
    private fun permissionsAreEnforced(): Boolean {
        val probe = folder()
        try {
            probe.setWritable(false)
            probe.setReadable(false)
            return !Files.isWritable(probe.toPath()) && !Files.isReadable(probe.toPath())
        } finally {
            probe.setReadable(true)
            probe.setWritable(true)
        }
    }

    /** Runs a restore that commits and then, in [afterCommit], gets its staged folder into a bad state. */
    private suspend fun restoreThatCannotCleanUp(afterCommit: (staged: File) -> Unit, undo: (staged: File) -> Unit) {
        val zip = backup(plant = 1, photo = 2)
        val root = folder()
        val store = MemoryRecordStore()
        val media = FileMediaStore(root.toPath(), Dispatchers.IO)
        val batches = root.resolve(collection.id).resolve("restore")
        var staged: File? = null
        val interrupted = object : RecordStore by store {
            override suspend fun saveRestore(
                records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit,
            ) {
                store.saveRestore(records, originals, batch, checkActive)
                staged = batches.resolve(checkNotNull(batch).id).also(afterCommit)
            }
        }
        try {
            assertFailsWith<RestoreCleanupException> { restore(zip, Device(interrupted, media)) }
            assertEquals(listOf(uuid(2)), ids(store, "photos"))
        } finally {
            staged?.let(undo)
            batches.setWritable(true)
        }
        // A restart finishes what is left.
        FileMediaStore(root.toPath(), Dispatchers.IO).recoverRestores(store)
        assertEquals(emptyList(), batches.list().orEmpty().toList())
    }

    @Test
    fun aFailureToDeleteTheStagedFolderAfterTheCommitAsksToReopenToo() {
        assumeTrue(permissionsAreEnforced())
        runTest {
            // Deleting an entry needs write access to the folder that holds it.
            restoreThatCannotCleanUp(
                afterCommit = { it.parentFile.setWritable(false) },
                undo = { it.parentFile.setWritable(true) },
            )
        }
    }

    @Test
    fun aStagedSubfolderThatCannotBeListedGivesTheSameMessageNotAnUncheckedError() {
        assumeTrue(permissionsAreEnforced())
        runTest {
            // Files.walk reports this as an UncheckedIOException, which the person would see as a failed restore.
            restoreThatCannotCleanUp(
                afterCommit = {
                    val stuck = File(it, "stuck").apply { mkdirs() }
                    File(stuck, "entry").writeText("x")
                    stuck.setReadable(false)
                    stuck.setExecutable(false)
                },
                undo = {
                    File(it, "stuck").setReadable(true)
                    File(it, "stuck").setExecutable(true)
                },
            )
        }
    }
}
