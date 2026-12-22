package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.PhotoSize
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/**
 * The tests every [MediaStore] passes. Each implementation has a test class that
 * extends this one and supplies a fresh store per test.
 */
abstract class MediaStoreContract {

    protected abstract fun newStore(now: () -> Instant): MediaStore

    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val otherCollection = RecordSpace(RecordOwner.Collection, "elsewhere")
    private val person = RecordSpace(RecordOwner.Person, "local")

    private val firstId = "550e8400-e29b-41d4-a716-446655440000"
    private val secondId = "550e8400-e29b-41d4-a716-446655440001"
    private val thirdId = "550e8400-e29b-41d4-a716-446655440002"

    private var time = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private fun store() = newStore { time }

    private fun tick(): Instant {
        time = Instant.fromEpochMilliseconds(time.toEpochMilliseconds() + 1_000)
        return time
    }

    private val full = byteArrayOf(1, 2, 3, 0, -1)
    private val thumbnail = byteArrayOf(-1, -40, -1, 4, 5)
    private val other = byteArrayOf(6, 7, 8)

    private suspend fun MediaStore.photoIds(space: RecordSpace = collection) =
        photoUploads(space, null, 100).map { it.id }

    private suspend fun MediaStore.fileIds(space: RecordSpace = collection) =
        fileUploads(space, null, 100).map { it.id }

    private fun List<MediaUpload>.times() = map { it.id to it.queuedAt }

    private suspend fun MediaStore.listedPhotos(vararg ids: String) =
        photoUploads(collection, null, 100).filter { it.id in ids }

    private suspend fun MediaStore.listedFiles(vararg ids: String) =
        fileUploads(collection, null, 100).filter { it.id in ids }

    @Test
    fun aPhotoReadsBackInBothSizes() = runTest {
        val store = store()
        assertNull(store.photo(collection, firstId, PhotoSize.Full))
        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Full))
        store.putPhoto(collection, firstId, full, thumbnail)
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
        assertContentEquals(thumbnail, store.photo(collection, firstId, PhotoSize.Thumbnail))
        assertTrue(store.hasPhoto(collection, firstId, PhotoSize.Full))
        assertTrue(store.hasPhoto(collection, firstId, PhotoSize.Thumbnail))
    }

    @Test
    fun aNullThumbnailKeepsTheThumbnailAlreadyThere() = runTest {
        val store = store()
        store.putPhoto(collection, firstId, full, null)
        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Thumbnail))
        assertNull(store.photo(collection, firstId, PhotoSize.Thumbnail))
        store.putFetchedPhoto(collection, firstId, PhotoSize.Thumbnail, thumbnail)
        store.putPhoto(collection, firstId, other, null)
        assertContentEquals(other, store.photo(collection, firstId, PhotoSize.Full))
        assertContentEquals(thumbnail, store.photo(collection, firstId, PhotoSize.Thumbnail))
    }

    @Test
    fun onlyAQueuedPhotoIsListedAndItKeepsItsFirstTime() = runTest {
        val store = store()
        store.putPhoto(collection, firstId, full, thumbnail, queue = false)
        assertTrue(store.photoIds().isEmpty())
        assertTrue(store.hasPhoto(collection, firstId, PhotoSize.Full))
        val first = tick()
        store.putPhoto(collection, firstId, full, thumbnail)
        tick()
        store.putPhoto(collection, firstId, other, null)
        store.queuePhotoUpload(collection, firstId)
        store.putPhoto(collection, firstId, other, null, queue = false)
        assertEquals(listOf(firstId to first), store.photoUploads(collection, null, 10).times())
    }

    @Test
    fun aFetchedPhotoStoresOneSizeAndIsNeverListed() = runTest {
        val store = store()
        store.putFetchedPhoto(collection, firstId, PhotoSize.Thumbnail, thumbnail)
        assertContentEquals(thumbnail, store.photo(collection, firstId, PhotoSize.Thumbnail))
        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Full))
        store.putFetchedPhoto(collection, secondId, PhotoSize.Full, full)
        assertContentEquals(full, store.photo(collection, secondId, PhotoSize.Full))
        assertFalse(store.hasPhoto(collection, secondId, PhotoSize.Thumbnail))
        assertTrue(store.photoIds().isEmpty())
    }

    @Test
    fun removingAPhotoFreesBothImagesAndUnlistsIt() = runTest {
        val store = store()
        store.removePhoto(collection, firstId)
        store.putPhoto(collection, firstId, full, thumbnail)
        store.putPhoto(collection, secondId, full, thumbnail)
        store.removePhoto(collection, firstId)
        store.removePhoto(collection, firstId)
        assertNull(store.photo(collection, firstId, PhotoSize.Full))
        assertNull(store.photo(collection, firstId, PhotoSize.Thumbnail))
        assertEquals(listOf(secondId), store.photoIds())
        assertContentEquals(full, store.photo(collection, secondId, PhotoSize.Full))
    }

    @Test
    fun queueingAPhotoNeedsOneOfItsImages() = runTest {
        val store = store()
        store.queuePhotoUpload(collection, firstId)
        assertTrue(store.photoIds().isEmpty())
        store.putFetchedPhoto(collection, firstId, PhotoSize.Thumbnail, thumbnail)
        store.putFetchedPhoto(collection, secondId, PhotoSize.Full, full)
        val queued = tick()
        store.queuePhotoUpload(collection, firstId)
        store.queuePhotoUpload(collection, secondId)
        assertEquals(listOf(firstId to queued, secondId to queued), store.photoUploads(collection, null, 10).times())
    }

    @Test
    fun aPhotoWrittenDuringARestoreCanBeQueuedInIt() = runTest {
        val store = store()
        store.duringRestore(collection) {
            store.putFetchedPhoto(collection, firstId, PhotoSize.Thumbnail, thumbnail)
            store.queuePhotoUpload(collection, firstId)
        }
        assertEquals(listOf(firstId), store.photoIds())
        assertContentEquals(thumbnail, store.photo(collection, firstId, PhotoSize.Thumbnail))
    }

    @Test
    fun photoUploadsArePagedInIdOrder() = runTest {
        val store = store()
        for (id in listOf(thirdId, firstId, secondId)) store.putPhoto(collection, id, full, null)
        assertEquals(listOf(firstId, secondId, thirdId), store.photoIds())
        assertEquals(listOf(firstId, secondId), store.photoUploads(collection, null, 2).map { it.id })
        assertEquals(listOf(thirdId), store.photoUploads(collection, secondId, 2).map { it.id })
        assertEquals(listOf(secondId), store.photoUploads(collection, firstId, 1).map { it.id })
        assertTrue(store.photoUploads(collection, thirdId, 2).isEmpty())
        assertTrue(store.photoUploads(collection, null, 0).isEmpty())
        val firstAndThird = store.listedPhotos(firstId, thirdId)
        store.unlistPhotoUploads(collection, firstAndThird)
        store.unlistPhotoUploads(collection, firstAndThird.take(1))
        store.unlistPhotoUploads(collection, emptyList())
        assertEquals(listOf(secondId), store.photoIds())
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
    }

    @Test
    fun photosWithThumbnailAreExactlyThoseWithOne() = runTest {
        val store = store()
        assertTrue(store.photosWithThumbnail(collection).isEmpty())
        store.putPhoto(collection, firstId, full, thumbnail)
        store.putPhoto(collection, secondId, full, null)
        store.putFetchedPhoto(collection, thirdId, PhotoSize.Thumbnail, thumbnail)
        assertEquals(setOf(firstId, thirdId), store.photosWithThumbnail(collection))
        store.removePhoto(collection, firstId)
        assertEquals(setOf(thirdId), store.photosWithThumbnail(collection))
        // One that was cut off on its way here still has to be fetched.
        store.putFetchedPhoto(collection, secondId, PhotoSize.Thumbnail, byteArrayOf())
        assertEquals(setOf(thirdId), store.photosWithThumbnail(collection))
    }

    @Test
    fun aFileReadsBackAndIsListedWhenPutHere() = runTest {
        val store = store()
        assertNull(store.file(collection, firstId))
        assertFalse(store.hasFile(collection, firstId))
        val first = time
        store.putFile(collection, firstId, full)
        tick()
        store.putFile(collection, firstId, other)
        assertContentEquals(other, store.file(collection, firstId))
        assertTrue(store.hasFile(collection, firstId))
        assertEquals(listOf(firstId to first), store.fileUploads(collection, null, 10).times())
    }

    @Test
    fun aFetchedFileIsNotListed() = runTest {
        val store = store()
        store.putFetchedFile(collection, firstId, full)
        assertContentEquals(full, store.file(collection, firstId))
        assertTrue(store.fileIds().isEmpty())
    }

    @Test
    fun removingAFileFreesItAndUnlistsIt() = runTest {
        val store = store()
        store.removeFile(collection, firstId)
        store.putFile(collection, firstId, full)
        store.putFile(collection, secondId, other)
        store.removeFile(collection, firstId)
        assertNull(store.file(collection, firstId))
        assertFalse(store.hasFile(collection, firstId))
        assertEquals(listOf(secondId), store.fileIds())
    }

    @Test
    fun fileUploadsArePagedInIdOrder() = runTest {
        val store = store()
        for (id in listOf(thirdId, firstId, secondId)) store.putFile(collection, id, full)
        assertEquals(listOf(firstId, secondId), store.fileUploads(collection, null, 2).map { it.id })
        assertEquals(listOf(thirdId), store.fileUploads(collection, secondId, 2).map { it.id })
        assertTrue(store.fileUploads(collection, thirdId, 2).isEmpty())
        assertTrue(store.fileUploads(collection, null, 0).isEmpty())
        val second = store.listedFiles(secondId)
        store.unlistFileUploads(collection, second)
        store.unlistFileUploads(collection, second)
        assertEquals(listOf(firstId, thirdId), store.fileIds())
        assertContentEquals(full, store.file(collection, secondId))
    }

    @Test
    fun queueAllListsWhatCanBeSentAndKeepsEarlierTimes() = runTest {
        val store = store()
        val first = time
        store.putPhoto(collection, firstId, full, thumbnail)
        store.putFile(collection, firstId, full)
        store.putFetchedPhoto(collection, secondId, PhotoSize.Full, full)
        store.putFetchedFile(collection, secondId, full)
        store.putFetchedPhoto(collection, thirdId, PhotoSize.Thumbnail, thumbnail)
        val later = tick()
        store.queueAll(collection)
        val expected = listOf(firstId to first, secondId to later)
        assertEquals(expected + (thirdId to later), store.photoUploads(collection, null, 10).times())
        assertEquals(expected, store.fileUploads(collection, null, 10).times())
    }

    @Test
    fun queueingAPhotoAgainKeepsItListedPastTheOldMark() = runTest {
        val store = store()
        val first = time
        store.putPhoto(collection, firstId, full, thumbnail)
        val queueAgain: List<suspend () -> Unit> = listOf(
            { store.queuePhotoUpload(collection, firstId) },
            { store.putPhoto(collection, firstId, full, null) },
            { store.queueAll(collection) },
        )
        for (again in queueAgain) {
            val sending = store.listedPhotos(firstId)
            tick()
            again()
            store.unlistPhotoUploads(collection, sending)
            assertEquals(listOf(firstId to first), store.photoUploads(collection, null, 10).times())
        }
        store.unlistPhotoUploads(collection, store.listedPhotos(firstId))
        assertTrue(store.photoIds().isEmpty())
    }

    @Test
    fun queueingAFileAgainKeepsItListedPastTheOldMark() = runTest {
        val store = store()
        val first = time
        store.putFile(collection, firstId, full)
        val queueAgain: List<suspend () -> Unit> = listOf(
            { store.queueFileUpload(collection, firstId) },
            { store.putFile(collection, firstId, other) },
            { store.queueAll(collection) },
        )
        for (again in queueAgain) {
            val sending = store.listedFiles(firstId)
            tick()
            again()
            store.unlistFileUploads(collection, sending)
            assertEquals(listOf(firstId to first), store.fileUploads(collection, null, 10).times())
        }
        store.unlistFileUploads(collection, store.listedFiles(firstId))
        assertTrue(store.fileIds().isEmpty())
    }

    @Test
    fun queueingAFileNeedsItsBytes() = runTest {
        val store = store()
        store.queueFileUpload(collection, firstId)
        assertTrue(store.fileIds().isEmpty())
        store.putFetchedFile(collection, firstId, full)
        val queued = tick()
        store.queueFileUpload(collection, firstId)
        assertEquals(listOf(firstId to queued), store.fileUploads(collection, null, 10).times())
    }

    @Test
    fun theSpaceLockLetsOneCallerInAtATime() = runTest {
        val store = store()
        val release = CompletableDeferred<Unit>()
        val entered = mutableListOf<String>()
        val holder = launch { store.withSpaceLock(collection) { entered += "first"; release.await() } }
        testScheduler.advanceUntilIdle()
        val waiter = launch { store.withSpaceLock(collection) { entered += "second" } }
        val elsewhere = launch { store.withSpaceLock(otherCollection) { entered += "elsewhere" } }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first", "elsewhere"), entered)
        release.complete(Unit)
        joinAll(holder, waiter, elsewhere)
        assertEquals(listOf("first", "elsewhere", "second"), entered)
        assertEquals(5, store.withSpaceLock(collection) { 5 })
    }

    @Test
    fun clearRemovesOneCollectionAndLeavesTheOthers() = runTest {
        val store = store()
        store.clear(collection)
        for (space in listOf(collection, otherCollection)) {
            store.putPhoto(space, firstId, full, thumbnail)
            store.putFile(space, secondId, other)
        }
        store.clear(collection)
        assertNull(store.photo(collection, firstId, PhotoSize.Full))
        assertNull(store.photo(collection, firstId, PhotoSize.Thumbnail))
        assertNull(store.file(collection, secondId))
        assertTrue(store.photoIds().isEmpty())
        assertTrue(store.fileIds().isEmpty())
        assertTrue(store.photosWithThumbnail(collection).isEmpty())
        assertContentEquals(full, store.photo(otherCollection, firstId, PhotoSize.Full))
        assertContentEquals(thumbnail, store.photo(otherCollection, firstId, PhotoSize.Thumbnail))
        assertContentEquals(other, store.file(otherCollection, secondId))
        assertEquals(listOf(firstId), store.photoIds(otherCollection))
        assertEquals(listOf(secondId), store.fileIds(otherCollection))
        store.putPhoto(collection, firstId, full, null)
        assertEquals(listOf(firstId), store.photoIds())
    }

    @Test
    fun theSameIdInTwoCollectionsIsTwoThings() = runTest {
        val store = store()
        store.putPhoto(collection, firstId, full, thumbnail)
        store.putPhoto(otherCollection, firstId, other, null)
        store.putFile(collection, firstId, full)
        store.putFile(otherCollection, firstId, other)
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
        assertContentEquals(other, store.photo(otherCollection, firstId, PhotoSize.Full))
        assertNull(store.photo(otherCollection, firstId, PhotoSize.Thumbnail))
        store.removePhoto(otherCollection, firstId)
        store.removeFile(otherCollection, firstId)
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
        assertContentEquals(full, store.file(collection, firstId))
        assertEquals(listOf(firstId), store.photoIds())
        assertEquals(listOf(firstId), store.fileIds())
        assertTrue(store.photoIds(otherCollection).isEmpty())
        assertTrue(store.fileIds(otherCollection).isEmpty())
    }

    @Test
    fun aPersonSpaceIsRejected() = runTest {
        val store = store()
        val calls: List<suspend () -> Unit> = idCalls(store, person, firstId) + listOf(
            { store.photoUploads(person, null, 1) },
            { store.unlistPhotoUploads(person, emptyList()) },
            { store.photosWithThumbnail(person) },
            { store.fileUploads(person, null, 1) },
            { store.unlistFileUploads(person, emptyList()) },
            { store.queueAll(person) },
            { store.withSpaceLock(person) {} },
            { store.clear(person) },
            { store.clearSent(person) { false } },
        )
        for (call in calls) assertFailsWith<IllegalArgumentException> { call() }
    }

    @Test
    fun anIdThatIsNotALowercaseGuidIsRejected() = runTest {
        val store = store()
        for (id in listOf(firstId.uppercase(), "../x", "", "$firstId/..")) {
            for (call in idCalls(store, collection, id)) assertFailsWith<IllegalArgumentException> { call() }
        }
        assertTrue(store.photoIds().isEmpty())
        assertTrue(store.fileIds().isEmpty())
    }

    /** Every call that takes an id. */
    private fun idCalls(store: MediaStore, space: RecordSpace, id: String): List<suspend () -> Unit> = listOf(
        { store.photo(space, id, PhotoSize.Full) },
        { store.hasPhoto(space, id, PhotoSize.Full) },
        { store.putPhoto(space, id, full, thumbnail) },
        { store.putFetchedPhoto(space, id, PhotoSize.Full, full) },
        { store.removePhoto(space, id) },
        { store.queuePhotoUpload(space, id) },
        { store.unlistPhotoUploads(space, listOf(MediaUpload(id, Instant.DISTANT_PAST, "x"))) },
        { store.file(space, id) },
        { store.hasFile(space, id) },
        { store.putFile(space, id, full) },
        { store.putFetchedFile(space, id, full) },
        { store.removeFile(space, id) },
        { store.queueFileUpload(space, id) },
        { store.unlistFileUploads(space, listOf(MediaUpload(id, Instant.DISTANT_PAST, "x"))) },
    )

    @Test
    fun arraysGivenAndReturnedAreCopies() = runTest {
        val store = store()
        val givenFull = full.copyOf()
        val givenThumbnail = thumbnail.copyOf()
        val givenFile = other.copyOf()
        val fetched = full.copyOf()
        val fetchedFile = full.copyOf()
        store.putPhoto(collection, firstId, givenFull, givenThumbnail)
        store.putFile(collection, firstId, givenFile)
        store.putFetchedPhoto(collection, secondId, PhotoSize.Full, fetched)
        store.putFetchedFile(collection, secondId, fetchedFile)
        for (array in listOf(givenFull, givenThumbnail, givenFile, fetched, fetchedFile)) array.fill(9)
        store.photo(collection, firstId, PhotoSize.Full)!!.fill(9)
        store.photo(collection, firstId, PhotoSize.Thumbnail)!!.fill(9)
        store.file(collection, firstId)!!.fill(9)
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
        assertContentEquals(thumbnail, store.photo(collection, firstId, PhotoSize.Thumbnail))
        assertContentEquals(other, store.file(collection, firstId))
        assertContentEquals(full, store.photo(collection, secondId, PhotoSize.Full))
        assertContentEquals(full, store.file(collection, secondId))
    }

    @Test
    fun clearingWhatWasSentKeepsWhatIsListedOrInUse() = runTest {
        val store = store()
        for (space in listOf(collection, otherCollection)) {
            store.putFetchedPhoto(space, firstId, PhotoSize.Thumbnail, thumbnail)
            store.putFetchedPhoto(space, firstId, PhotoSize.Full, full)
            store.putFetchedPhoto(space, secondId, PhotoSize.Thumbnail, thumbnail)
            store.putFetchedFile(space, firstId, other)
            store.putFetchedFile(space, secondId, other)
        }
        // Put here while the rest was being removed.
        store.putPhoto(collection, thirdId, full, thumbnail)
        store.putFile(collection, thirdId, full)

        store.clearSent(collection) { it.id == secondId }

        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Full))
        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Thumbnail))
        assertFalse(store.hasFile(collection, firstId))
        assertTrue(store.hasPhoto(collection, secondId, PhotoSize.Thumbnail))
        assertTrue(store.hasFile(collection, secondId))
        assertContentEquals(full, store.photo(collection, thirdId, PhotoSize.Full))
        assertContentEquals(full, store.file(collection, thirdId))
        assertEquals(listOf(thirdId), store.photoIds())
        assertEquals(listOf(thirdId), store.fileIds())
        assertTrue(store.hasPhoto(otherCollection, firstId, PhotoSize.Full))
        assertTrue(store.hasFile(otherCollection, firstId))
        assertEquals(setOf(collection, otherCollection), store.spaces())
    }

    @Test
    fun aCollectionWithNothingLeftIsNotListed() = runTest {
        val store = store()
        assertTrue(store.spaces().isEmpty())
        store.putFetchedFile(collection, firstId, full)
        assertEquals(setOf(collection), store.spaces())
        repeat(2) { store.clearSent(collection) { false } }
        assertTrue(store.spaces().isEmpty())
        store.putPhoto(collection, firstId, full, thumbnail)
        assertContentEquals(full, store.photo(collection, firstId, PhotoSize.Full))
    }

    @Test
    fun anImagePutBackWhileClearingStays() = runTest {
        val store = store()
        store.putFetchedPhoto(collection, firstId, PhotoSize.Full, full)
        store.clearSent(collection) {
            store.putPhoto(collection, firstId, other, null)
            false
        }
        assertContentEquals(other, store.photo(collection, firstId, PhotoSize.Full))
    }

    @Test
    fun anAcceptedUploadGoesUnlessItWasQueuedAgainOrHasARecord() = runTest {
        val store = store()
        for (id in listOf(firstId, secondId, thirdId)) {
            store.putPhoto(collection, id, full, thumbnail)
            store.putFile(collection, id, other)
        }
        val accepted = store.photoUploads(collection, null, 10).map { WaitingItem(RecordKey(collection, "photos", it.id), it.mark) } +
            store.fileUploads(collection, null, 10).map { WaitingItem(RecordKey(collection, "files", it.id), it.mark) }
        store.queuePhotoUpload(collection, secondId)
        store.queueFileUpload(collection, secondId)

        repeat(2) { store.clearSent(collection, accepted.toSet()) { it.id == thirdId } }

        assertFalse(store.hasPhoto(collection, firstId, PhotoSize.Full))
        assertFalse(store.hasFile(collection, firstId))
        assertEquals(listOf(secondId, thirdId), store.photoIds())
        assertEquals(listOf(secondId, thirdId), store.fileIds())
        for (id in listOf(secondId, thirdId)) {
            assertContentEquals(full, store.photo(collection, id, PhotoSize.Full))
            assertTrue(store.hasPhoto(collection, id, PhotoSize.Thumbnail))
            assertContentEquals(other, store.file(collection, id))
        }
    }
}
