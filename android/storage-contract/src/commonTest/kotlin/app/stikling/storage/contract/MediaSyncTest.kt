package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.DeletedMedia
import app.stikling.core.sync.FileSyncResult
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PhotoSyncResult
import app.stikling.core.sync.RefusedUploads
import app.stikling.core.sync.SyncHttpException
import app.stikling.core.sync.UploadOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val full = byteArrayOf(-1, -40, -1, 1, 2)
private val thumb = byteArrayOf(-1, -40, -1, 3)

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSyncTest {
    private var time = start
    private val records = MemoryRecordStore()
    private val media = MemoryMediaStore { time }
    private val server = FakeMediaServer()

    private var refusals = RefusedUploads()

    private fun sync(store: MediaStore = media, recordStore: RecordStore = records) =
        MediaSync(recordStore, store, server, TimeZone.UTC, refusals = refusals) { time }

    private fun sweep(recordStore: RecordStore = records, store: MediaStore = media) = DeletedMedia(recordStore, store, TimeZone.UTC)

    private suspend fun upload(role: CollectionRole = CollectionRole.Editor) = sync().syncPhotos(COLLECTION, ME, role)

    private suspend fun uploadFiles() = sync().syncFiles(COLLECTION, CollectionRole.Editor)

    private suspend fun photo(n: Int, createdBy: String? = ME, deletedAt: String? = null) {
        records.saveLocal(listOf(record("photos", n, deletedAt, createdBy)))
    }

    private suspend fun takenPhoto(n: Int, createdBy: String? = ME) {
        photo(n, createdBy)
        media.putPhoto(home, id(n), full, thumb)
    }

    private suspend fun addedFile(n: Int) {
        records.saveLocal(listOf(record("files", n)))
        media.putFile(home, id(n), full)
    }

    private fun spelled(kind: String, n: Int, fields: String) =
        RawRecord.read(home, kind, """{"id":"${id(n)}","updatedAt":"2026-11-01T12:00:00Z",$fields}""")

    /** The server took the records, as sync does before the images. */
    private suspend fun recordsSent() =
        records.markSent(records.pending(home, setOf("photos", "files"), 1000, null))

    private suspend fun delete(kind: String, n: Int) {
        val path = listOf(JsonStep.Field("deletedAt"))
        records.edit(record(kind, n).key, listOf(JsonEdit.Set(path, JsonPrimitive("2026-12-01T10:00:00Z"))))
    }

    /** Put back as the app does it: the record is written live and the photo queued, under the lock. */
    private suspend fun putBack(n: Int) = media.withSpaceLock(home) {
        records.saveLocal(listOf(record("photos", n, createdBy = ME, updatedAt = "2026-12-02T10:00:00Z")))
        media.queuePhotoUpload(home, id(n))
    }

    private suspend fun isDeleted(kind: String, n: Int) =
        records.findMany(home, kind, listOf(id(n))).single().data["deletedAt"].let { it != null && it != JsonNull }

    private suspend fun listedPhotos() = media.photoUploads(home, null, 1000).map { it.id }

    private suspend fun listedFiles() = media.fileUploads(home, null, 1000).map { it.id }

    private fun puts() = server.calls.filter { it.startsWith("put") }

    private fun storedCalls() = server.calls.filter { it.startsWith("stored") }

    @Test
    fun whatOnlySyncCallsDeletedIsRememberedWhenItComesOffTheUploadList() = runTest {
        for (n in 1..3) takenPhoto(n)
        for (n in 4..5) addedFile(n)
        // As the server has them after sync, which reads the exact name
        val shown = "\"deletedAt\":\"2026-12-01T10:00:00Z\",\"DeletedAt\":null"
        records.saveLocal(listOf(
            spelled("photos", 1, "\"createdBy\":\"$ME\",$shown"),
            spelled("photos", 2, "\"createdBy\":\"someone else\",$shown"),
            spelled("files", 4, shown),
        ))
        delete("photos", 3)
        delete("files", 5)
        recordsSent()

        // A helper doesn't have the server take what someone else added
        upload(CollectionRole.Helper)
        uploadFiles()

        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
        assertEquals(setOf("photos" to id(1), "photos" to id(2), "files" to id(4)), notes().map { it.kind to it.id }.toSet())
    }

    @Test
    fun theThumbnailGoesUpBeforeTheFullImage() = runTest {
        takenPhoto(1)
        assertEquals(PhotoSyncResult(1, 0, false), upload())
        assertEquals(listOf("put thumb ${id(1)}", "put full ${id(1)}"), puts())
        assertContentEquals(full, server.photos[id(1) to PhotoSize.Full])
        assertContentEquals(thumb, server.photos[id(1) to PhotoSize.Thumbnail])
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun sizesTheServerHasAreNotSentAgain() = runTest {
        for (n in 1..3) takenPhoto(n)
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        server.photos[id(2) to PhotoSize.Full] = full
        server.photos[id(3) to PhotoSize.Thumbnail] = thumb
        server.photos[id(3) to PhotoSize.Full] = full
        assertEquals(2, upload().uploaded)
        assertEquals(listOf("put full ${id(1)}", "put thumb ${id(2)}"), puts())
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun imagesThatArentHereComeOffWithoutBeingSent() = runTest {
        takenPhoto(1)
        val noBytes = object : MediaStore by media {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? = null
        }
        assertEquals(0, sync(noBytes).syncPhotos(COLLECTION, ME, CollectionRole.Editor).uploaded)
        assertTrue(puts().isEmpty())
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun notYetKeepsThePhotoAndOnTheThumbnailSkipsTheFullImage() = runTest {
        takenPhoto(1)
        server.photoAnswer = { _, _ -> UploadOutcome.NotYet }
        assertEquals(0, upload().uploaded)
        assertEquals(listOf("put thumb ${id(1)}"), puts())
        assertEquals(listOf(id(1)), listedPhotos())

        // Not yet on the full size still counts the thumbnail that went up.
        server.photoAnswer = { _, size ->
            if (size == PhotoSize.Full) UploadOutcome.NotYet else UploadOutcome.Uploaded
        }
        assertEquals(1, upload().uploaded)
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun goneAndForbiddenStopThePhotoAndTakeItOff() = runTest {
        for (outcome in listOf(UploadOutcome.Gone, UploadOutcome.Forbidden)) {
            takenPhoto(1)
            recordsSent()
            server.calls.clear()
            server.photoAnswer = { _, _ -> outcome }
            assertEquals(0, upload().uploaded)
            assertEquals(listOf("put thumb ${id(1)}"), puts())
            assertTrue(listedPhotos().isEmpty())
        }
    }

    @Test
    fun whatIsPutBackHereWaitsWhileItsRecordIsRefused() = runTest {
        takenPhoto(1)
        addedFile(2)
        for (outcome in listOf(UploadOutcome.Gone, UploadOutcome.Forbidden)) {
            server.photoAnswer = { _, _ -> outcome }
            server.fileAnswer = { outcome }
            assertEquals(PhotoSyncResult(0, 0, false), upload())
            assertEquals(FileSyncResult(0, false), uploadFiles())
            assertEquals(listOf(id(1)), listedPhotos())
            assertEquals(listOf(id(2)), listedFiles())
        }

        // The details are put right, so the records reach the server and the images and files follow.
        recordsSent()
        server.photoAnswer = { _, _ -> UploadOutcome.Uploaded }
        server.fileAnswer = { UploadOutcome.Uploaded }
        assertEquals(1, upload().uploaded)
        assertEquals(1, uploadFiles().uploaded)
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    /** The server refused the records as they are now, as sync notes before the images. */
    private suspend fun recordsRefused() = records.noteRefused(
        records.pending(home, setOf("photos", "files"), 1000, null).map { WaitingItem(it.key, it.mark) },
    )

    @Test
    fun whatWaitsForARefusedRecordIsSentOnceAndAgainWhenTheRecordIsAccepted() = runTest {
        for (outcome in listOf(UploadOutcome.NotYet, UploadOutcome.Gone, UploadOutcome.Forbidden)) {
            takenPhoto(1)
            addedFile(2)
            server.photos.clear()
            server.files.clear()
            server.calls.clear()
            server.photoAnswer = { _, _ -> outcome }
            server.fileAnswer = { outcome }
            repeat(3) {
                recordsRefused()
                upload()
                uploadFiles()
            }
            assertEquals(listOf("put thumb ${id(1)}", "put file ${id(2)}"), puts())
            assertEquals(listOf(id(1)), listedPhotos())
            assertEquals(listOf(id(2)), listedFiles())
            assertTrue(notes().isEmpty())

            recordsSent()
            server.photoAnswer = { _, _ -> UploadOutcome.Uploaded }
            server.fileAnswer = { UploadOutcome.Uploaded }
            assertEquals(1, upload().uploaded)
            assertEquals(1, uploadFiles().uploaded)
            assertTrue(listedPhotos().isEmpty())
            assertTrue(listedFiles().isEmpty())
        }
    }

    @Test
    fun whatTheServerHasTheRecordOfIsSentAlthoughAChangeToItIsRefused() = runTest {
        takenPhoto(1)
        addedFile(2)
        recordsRefused()
        assertEquals(1, upload().uploaded)
        assertEquals(1, uploadFiles().uploaded)
    }

    @Test
    fun whatWaitsForARecordThatIsOnlyNewIsTriedInEverySync() = runTest {
        takenPhoto(1)
        addedFile(2)
        server.photoAnswer = { _, _ -> UploadOutcome.NotYet }
        server.fileAnswer = { UploadOutcome.NotYet }
        repeat(2) {
            upload()
            uploadFiles()
        }
        assertEquals(4, puts().size)
    }

    @Test
    fun aRefusedPhotoStaysListedAndIsNotSentAgainUntilItIsQueuedOrTheAppRestarts() = runTest {
        takenPhoto(1)
        takenPhoto(2)
        val both = listOf("put thumb ${id(1)}", "put full ${id(1)}")
        server.photoAnswer = { photo, _ -> if (photo == id(1)) UploadOutcome.Refused else UploadOutcome.Uploaded }
        assertEquals(PhotoSyncResult(1, 0, false, refused = 1), upload())
        assertEquals(both, puts().take(2))
        assertEquals(listOf(id(1)), listedPhotos())

        server.calls.clear()
        assertEquals(PhotoSyncResult(0, 0, false, refused = 1), upload())
        assertTrue(puts().isEmpty())

        media.putPhoto(home, id(1), full, thumb)
        assertEquals(1, upload().refused)
        assertEquals(both, puts())

        server.calls.clear()
        refusals = RefusedUploads()
        server.photoAnswer = { _, _ -> UploadOutcome.Uploaded }
        assertEquals(PhotoSyncResult(1, 0, false), upload())
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun aPhotoWithOneRefusedSizeStillCountsAsRefused() = runTest {
        takenPhoto(1)
        server.photoAnswer = { _, size ->
            if (size == PhotoSize.Thumbnail) UploadOutcome.Refused else UploadOutcome.Uploaded
        }
        assertEquals(PhotoSyncResult(1, 0, false, refused = 1), upload())
        assertEquals(PhotoSyncResult(0, 0, false, refused = 1), upload())

        // Another device sent the missing one.
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        server.photos[id(1) to PhotoSize.Full] = full
        assertEquals(PhotoSyncResult(0, 0, false), upload())
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun resumingAnInterruptedFullUploadDoesNotSendTheRefusedThumbnailAgain() = runTest {
        takenPhoto(1)
        server.photoAnswer = { _, size ->
            if (size == PhotoSize.Thumbnail) UploadOutcome.Refused else error("Synthetic connection loss")
        }
        assertFailsWith<IllegalStateException> { upload() }
        assertEquals(listOf(id(1)), listedPhotos())
        server.calls.clear()
        server.photoAnswer = { _, size -> if (size == PhotoSize.Thumbnail) UploadOutcome.Refused else UploadOutcome.Uploaded }

        assertEquals(PhotoSyncResult(1, 0, false, refused = 1), upload())
        assertEquals(listOf("put full ${id(1)}"), puts())
        assertContentEquals(full, server.photos[id(1) to PhotoSize.Full])
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun aRefusedFullSizeDoesNotHoldBackAMissingThumbnail() = runTest {
        takenPhoto(1)
        server.photoAnswer = { _, size -> if (size == PhotoSize.Full) UploadOutcome.Refused else UploadOutcome.Uploaded }
        assertEquals(PhotoSyncResult(1, 0, false, refused = 1), upload())
        server.photos.remove(id(1) to PhotoSize.Thumbnail)
        server.calls.clear()

        assertEquals(PhotoSyncResult(1, 0, false, refused = 1), upload())
        assertEquals(listOf("put thumb ${id(1)}"), puts())
        assertContentEquals(thumb, server.photos[id(1) to PhotoSize.Thumbnail])
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun aRefusedPhotoOrFileThatIsDeletedComesOff() = runTest {
        takenPhoto(1)
        addedFile(2)
        server.photoAnswer = { _, _ -> UploadOutcome.Refused }
        server.fileAnswer = { UploadOutcome.Refused }
        assertEquals(1, upload().refused)
        assertEquals(1, uploadFiles().refused)
        delete("photos", 1)
        delete("files", 2)
        assertEquals(0, upload().refused)
        assertEquals(0, uploadFiles().refused)
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun aFullCollectionStopsAtOnceAndKeepsTheRestListed() = runTest {
        for (n in 1..3) takenPhoto(n)
        server.photoAnswer = { photo, _ -> if (photo == id(2)) UploadOutcome.Full else UploadOutcome.Uploaded }
        assertEquals(PhotoSyncResult(1, 0, true), upload())
        assertEquals(listOf("put thumb ${id(1)}", "put full ${id(1)}", "put thumb ${id(2)}"), puts())
        assertEquals(listOf(id(2), id(3)), listedPhotos())
    }

    @Test
    fun aDeletedPhotoOrFileIsNeverSentAndComesOff() = runTest {
        takenPhoto(1)
        addedFile(2)
        delete("photos", 1)
        delete("files", 2)
        assertEquals(PhotoSyncResult(0, 0, false), upload())
        assertEquals(FileSyncResult(0, false), uploadFiles())
        assertTrue(puts().isEmpty())
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
        // The bytes stay for Put back, which lists them again.
        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Full))
        putBack(1)
        assertEquals(1, upload().uploaded)
    }

    @Test
    fun aPhotoOrFileDeletedWhileAnotherIsSentIsNotSent() = runTest {
        takenPhoto(1)
        takenPhoto(2)
        addedFile(3)
        addedFile(4)
        val deleting = object : MediaStore by media {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
                if (id == id(1)) delete("photos", 2)
                return media.photo(space, id, size)
            }

            override suspend fun file(space: RecordSpace, id: String): ByteArray? {
                if (id == id(3)) delete("files", 4)
                return media.file(space, id)
            }
        }
        val result = sync(deleting).sync(COLLECTION, ME, CollectionRole.Editor)
        assertEquals(listOf(1, 1), listOf(result.photos.uploaded, result.files.uploaded))
        assertEquals(listOf("put thumb ${id(1)}", "put full ${id(1)}", "put file ${id(3)}"), puts())
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun aLongListIsSentInPages() = runTest {
        for (n in 1..450) takenPhoto(n)
        assertEquals(450, upload().uploaded)
        assertEquals(listOf("stored photos 200", "stored photos 200", "stored photos 50"), storedCalls())
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun anUploadWithoutARecordWaitsFifteenMinutesBeforeItIsDropped() = runTest {
        media.putPhoto(home, id(1), full, thumb)
        time = start + 10.minutes
        media.putPhoto(home, id(2), full, thumb)
        time = start + 15.minutes
        upload()
        assertEquals(listOf(id(1), id(2)), listedPhotos())

        time = start + 15.minutes + 1.seconds
        upload()
        assertEquals(listOf(id(2)), listedPhotos())
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun aViewerSendsNothing() = runTest {
        takenPhoto(1)
        assertEquals(PhotoSyncResult(0, 0, false), upload(CollectionRole.Viewer))
        assertTrue(server.calls.isEmpty())
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun aHelperSendsWhatTheyAddedAndUnlistsTheRest() = runTest {
        takenPhoto(1, createdBy = ME.uppercase())
        takenPhoto(2, createdBy = SOMEONE)
        takenPhoto(3, createdBy = null)
        media.putPhoto(home, id(4), full, thumb)
        assertEquals(1, upload(CollectionRole.Helper).uploaded)
        assertEquals(listOf("put thumb ${id(1)}", "put full ${id(1)}"), puts())
        assertEquals(listOf(id(4)), listedPhotos())
    }

    @Test
    fun whatComesOffWithoutReachingTheServerIsRememberedAsOnlyHere() = runTest {
        for (n in 1..3) takenPhoto(n, createdBy = SOMEONE)
        delete("photos", 2)
        server.photos[id(3) to PhotoSize.Full] = full
        upload(CollectionRole.Helper)
        assertTrue(listedPhotos().isEmpty())
        assertEquals(listOf(record("photos", 1).key), notes())

        takenPhoto(4)
        takenPhoto(5)
        addedFile(6)
        server.photoAnswer = { photo, _ -> if (photo == id(4)) UploadOutcome.Forbidden else UploadOutcome.Gone }
        server.fileAnswer = { UploadOutcome.Forbidden }
        recordsSent()
        upload()
        uploadFiles()
        assertEquals(
            listOf(record("files", 6).key, record("photos", 1).key, record("photos", 4).key),
            notes(),
        )
    }

    private suspend fun notes() = records.onlyHere(home).media.map { it.key }

    @Test
    fun aNoteIsForgottenWhenTheServerHasTheImageOrItIsGoneFromHere() = runTest {
        for (n in 1..4) takenPhoto(n)
        for (n in 5..7) addedFile(n)
        records.noteMediaOnlyHere((1..4).map { record("photos", it).key } + (5..7).map { record("files", it).key })
        // One is there already, one gets there now, and one still can't.
        server.photos[id(1) to PhotoSize.Full] = full
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        server.photoAnswer = { photo, _ -> if (photo == id(3)) UploadOutcome.NotYet else UploadOutcome.Uploaded }
        media.unlistPhotoUploads(home, media.photoUploads(home, null, 10).filter { it.id == id(4) })
        delete("photos", 4)
        server.files[id(5)] = full
        server.fileAnswer = { if (it == id(7)) UploadOutcome.Refused else UploadOutcome.Uploaded }
        upload()
        uploadFiles()
        assertEquals(listOf(record("files", 7).key, record("photos", 3).key, record("photos", 4).key), notes())

        sweep().freeDeleted(home, time + 1000.minutes)
        assertEquals(listOf(record("files", 7).key, record("photos", 3).key), notes())
    }

    @Test
    fun aForbiddenPhotoAndFileResumeFromTheirNotesAfterTheRecordsWereAccepted() = runTest {
        takenPhoto(1)
        addedFile(2)
        recordsSent()
        server.photoAnswer = { _, _ -> UploadOutcome.Forbidden }
        server.fileAnswer = { UploadOutcome.Forbidden }
        upload()
        uploadFiles()
        assertEquals(listOf("put thumb ${id(1)}", "put file ${id(2)}"), puts())
        assertEquals(2, notes().size)
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())

        server.photoAnswer = { _, _ -> UploadOutcome.Uploaded }
        server.fileAnswer = { UploadOutcome.Uploaded }
        sync().sync(COLLECTION, ME, CollectionRole.Viewer)
        assertEquals(2, puts().size)
        assertEquals(1, upload().uploaded)
        assertEquals(1, uploadFiles().uploaded)
        assertContentEquals(full, server.photos[id(1) to PhotoSize.Full])
        assertContentEquals(full, server.files[id(2)])
        assertTrue(notes().isEmpty())
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun aRestoredThumbnailWithoutAFullImageResumesOnlyOnce() = runTest {
        photo(1, createdBy = SOMEONE)
        media.putFetchedPhoto(home, id(1), PhotoSize.Thumbnail, thumb)
        media.queuePhotoUpload(home, id(1))
        recordsSent()
        upload(CollectionRole.Helper)
        assertEquals(1, notes().size)
        assertEquals(1, upload().uploaded)
        assertTrue(notes().isEmpty())
        server.calls.clear()
        upload()
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun aForbiddenThumbnailIsNoLossWhenTheServerHasTheWholeImage() = runTest {
        takenPhoto(1)
        recordsSent()
        server.photos[id(1) to PhotoSize.Full] = full
        server.photoAnswer = { _, _ -> UploadOutcome.Forbidden }
        upload()
        assertTrue(listedPhotos().isEmpty())
        assertTrue(notes().isEmpty())
    }

    @Test
    fun aRefusedUploadIsRememberedWithTheMarkItHad() = runTest {
        takenPhoto(1)
        addedFile(2)
        server.photoAnswer = { _, _ -> UploadOutcome.Refused }
        server.fileAnswer = { UploadOutcome.Refused }
        upload()
        uploadFiles()
        val listed = media.photoUploads(home, null, 10).map { it.mark } + media.fileUploads(home, null, 10).map { it.mark }
        assertEquals(2, listed.size)
        assertEquals(listed.toSet(), records.onlyHere(home).refusedUploads.map { it.mark }.toSet())
    }

    @Test
    fun aHelpersNoteAboutSomeoneElsesPhotoIsForgottenOnceTheServerHasIt() = runTest {
        takenPhoto(1, createdBy = SOMEONE)
        upload(CollectionRole.Helper)
        assertEquals(1, notes().size)
        media.queuePhotoUpload(home, id(1))
        server.photos[id(1) to PhotoSize.Full] = full
        upload(CollectionRole.Helper)
        assertTrue(notes().isEmpty())
    }

    @Test
    fun anEditorSendsEveryPhoto() = runTest {
        takenPhoto(1)
        takenPhoto(2, createdBy = SOMEONE)
        takenPhoto(3, createdBy = null)
        assertEquals(3, upload().uploaded)
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun onlyLivePhotosWithoutAThumbnailAndWithOneOnTheServerAreFetched() = runTest {
        photo(1)
        photo(2, deletedAt = "2026-11-02T12:00:00Z")
        photo(3)
        media.putFetchedPhoto(home, id(3), PhotoSize.Thumbnail, thumb)
        photo(4)
        photo(5)
        for (n in 1..3) server.photos[id(n) to PhotoSize.Thumbnail] = thumb
        server.photos[id(4) to PhotoSize.Full] = full

        assertEquals(PhotoSyncResult(0, 1, false), upload(CollectionRole.Viewer))
        assertEquals(listOf("stored photos 3", "get thumb ${id(1)}"), server.calls)
        assertContentEquals(thumb, media.photo(home, id(1), PhotoSize.Thumbnail))
        assertNull(media.photo(home, id(1), PhotoSize.Full))
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun atMostSixThumbnailsAreFetchedAtOnce() = runTest {
        for (n in 1..20) {
            photo(n)
            server.photos[id(n) to PhotoSize.Thumbnail] = thumb
        }
        assertEquals(20, upload().downloaded)
        assertEquals(6, server.mostAtOnce)
    }

    @Test
    fun aPhotoDeletedWhileItsImageWasOnTheWayDoesntKeepIt() = runTest {
        photo(1)
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        server.onDownload = { delete("photos", 1) }
        assertEquals(0, upload().downloaded)
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Thumbnail))
    }

    @Test
    fun aPhotoDeletedWhileItsImageWasBeingWrittenKeepsItForPutBack() = runTest {
        photo(1)
        server.photos[id(1) to PhotoSize.Full] = full
        val deleting = object : MediaStore by media {
            override suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray) {
                media.putFetchedPhoto(space, id, size, bytes)
                delete("photos", 1)
            }
        }
        assertFalse(sync(deleting).fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
        // A photo deleted here keeps its images for Put back. The sweep frees them later.
        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Full))
    }

    @Test
    fun onlyAnEditorSendsFiles() = runTest {
        addedFile(1)
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            assertEquals(FileSyncResult(0, false), sync().syncFiles(COLLECTION, role))
        }
        assertTrue(server.calls.isEmpty())
        assertEquals(FileSyncResult(1, false), uploadFiles())
        assertContentEquals(full, server.files[id(1)])
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun filesTheServerHasOnlyComeOff() = runTest {
        addedFile(1)
        addedFile(2)
        server.files[id(1)] = full
        assertEquals(1, uploadFiles().uploaded)
        assertEquals(listOf("stored files 2", "put file ${id(2)}"), server.calls)
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun onlyAFileThatIsNotYetOrRefusedStaysListed() = runTest {
        for (outcome in UploadOutcome.entries - UploadOutcome.Full - UploadOutcome.NotHere) {
            addedFile(1)
            recordsSent()
            server.files.clear()
            server.fileAnswer = { outcome }
            assertEquals(if (outcome == UploadOutcome.Uploaded) 1 else 0, uploadFiles().uploaded, outcome.name)
            val left = if (outcome in setOf(UploadOutcome.NotYet, UploadOutcome.Refused)) listOf(id(1)) else emptyList()
            assertEquals(left, listedFiles(), outcome.name)
        }
    }

    @Test
    fun aRefusedFileIsCountedButNotSentAgain() = runTest {
        addedFile(1)
        addedFile(2)
        server.fileAnswer = { if (it == id(1)) UploadOutcome.Refused else UploadOutcome.Uploaded }
        assertEquals(FileSyncResult(1, false, refused = 1), uploadFiles())
        assertEquals(FileSyncResult(0, false, refused = 1), uploadFiles())
        assertEquals(listOf("put file ${id(1)}", "put file ${id(2)}"), puts())
        assertEquals(listOf(id(1)), listedFiles())
        assertContentEquals(full, media.file(home, id(1)))
    }

    @Test
    fun aFileThatIsntHereComesOffWithoutBeingSent() = runTest {
        addedFile(1)
        val noBytes = object : MediaStore by media {
            override suspend fun file(space: RecordSpace, id: String): ByteArray? = null
        }
        assertEquals(0, sync(noBytes).syncFiles(COLLECTION, CollectionRole.Editor).uploaded)
        assertTrue(puts().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun aFullCollectionStopsTheFilesToo() = runTest {
        for (n in 1..3) addedFile(n)
        server.fileAnswer = { if (it == id(2)) UploadOutcome.Full else UploadOutcome.Uploaded }
        assertEquals(FileSyncResult(1, true), uploadFiles())
        assertEquals(listOf("put file ${id(1)}", "put file ${id(2)}"), puts())
        assertEquals(listOf(id(2), id(3)), listedFiles())
    }

    @Test
    fun aFileWithoutARecordIsDroppedOnlyAfterFifteenMinutes() = runTest {
        media.putFile(home, id(1), full)
        uploadFiles()
        assertEquals(listOf(id(1)), listedFiles())
        time = start + 16.minutes
        uploadFiles()
        assertTrue(listedFiles().isEmpty())
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun aLongListOfFilesIsSentInPages() = runTest {
        for (n in 1..201) addedFile(n)
        assertEquals(201, uploadFiles().uploaded)
        assertEquals(listOf("stored files 200", "stored files 1"), storedCalls())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun syncSendsPhotosThenFiles() = runTest {
        takenPhoto(1)
        addedFile(2)
        val result = sync().sync(COLLECTION, ME, CollectionRole.Editor)
        assertEquals(PhotoSyncResult(1, 0, false), result.photos)
        assertEquals(FileSyncResult(1, false), result.files)
        assertFalse(result.collectionFull)
        assertEquals("put file ${id(2)}", puts().last())

        takenPhoto(3)
        server.photoAnswer = { _, _ -> UploadOutcome.Full }
        assertTrue(sync().sync(COLLECTION, ME, CollectionRole.Editor).collectionFull)
    }

    @Test
    fun aFetchedImageOrFileIsKeptWhileItsRecordIsThere() = runTest {
        photo(1)
        records.saveLocal(listOf(record("files", 2)))
        server.photos[id(1) to PhotoSize.Full] = full
        server.files[id(2)] = full

        assertTrue(sync().fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
        assertTrue(sync().fetchFile(COLLECTION, id(2)))
        assertContentEquals(full, media.photo(home, id(1), PhotoSize.Full))
        assertContentEquals(full, media.file(home, id(2)))
        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun nothingIsAskedForOrKeptWithoutALiveRecord() = runTest {
        photo(1, deletedAt = "2026-11-02T12:00:00Z")
        records.saveLocal(listOf(record("files", 2, deletedAt = "2026-11-02T12:00:00Z")))
        server.photos[id(1) to PhotoSize.Full] = full
        server.photos[id(3) to PhotoSize.Full] = full
        server.files[id(2)] = full
        server.files[id(3)] = full

        for (n in listOf(1, 3)) assertFalse(sync().fetchPhoto(COLLECTION, id(n), PhotoSize.Full))
        for (n in listOf(2, 3)) assertFalse(sync().fetchFile(COLLECTION, id(n)))
        assertTrue(server.calls.isEmpty())
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertFalse(media.hasFile(home, id(2)))
    }

    @Test
    fun aMissingImageOrAFailureAnswersFalse() = runTest {
        photo(1)
        records.saveLocal(listOf(record("files", 2)))
        assertFalse(sync().fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
        assertFalse(sync().fetchFile(COLLECTION, id(2)))

        for (error in listOf(SyncHttpException(500), IllegalStateException("No network"))) {
            server.onDownload = { throw error }
            assertFalse(sync().fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
            assertFalse(sync().fetchFile(COLLECTION, id(2)))
        }
        server.onDownload = { throw CancellationException("Stopped") }
        assertFailsWith<CancellationException> { sync().fetchPhoto(COLLECTION, id(1), PhotoSize.Full) }
    }

    @Test
    fun theSameImageAskedForTwiceAtOnceIsFetchedOnce() = runTest {
        photo(1)
        server.photos[id(1) to PhotoSize.Full] = full
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        val arrive = CompletableDeferred<Unit>()
        server.onDownload = { arrive.await() }
        val sync = sync()
        val one = async { sync.fetchPhoto(COLLECTION, id(1), PhotoSize.Full) }
        val two = async { sync.fetchPhoto(COLLECTION, id(1), PhotoSize.Full) }
        val small = async { sync.fetchPhoto(COLLECTION, id(1), PhotoSize.Thumbnail) }
        advanceUntilIdle()
        arrive.complete(Unit)

        assertTrue(one.await())
        assertTrue(two.await())
        assertTrue(small.await())
        assertEquals(listOf("get full ${id(1)}", "get thumb ${id(1)}"), server.calls)
        // Once it is done, asking again fetches again.
        assertTrue(sync.fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
        assertEquals(3, server.calls.size)
    }

    @Test
    fun whenTheFirstCallerIsCancelledTheOtherFetchesInstead() = runTest {
        records.saveLocal(listOf(record("files", 1)))
        server.files[id(1)] = full
        val arrive = CompletableDeferred<Unit>()
        server.onDownload = { arrive.await() }
        val sync = sync()
        val one = async { sync.fetchFile(COLLECTION, id(1)) }
        val two = async { sync.fetchFile(COLLECTION, id(1)) }
        advanceUntilIdle()
        one.cancel()
        advanceUntilIdle()
        arrive.complete(Unit)

        assertTrue(two.await())
        assertEquals(2, server.calls.size)
        assertContentEquals(full, media.file(home, id(1)))
    }

    @Test
    fun recordsThatArrivedDeletedFreeTheirBytesAtOnce() = runTest {
        takenPhoto(1)
        takenPhoto(2)
        addedFile(3)
        addedFile(4)
        val at = "2026-12-01T10:00:00Z"
        val saved = listOf(
            record("photos", 1, at),
            record("photos", 2),
            record("files", 3, at),
            record("files", 4),
            record("plants", 2, at),
        )
        records.saveLocal(saved)
        sync().forgetDeleted(home, saved)
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Thumbnail))
        assertTrue(media.hasPhoto(home, id(2), PhotoSize.Full))
        assertFalse(media.hasFile(home, id(3)))
        assertTrue(media.hasFile(home, id(4)))
        assertEquals(listOf(id(2)), listedPhotos())
        assertEquals(listOf(id(4)), listedFiles())
    }

    @Test
    fun onlyWhatSyncAndTheWebBothReadAsDeletedIsFreed() = runTest {
        for (n in 1..4) takenPhoto(n)
        for (n in 5..8) addedFile(n)
        val at = "2026-10-01T10:00:00Z"
        val later = "2026-12-01T10:00:00Z"
        val spellings = listOf(
            """"deletedAt":"$at","DeletedAt":null""",
            """"deletedAt":null,"DeletedAt":"$at"""",
            """"deletedAt":"$at","DeletedAt":"$at"""",
            """"DeletedAt":"$at","deletedAt":"$at"""",
        )
        val saved = spellings.indices.map { spelled("photos", it + 1, spellings[it]) } +
            spellings.indices.map { spelled("files", it + 5, spellings[it]) }
        records.saveLocal(saved)
        val kept = listOf(true, true, false, false)

        sync().forgetDeleted(home, saved)
        assertEquals(kept, (1..4).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
        assertEquals(kept, (5..8).map { media.hasFile(home, id(it)) })

        for (n in 1..4) takenPhoto(n).also { records.saveLocal(listOf(saved[n - 1])) }
        for (n in 5..8) addedFile(n).also { records.saveLocal(listOf(saved[n - 1])) }
        sweep().freeDeleted(home, Instant.parse(later))
        assertEquals(kept, (1..4).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
        assertEquals(kept, (5..8).map { media.hasFile(home, id(it)) })
    }

    @Test
    fun aPhotoWithTwoDaysOfDeletionIsKeptThirtyDaysFromTheLater() = runTest {
        for (n in 1..2) takenPhoto(n)
        val old = "2026-10-01T10:00:00Z"
        val new = "2026-11-15T10:00:00Z"
        records.saveLocal(
            listOf(
                spelled("photos", 1, """"deletedAt":"$old","DeletedAt":"$new""""),
                spelled("photos", 2, """"deletedAt":"$new","DeletedAt":"$old""""),
            ),
        )

        sweep().freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))

        assertEquals(listOf(true, true), (1..2).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
    }

    @Test
    fun aFileTheWebStillShowsKeepsTheBytesThatWereBeingWritten() = runTest {
        records.saveLocal(listOf(record("files", 1), record("files", 2)))
        server.files[id(1)] = full
        server.files[id(2)] = full
        val arriving = mapOf(
            id(1) to spelled("files", 1, """"deletedAt":"2026-12-01T10:00:00Z","DeletedAt":null"""),
            id(2) to record("files", 2, "2026-12-01T10:00:00Z"),
        )
        val deleting = object : MediaStore by media {
            override suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray) {
                media.putFetchedFile(space, id, bytes)
                records.saveLocal(listOf(arriving.getValue(id)))
            }
        }

        assertFalse(sync(deleting).fetchFile(COLLECTION, id(1)))
        assertFalse(sync(deleting).fetchFile(COLLECTION, id(2)))

        assertTrue(media.hasFile(home, id(1)))
        assertFalse(media.hasFile(home, id(2)))
    }

    @Test
    fun aPhotoPutBackBeforeItsDeleteIsHandledKeepsItsImages() = runTest {
        takenPhoto(1)
        media.unlistPhotoUploads(home, media.photoUploads(home, null, 10))
        val deleted = record("photos", 1, "2026-12-01T10:00:00Z", ME, updatedAt = "2026-12-01T10:00:00Z")
        records.saveLocal(listOf(deleted))
        putBack(1)

        sync().forgetDeleted(home, listOf(deleted))

        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Thumbnail))
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun putBackWaitsWhileADeletedPhotoIsBeingFreed() = runTest {
        takenPhoto(1)
        val deleted = record("photos", 1, "2026-12-01T10:00:00Z", ME, updatedAt = "2026-12-01T10:00:00Z")
        records.saveLocal(listOf(deleted))
        var putBack: Job? = null
        val interleaving = object : MediaStore by media {
            override suspend fun removePhoto(space: RecordSpace, id: String) {
                putBack = launch { putBack(1) }
                repeat(5) { yield() }
                // Put back is waiting for the lock, so the record is still deleted as it is freed
                assertTrue(isDeleted("photos", 1))
                media.removePhoto(space, id)
            }
        }

        sync(interleaving).forgetDeleted(home, listOf(deleted))
        putBack!!.join()

        // Freed first, then put back: the record knows its images are gone, none is half kept
        assertFalse(isDeleted("photos", 1))
        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun theSweepLeavesAPhotoPutBackAfterItWasListed() = runTest {
        takenPhoto(1)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z", ME, updatedAt = "2026-10-01T10:00:00Z")))
        val puttingBack = object : RecordStore by records {
            override suspend fun listReadable(space: RecordSpace, kind: String): List<RawRecord> =
                records.listReadable(space, kind).also { if (kind == "photos") putBack(1) }
        }

        sweep(puttingBack).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))

        assertTrue(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertEquals(listOf(id(1)), listedPhotos())
    }

    @Test
    fun aPhotoQueuedAgainWhileItsBatchIsSentStaysListed() = runTest {
        takenPhoto(1)
        takenPhoto(2)
        val queueingAgain = object : MediaStore by media {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
                if (id == id(1) && size == PhotoSize.Full) media.queuePhotoUpload(space, id)
                return media.photo(space, id, size)
            }
        }

        assertEquals(2, sync(queueingAgain).syncPhotos(COLLECTION, ME, CollectionRole.Editor).uploaded)

        assertEquals(listOf(id(1)), listedPhotos())
        upload()
        assertTrue(listedPhotos().isEmpty())
    }

    @Test
    fun aFileQueuedAgainWhileItsBatchIsSentStaysListed() = runTest {
        addedFile(1)
        addedFile(2)
        val queueingAgain = object : MediaStore by media {
            override suspend fun file(space: RecordSpace, id: String): ByteArray? {
                if (id == id(2)) media.queueFileUpload(space, id)
                return media.file(space, id)
            }
        }

        assertEquals(2, sync(queueingAgain).syncFiles(COLLECTION, CollectionRole.Editor).uploaded)

        assertEquals(listOf(id(2)), listedFiles())
        uploadFiles()
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun filesThatFailKeepWhatThePhotosDid() = runTest {
        takenPhoto(1)
        addedFile(2)
        photo(3)
        media.unlistPhotoUploads(home, media.photoUploads(home, null, 10).filter { it.id == id(3) })
        server.photos[id(3) to PhotoSize.Thumbnail] = thumb
        server.fileAnswer = { throw SyncHttpException(500) }

        val result = sync().sync(COLLECTION, ME, CollectionRole.Editor)

        assertEquals(PhotoSyncResult(1, 1, false), result.photos)
        assertEquals(FileSyncResult(0, collectionFull = false, failed = true), result.files)
    }

    @Test
    fun photosThatFailStillLetTheFilesGo() = runTest {
        takenPhoto(1)
        addedFile(2)
        server.photoAnswer = { _, _ -> throw IllegalStateException("No network") }
        server.fileAnswer = { UploadOutcome.Full }

        val result = sync().sync(COLLECTION, ME, CollectionRole.Editor)

        assertTrue(result.photos.failed)
        assertEquals(FileSyncResult(0, true), result.files)
        assertTrue(result.collectionFull)
    }

    @Test
    fun bothFailingOrA401EndsTheMediaSync() = runTest {
        takenPhoto(1)
        addedFile(2)
        server.photoAnswer = { _, _ -> throw SyncHttpException(500) }
        server.fileAnswer = { throw SyncHttpException(503) }
        assertEquals(500, assertFailsWith<SyncHttpException> { sync().sync(COLLECTION, ME, CollectionRole.Editor) }.status)

        server.photoAnswer = { _, _ -> throw SyncHttpException(401) }
        server.calls.clear()
        assertEquals(401, assertFailsWith<SyncHttpException> { sync().sync(COLLECTION, ME, CollectionRole.Editor) }.status)
        assertTrue(server.calls.none { it.contains("file") })
    }

    @Test
    fun theSweepFreesOldDeletedPhotosAndEveryDeletedFile() = runTest {
        for (n in 1..4) takenPhoto(n)
        records.saveLocal(
            listOf(
                record("photos", 1, "2026-10-01T10:00:00.0000000+00:00"),
                record("photos", 2, "2026-11-01T10:00:00Z"),
                record("photos", 3, "not a date"),
            ),
        )
        addedFile(5)
        addedFile(6)
        addedFile(7)
        records.saveLocal(listOf(record("files", 5, "2026-12-01T09:59:00Z"), record("files", 7, "not a date")))

        sweep().freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))

        assertEquals(listOf(false, true, true, true), (1..4).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
        assertFalse(media.hasFile(home, id(5)))
        assertTrue(media.hasFile(home, id(6)))
        assertTrue(media.hasFile(home, id(7)))
        assertEquals(4, records.list(home, "photos").size)
        assertEquals(3, records.list(home, "files").size)
    }

    @Test
    fun onePhotoThatCannotBeFreedKeepsNoOther() = runTest {
        for (n in 1..3) takenPhoto(n)
        records.saveLocal((1..3).map { record("photos", it, "2026-10-01T10:00:00Z") })
        addedFile(4)
        records.saveLocal(listOf(record("files", 4, "2026-10-01T10:00:00Z")))
        val failing = object : MediaStore by media {
            override suspend fun removePhoto(space: RecordSpace, id: String) =
                if (id == id(2)) error("The disk failed") else media.removePhoto(space, id)
        }

        assertFailsWith<IllegalStateException> { sweep(store = failing).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z")) }
        assertEquals(listOf(false, true, false), (1..3).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
        assertFalse(media.hasFile(home, id(4)))

        sweep().freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))
        assertFalse(media.hasPhoto(home, id(2), PhotoSize.Full))
    }

    @Test
    fun theSweepOnlyTakesTheLockForWhatIsStillHere() = runTest {
        for (n in 1..2) takenPhoto(n)
        records.saveLocal((1..3).map { record("photos", it, "2026-10-01T10:00:00Z") })
        addedFile(4)
        records.saveLocal(listOf(record("files", 4, "2026-10-01T10:00:00Z")))
        var locks = 0
        val counting = object : MediaStore by media {
            override suspend fun <T> withSpaceLock(space: RecordSpace, block: suspend () -> T): T {
                locks++
                return media.withSpaceLock(space, block)
            }
        }

        sweep(store = counting).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))
        assertEquals(3, locks)
        sweep(store = counting).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))
        assertEquals(3, locks)
    }

    @Test
    fun theSweepLeavesWhatAnotherCollectionHasUnderTheSameId() = runTest {
        val other = RecordSpace(RecordOwner.Collection, "other")
        takenPhoto(1)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z")))
        media.putPhoto(other, id(1), full, thumb)

        sweep().freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))

        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertTrue(media.hasPhoto(other, id(1), PhotoSize.Full))
    }

    @Test
    fun anUploadListThatCannotBeReadKeepsNothingFromBeingFreed() = runTest {
        takenPhoto(1)
        addedFile(2)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z"), record("files", 2, "2026-10-01T10:00:00Z")))
        val unreadable = object : MediaStore by media {
            override suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> =
                error("The entry can't be read")

            override suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> =
                error("The entry can't be read")
        }

        assertFailsWith<IllegalStateException> { sweep(store = unreadable).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z")) }

        assertFalse(media.hasPhoto(home, id(1), PhotoSize.Full))
        assertFalse(media.hasFile(home, id(2)))
    }

    @Test
    fun theSweepClearsAnUploadEntryThatWasLeftWithoutItsImage() = runTest {
        takenPhoto(1)
        addedFile(2)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z"), record("files", 2, "2026-10-01T10:00:00Z")))
        // As after a stop between freeing the images and taking them off the lists
        val gone = object : MediaStore by media {
            override suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize) = false
            override suspend fun hasFile(space: RecordSpace, id: String) = false
        }

        sweep(store = gone).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z"))

        assertTrue(listedPhotos().isEmpty())
        assertTrue(listedFiles().isEmpty())
    }

    @Test
    fun aStopRightAfterTheImageIsFreedLeavesNoNoteAboutIt() = runTest {
        takenPhoto(1)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z")))
        records.noteMediaOnlyHere(listOf(record("photos", 1).key))
        val stopping = object : MediaStore by media {
            override suspend fun removePhoto(space: RecordSpace, id: String) {
                media.removePhoto(space, id)
                error("The app was stopped")
            }
        }

        assertFailsWith<IllegalStateException> { sweep(store = stopping).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z")) }

        // With the image gone, no later sweep would come back to the note
        assertTrue(notes().isEmpty())
    }

    @Test
    fun aCancelledSweepStops() = runTest {
        takenPhoto(1)
        addedFile(2)
        records.saveLocal(listOf(record("photos", 1, "2026-10-01T10:00:00Z"), record("files", 2, "2026-10-01T10:00:00Z")))
        val cancelled = object : MediaStore by media {
            override suspend fun removePhoto(space: RecordSpace, id: String): Unit =
                throw CancellationException("The sweep was cancelled")
        }

        assertFailsWith<CancellationException> { sweep(store = cancelled).freeDeleted(home, Instant.parse("2026-11-01T10:00:00Z")) }

        // The files come after the photos
        assertTrue(media.hasFile(home, id(2)))
    }

    @Test
    fun startingOverListsWhatIsHere() = runTest {
        media.putPhoto(home, id(1), full, thumb, queue = false)
        media.putFetchedFile(home, id(2), full)
        sync().queueAll(home)
        assertEquals(listOf(id(1)), listedPhotos())
        assertEquals(listOf(id(2)), listedFiles())
    }

    @Test
    fun bytesThatCannotBeReadAreNotKeptAndAreFetchedAgain() = runTest {
        photo(1)
        records.saveLocal(listOf(record("files", 2)))
        val cutWebp = "RIFF\u0009\u0000\u0000\u0000WEBPVP8 ".encodeToByteArray()
        for (bad in listOf(byteArrayOf(), byteArrayOf(1, 2), cutWebp)) {
            for (size in PhotoSize.entries) server.photos[id(1) to size] = bad
            server.files[id(2)] = bad
            assertEquals(0, upload().downloaded)
            assertFalse(sync().fetchPhoto(COLLECTION, id(1), PhotoSize.Full))
            assertFalse(sync().fetchFile(COLLECTION, id(2)))
            for (size in PhotoSize.entries) assertNull(media.photo(home, id(1), size))
            assertNull(media.file(home, id(2)))
        }
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        assertEquals(1, upload().downloaded)
        assertContentEquals(thumb, media.photo(home, id(1), PhotoSize.Thumbnail))
    }

    @Test
    fun aDamagedThumbnailHereIsFetchedAgain() = runTest {
        photo(1)
        media.putFetchedPhoto(home, id(1), PhotoSize.Thumbnail, byteArrayOf())
        server.photos[id(1) to PhotoSize.Thumbnail] = thumb
        assertEquals(1, upload().downloaded)
        assertContentEquals(thumb, media.photo(home, id(1), PhotoSize.Thumbnail))
    }

    @Test
    fun aThumbnailAloneIsSentAndComesOff() = runTest {
        photo(1)
        media.putFetchedPhoto(home, id(1), PhotoSize.Thumbnail, thumb)
        sync().queueAll(home)
        assertEquals(1, upload().uploaded)
        assertEquals(listOf("put thumb ${id(1)}"), puts())
        assertTrue(listedPhotos().isEmpty())
    }
}
