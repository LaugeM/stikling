package app.stikling.storage.contract

import app.stikling.core.media.*
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import app.stikling.core.today.TodayLoader
import app.stikling.core.tour.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.*

class ExampleTourStorageTest {
    private val now = Instant.parse("2026-03-31T12:00:00Z")
    private val store = MemoryRecordStore()
    private val media = MemoryMediaStore { now }
    private val space = MainSpaces.collection
    private val words = ExampleWords("Demo", "Baby", "First", "Tip", "sample", "Jar", "m", "y", "c", "m1", "y1", "d", "f", "r")
    private var saves = 0
    private val image = BundledShot(byteArrayOf(1, 2), byteArrayOf(3), 1200, 1600)
    private suspend fun start(images: MediaStore = media, read: suspend (ExamplePhoto) -> BundledShot = { image }, guard: () -> Unit = {}) =
        ExampleTour(store, images, space).start(now, TimeZone.UTC, null, words, read, guard) { saves++ }

    @Test fun ownAndDerivedPlantsSurviveLoadingSkippingAndStartingAgainWithoutReplacingEvenAnEditedExample() = runTest {
        fun plant(id: String, extra: String) = RawRecord.read(space, "plants",
            """{"id":"$id","nickname":"My plant","updatedAt":"2026-03-31T09:00:00Z","futureField":{"colour":"lilac"}$extra}""")
        val own = plant("f031aa02-4102-44d0-9883-f81ed0b534c6", "")
        val child = plant("ab2a20ff-88d5-4e31-ba4c-cfdadbfd906f", ""","parentPlantId":"${ColeusFamily.mother}","fromPropagationId":"${ColeusFamily.current}"""")
        store.saveLocal(listOf(own, child))
        start()
        val board = TodayLoader(store, MainSpaces.person).load(space, LocalDate(2026, 3, 31), TimeZone.UTC)
        assertEquals(0, board.unreadable)
        assertEquals(4, board.plants.size)
        assertEquals(2, board.propagations.size)
        assertEquals(5, board.photos.size)
        assertEquals(13, store.list(space, "timeline").size)
        val mom = RecordKey(space, "plants", ColeusFamily.mother)
        val edit = checkNotNull(store.find(mom)).editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field("nickname")), kotlinx.serialization.json.JsonPrimitive("My renamed example"))))
        store.saveLocal(listOf(edit))
        val before = listOf("plants", "propagations", "timeline", "photos").flatMap { store.list(space, it) }
        start(read = { error("A replay must not read or replace an image") })
        assertEquals(before, listOf("plants", "propagations", "timeline", "photos").flatMap { store.list(space, it) })
        assertEquals(listOf(own, child, edit), listOf(own.key, child.key, mom).map { store.find(it) })
        assertEquals(1, saves)
        assertEquals(5, media.photoUploads(space, null, 20).size)
    }

    @Test fun replaySkipsDeletedProfilesWithoutReplacingRowsOrReadingPhotos() = runTest {
        assertEquals(TourRoute.Full, start())
        val mother = RecordKey(space, "plants", ColeusFamily.mother)
        val cutting = RecordKey(space, "propagations", ColeusFamily.current)
        val original = checkNotNull(store.find(mother))
        suspend fun remove(key: RecordKey) {
            store.saveLocal(listOf(RawRecord.read(space, key.kind,
                """{"id":"${key.id}","deletedAt":"2026-03-30T12:00:00Z"}""")))
        }
        suspend fun snapshot() = listOf("plants", "propagations", "timeline", "photos").flatMap { store.list(space, it) }
        suspend fun replayWithout(vararg missing: TourStop) {
            val before = snapshot()
            val route = start(read = { error("Replay must not reload the photos") })
            assertEquals(TourStop.entries.filterNot { it in missing }, route.stops)
            assertEquals(before, snapshot())
            assertEquals(1, saves)
        }
        remove(mother)
        replayWithout(TourStop.Plant)
        remove(cutting)
        replayWithout(TourStop.Plant, TourStop.Cutting)
        store.saveLocal(listOf(original))
        replayWithout(TourStop.Cutting)
    }

    @Test fun aSingleMatchingPlantIdDoesNotIdentifyAnExistingTour() = runTest {
        val mine = RawRecord.read(space, "plants", """{"id":"${ColeusFamily.mother}","nickname":"Mine"}""")
        store.saveLocal(listOf(mine))
        assertFailsWith<IllegalStateException> { start() }
        assertEquals(listOf(mine), store.list(space, "plants"))
        assertEquals(0, saves)
    }

    @Test fun collisionOrTombstoneNeverResurrectsAPartialFamilyOrTouchesOrphanBytes() = runTest {
        val shot = ColeusFamily.photos.first()
        media.putPhoto(space, shot.id, byteArrayOf(99), null, queue = false)
        assertFailsWith<IllegalStateException> { start() }
        assertContentEquals(byteArrayOf(99), media.photo(space, shot.id, PhotoSize.Full))
        assertTrue(store.list(space, "plants").isEmpty())
        val removed = RawRecord.read(space, "plants", """{"id":"${ColeusFamily.mother}","deletedAt":"2026-03-30T12:00:00Z"}""")
        store.saveLocal(listOf(removed))
        assertFailsWith<IllegalStateException> { start(MemoryMediaStore { now }) }
        assertEquals(listOf(removed), store.list(space, "plants"))
        assertEquals(0, saves)
    }

    @Test fun overlappingStartsPublishOneFamilyAndNotifyOnlyOnce() = runTest {
        val firstRead = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val slow = launch { start(read = { firstRead.complete(Unit); resume.await(); image }) }
        firstRead.await()
        start()
        resume.complete(Unit)
        slow.join()
        assertEquals(1, saves)
        assertEquals(13, store.list(space, "timeline").size)
        assertEquals(5, media.photoUploads(space, null, 20).size)
    }

    @Test fun anEditArrivingBeforeCommitWinsWithoutLeavingSeedPhotosOrOtherRows() = runTest {
        val mine = RawRecord.read(space, "plants", """{"id":"${ColeusFamily.mother}","Nickname":"Mine", "future":17}""")
        val raced = object : RecordStore by store {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                                             batch: RestoreBatch?, checkActive: () -> Unit) {
                store.saveLocal(listOf(mine))
                store.saveRestore(records, originals, batch, checkActive)
            }
        }
        assertFailsWith<IllegalStateException> {
            ExampleTour(raced, media, space).start(now, TimeZone.UTC, null, words, { image }, {}) { saves++ }
        }
        assertEquals(listOf(mine), store.list(space, "plants"))
        assertTrue(listOf("propagations", "timeline", "photos").all { store.list(space, it).isEmpty() })
        assertTrue(ColeusFamily.photos.none { media.hasAnyPhoto(space, it.id) })
        assertTrue(media.photoUploads(space, null, 20).isEmpty())
        assertEquals(0, saves)
    }

    @Test fun stagingFailureAndPermissionChangeWriteNoRowsImagesOrUploadMarks() = runTest {
        var allowed = true
        var fail = true
        val stopping = object : MediaStore by media {
            override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean) {
                media.putPhoto(space, id, full, thumbnail, queue)
                if (id == ColeusFamily.photos[3].id) {
                    if (fail) error("Synthetic media failure")
                    allowed = false
                }
            }
        }
        repeat(2) {
            assertFailsWith<IllegalStateException> { start(stopping, guard = { check(allowed) }) }
            assertTrue(store.list(space, "plants").isEmpty())
            assertTrue(store.list(space, "photos").isEmpty())
            assertTrue(media.photoUploads(space, null, 20).isEmpty())
            assertTrue(ColeusFamily.photos.none { media.hasAnyPhoto(space, it.id) })
            fail = false
        }
        assertEquals(0, saves)
    }
}
