package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.tour.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.FileSyncResult
import app.stikling.core.sync.Me
import app.stikling.core.sync.MediaServer
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.MediaSyncResult
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PhotoSyncResult
import app.stikling.core.sync.PullResponse
import app.stikling.core.sync.PushResponse
import app.stikling.core.sync.StoredPhoto
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncHttpException
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.SyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val bytes = byteArrayOf(1)

class SyncEngineMediaTest {
    private val records = MemoryRecordStore()
    private val media = MemoryMediaStore { start }
    private val server = FakeMediaServer()
    private var incoming = emptyList<SyncRecord>()
    private var role = CollectionRole.Editor

    private val api = object : SyncServer {
        override suspend fun getMe() = Me(ME, listOf(Membership(COLLECTION, "Home", role)))

        override suspend fun pull(collectionId: String, after: Long) =
            PullResponse(if (after == 0L) incoming else emptyList(), incoming.size.toLong(), false)

        override suspend fun push(collectionId: String, records: List<SyncRecord>): PushResponse {
            server.calls += "push records"
            return PushResponse(emptyList(), emptyList())
        }

        override suspend fun getSettings(): String? = null

        override suspend fun putSettings(settings: String, first: Boolean): String = settings
    }

    private fun engine(mediaServer: MediaServer = server) = SyncEngine(
        records,
        api,
        TimeZone.UTC,
        MediaSync(records, media, mediaServer, TimeZone.UTC) { start },
    ) { start }

    private fun failing(error: Exception) = object : MediaServer by server {
        override suspend fun storedPhotos(collectionId: String, ids: List<String>): List<StoredPhoto> = throw error
    }

    private suspend fun synced() {
        records.saveSyncState(home, SyncState(0, SyncKinds.all.joinToString(",")))
    }

    private suspend fun unsentPhoto() {
        records.saveLocal(listOf(record("photos", 1)))
        media.putPhoto(home, id(1), bytes, bytes)
    }

    private fun deletion(kind: String, n: Int): SyncRecord {
        val at = "2026-11-02T12:00:00Z"
        return SyncRecord(kind, record(kind, n, deletedAt = at, updatedAt = at).json)
    }

    @Test
    fun syncAndReloadFinishWhenRemovalHoldsBothLocks() = runTest {
        val words = ExampleWords("Demo", "Baby", "First", "Tip", "sample", "Jar", "m", "y", "c", "m1", "y1", "d", "f", "r")
        val tour = ExampleTour(records, media, home)
        suspend fun load() = tour.start(start, TimeZone.UTC, ME, words, { BundledShot(bytes, bytes, 1, 1) }, {}) {}
        synced()
        load()
        val resume = CompletableDeferred<Unit>()
        val paused = object : RecordStore by records {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "timeline") resume.await()
                return records.list(space, kind)
            }
        }
        incoming = listOf(SyncRecord("plants", record("plants", 99).json))
        withTimeout(10_000) {
            // Run each up to its first suspension so both callers queue behind removal.
            val removal = async(start = CoroutineStart.UNDISPATCHED) {
                ExampleTour(paused, media, home).remove(start, TimeZone.UTC, {}) {}
            }
            val sync = async(start = CoroutineStart.UNDISPATCHED) { engine().syncAll() }
            val reload = async(start = CoroutineStart.UNDISPATCHED) { load() }
            resume.complete(Unit)
            removal.await()
            assertEquals(TourRoute.Full, reload.await())
            assertTrue(COLLECTION in sync.await().collections)
        }
        assertTrue(records.list(home, "plants").any { it.key.id == id(99) })
        assertEquals(5, records.list(home, "photos").count { it.isLiveForLinks() })
    }

    @Test
    fun mediaRunsAfterTheRecordsWithThePersonsRole() = runTest {
        role = CollectionRole.Helper
        records.saveLocal(listOf(record("photos", 1, createdBy = ME), record("photos", 2, createdBy = SOMEONE)))
        records.saveLocal(listOf(record("files", 3)))
        media.putPhoto(home, id(1), bytes, bytes)
        media.putPhoto(home, id(2), bytes, bytes)
        media.putFile(home, id(3), bytes)

        val result = engine().syncAll().collections.getValue(COLLECTION)

        assertEquals(MediaSyncResult(PhotoSyncResult(1, 0, false), FileSyncResult(0, false)), result.media)
        assertEquals("push records", server.calls.first())
        assertEquals(
            listOf("put thumb ${id(1)}", "put full ${id(1)}"),
            server.calls.filter { it.startsWith("put ") },
        )
    }

    @Test
    fun anEditorCanSendTheRecordsAndBytesThatWaitedWhileTheyWereAHelper() = runTest {
        synced()
        records.saveLocal(listOf(record("photos", 1, createdBy = SOMEONE), record("files", 2)))
        media.putPhoto(home, id(1), bytes, bytes)
        media.putFile(home, id(2), bytes)
        role = CollectionRole.Helper
        repeat(2) {
            val result = engine().syncAll().collections.getValue(COLLECTION)
            assertEquals(2, result.blocked)
            assertFalse(result.more)
            assertEquals(2, records.onlyHere(home).turnedAway.size)
            assertEquals(1, records.onlyHere(home).media.size)
            assertTrue(server.calls.none { it.startsWith("put ") || it == "push records" })
        }

        role = CollectionRole.Editor
        val result = engine().syncAll().collections.getValue(COLLECTION)
        assertEquals(2, result.sent)
        assertEquals(1, result.media?.photos?.uploaded)
        assertEquals(1, result.media?.files?.uploaded)
        assertTrue(records.onlyHere(home).records.isEmpty())
        assertTrue(records.onlyHere(home).media.isEmpty())
        assertEquals(0, engine().syncAll().collections.getValue(COLLECTION).sent)
        assertEquals(3, server.calls.count { it.startsWith("put ") })
    }

    @Test
    fun startingOverQueuesTheImagesAndFiles() = runTest {
        records.saveLocal(listOf(record("photos", 1), record("files", 2)))
        media.putPhoto(home, id(1), bytes, bytes, queue = false)
        media.putFetchedFile(home, id(2), bytes)

        val result = engine().syncAll().collections.getValue(COLLECTION)

        assertEquals(MediaSyncResult(PhotoSyncResult(1, 0, false), FileSyncResult(1, false)), result.media)
        assertEquals(setOf(id(2)), server.files.keys)
        assertTrue((id(1) to PhotoSize.Full) in server.photos)
    }

    @Test
    fun startingOverStoppedHalfwayKeepsTheNotesOfWhatIsOnlyHere() = runTest {
        val photo = record("photos", 1)
        records.saveLocal(listOf(photo))
        media.putPhoto(home, id(1), bytes, bytes, queue = false)
        records.noteMediaOnlyHere(listOf(photo.key))
        val stopped = object : MediaStore by media {
            override suspend fun queueAll(space: RecordSpace) = throw IllegalStateException("Stopped")
        }
        SyncEngine(records, api, TimeZone.UTC, MediaSync(records, stopped, server, TimeZone.UTC) { start }) { start }.syncAll()

        assertEquals(listOf(photo.key), records.mediaOnlyHere(home))
    }

    @Test
    fun photosAndFilesArrivingDeletedFreeTheirBytes() = runTest {
        synced()
        records.saveLocal(listOf(record("photos", 1), record("files", 2)))
        media.putPhoto(home, id(1), bytes, bytes, queue = false)
        media.putFile(home, id(2), bytes)
        incoming = listOf(deletion("photos", 1), deletion("files", 2))

        engine().syncAll()

        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Thumbnail))
        assertFalse(media.hasFile(home, id(2)))
    }

    @Test
    fun aDeletionThatDidntWinKeepsTheImages() = runTest {
        synced()
        records.saveLocal(listOf(record("photos", 1, updatedAt = "2026-11-03T12:00:00Z")))
        media.putPhoto(home, id(1), bytes, bytes, queue = false)
        incoming = listOf(deletion("photos", 1))

        engine().syncAll()

        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Full))
    }

    @Test
    fun aFailingMediaSyncKeepsTheRecordResult() = runTest {
        synced()
        unsentPhoto()

        for (error in listOf(SyncHttpException(403), SyncHttpException(500), IllegalStateException("No network"))) {
            records.saveLocal(listOf(record("photos", 1)))
            val run = engine(failing(error)).syncAll()
            val result = run.collections.getValue(COLLECTION)
            assertEquals(1, result.sent)
            // The photos failed; the files had nothing to send, so their result stands
            assertEquals(true, result.media?.photos?.failed)
            assertEquals(false, result.media?.files?.failed)
            assertTrue(run.failed.isEmpty())
        }
    }

    @Test
    fun aSignedOutAnswerFromTheMediaSyncPropagates() = runTest {
        unsentPhoto()

        val run = engine(failing(SyncHttpException(401))).syncAll()

        assertEquals(mapOf(COLLECTION to 401), run.failed)
        assertTrue(run.collections.isEmpty())
    }

    @Test
    fun cancellingTheMediaSyncPropagates() = runTest {
        unsentPhoto()

        assertFailsWith<CancellationException> {
            engine(failing(CancellationException("Stopped"))).syncAll()
        }
    }
}
