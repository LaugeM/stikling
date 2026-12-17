package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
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
    private val thumbnail = byteArrayOf(4, 5)
    private val other = byteArrayOf(6, 7, 8)

    private suspend fun MediaStore.photoIds(space: RecordSpace = collection) =
        photoUploads(space, null, 100).map { it.id }

    private suspend fun MediaStore.fileIds(space: RecordSpace = collection) =
        fileUploads(space, null, 100).map { it.id }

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
        assertEquals(listOf(MediaUpload(firstId, first)), store.photoUploads(collection, null, 10))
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
    fun queueingAPhotoNeedsItsFullImage() = runTest {
        val store = store()
        store.queuePhotoUpload(collection, firstId)
        store.putFetchedPhoto(collection, secondId, PhotoSize.Thumbnail, thumbnail)
        store.queuePhotoUpload(collection, secondId)
        assertTrue(store.photoIds().isEmpty())
        store.putFetchedPhoto(collection, secondId, PhotoSize.Full, full)
        val queued = tick()
        store.queuePhotoUpload(collection, secondId)
        assertEquals(listOf(MediaUpload(secondId, queued)), store.photoUploads(collection, null, 10))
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
        store.unlistPhotoUploads(collection, listOf(firstId, thirdId))
        store.unlistPhotoUploads(collection, listOf(firstId))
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
        assertEquals(listOf(MediaUpload(firstId, first)), store.fileUploads(collection, null, 10))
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
        store.unlistFileUploads(collection, listOf(secondId))
        store.unlistFileUploads(collection, listOf(secondId))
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
        val expected = listOf(MediaUpload(firstId, first), MediaUpload(secondId, later))
        assertEquals(expected, store.photoUploads(collection, null, 10))
        assertEquals(expected, store.fileUploads(collection, null, 10))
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
            { store.clear(person) },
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
        { store.unlistPhotoUploads(space, listOf(id)) },
        { store.file(space, id) },
        { store.hasFile(space, id) },
        { store.putFile(space, id, full) },
        { store.putFetchedFile(space, id, full) },
        { store.removeFile(space, id) },
        { store.unlistFileUploads(space, listOf(id)) },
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
}
