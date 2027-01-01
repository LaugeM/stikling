package app.stikling.storage.contract

import app.stikling.core.media.*
import app.stikling.core.plantform.PottedTogetherWrites
import app.stikling.core.plants.PlantReader
import app.stikling.core.propagations.PropagationOutcomes
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncRules
import app.stikling.core.tidy.RecentlyRemoved
import app.stikling.core.tidy.RemovedKind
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

    @Test fun interruptedWebLoadCanReplayBeRemovedAndReload() = runTest {
        val family = ColeusFamily.records(space, now, TimeZone.UTC, null, words) { 400 to 500 }
        val partial = family.filter { it.key.kind == "photos" || it.key.id == ColeusFamily.mother }
        store.saveLocal(partial)
        assertEquals(TourRoute.PlantOnly, start(read = { error("Replay must keep the web photos") }))
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertTrue(partial.all { store.find(it.key)!!.isDeleted() })
        assertEquals(TourRoute.Full, start())
    }

    @Test fun onlyABundledNoteWithItsOwnSubjectConfirmsOneProfile() = runTest {
        val family = ColeusFamily.records(space, now, TimeZone.UTC, null, words) { 400 to 500 }
        val mother = family.single { it.key.id == ColeusFamily.mother }
        val note = family.single { it.key.kind == "timeline" && """"text":"${words.motherNote}"""" in it.json }
        val moved = RawRecord.read(space, "timeline", note.json.replace(ColeusFamily.mother, ColeusFamily.young))
        store.saveLocal(listOf(mother, moved))
        assertFailsWith<IllegalStateException> { ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {} }
        store.saveLocal(listOf(note))
        assertEquals(TourRoute.PlantOnly, start())
    }

    @Test fun oneDeletedProfileAloneDoesNotIdentifyTheFamily() = runTest {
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

    @Test fun untypedNotesAndPhotosBelongToThePlantEvenWhenACuttingSharesItsId() = runTest {
        start()
        val owner = ColeusFamily.current
        val plant = RawRecord.read(space, "plants", """{"id":"$owner","nickname":"Mine"}""")
        val note = RawRecord.read(space, "timeline", """{"id":"${id(1)}","subjectId":"$owner","kind":"Note"}""")
        val photo = RawRecord.read(space, "photos", """{"id":"${id(2)}","subjectId":"$owner"}""")
        val mine = listOf(plant, note, photo)
        store.saveLocal(mine)
        media.putPhoto(space, photo.key.id, image.full, image.thumbnail)
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertEquals(mine, mine.map { store.find(it.key) })
        assertContentEquals(image.full, media.photo(space, photo.key.id, PhotoSize.Full))
    }

    private fun removedPlant(id: String) = RawRecord.read(space, "plants",
        """{"id":"$id","updatedAt":"$now","deletedAt":"$now"}""")

    @Test fun interruptedPullOnlyAdvancesTheTwoTombstonesAlreadyHere() = runTest {
        val known = ColeusFamily.plants.map(::removedPlant)
        store.saveLocal(known)
        start()
        for (old in known) assertTrue(SyncRules.replaces(store.find(old.key)!!.json, old.json, TimeZone.UTC))
        for (kind in listOf("propagations", "timeline", "photos")) {
            val rows = store.list(space, kind)
            assertTrue(rows.isNotEmpty())
            for (row in rows) {
                assertEquals(SyncRules.adoptedAt, RecordStamp.read(row.json, TimeZone.UTC)?.updatedAt)
                val incoming = """{"id":"${row.key.id}","updatedAt":"2026-03-30T12:00:00Z"}"""
                assertTrue(SyncRules.shouldApplyPull(incoming, row.json, TimeZone.UTC))
            }
        }
    }

    @Test fun slowClockStopsRemovalBeforeStagingMediaButDoesNotStopReload() = runTest {
        val slow = Instant.parse("2026-03-29T12:00:00Z")
        var staged = false
        val watching = object : MediaStore by media {
            override suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T {
                staged = true
                return media.duringRestore(space, block)
            }
        }
        val tour = ExampleTour(store, watching, space)
        start()
        val key = RecordKey(space, "plants", ColeusFamily.mother)
        val edited = RawRecord.read(space, "plants", """{"id":"${key.id}","updatedAt":"$now"}""")
        store.saveLocal(listOf(edited))
        assertFailsWith<TourClockException> { tour.remove(slow, TimeZone.UTC, {}) {} }
        assertFalse(staged)
        assertEquals(edited, store.find(key))
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertEquals(TourRoute.Full, tour.start(slow, TimeZone.UTC, null, words, { image }, {}) {})
        assertTrue(staged)
    }

    @Test fun offlineReloadLosesToAnEditedNoteAndAMovedPhotoOnAnotherDevice() = runTest {
        val monday = Instant.parse("2026-03-30T12:00:00.1234567Z")
        val wednesday = Instant.parse("2026-04-01T12:00:00Z")
        val tour = ExampleTour(store, media, space)
        start()
        val note = store.list(space, "timeline").single { """"text":"${words.motherNote}"""" in it.json }
        val photo = store.list(space, "photos").first()
        tour.remove(monday, TimeZone.UTC, {}) {}
        val kinds = setOf("photos", "timeline")
        store.markSent(store.pending(space, kinds, 100, null))
        tour.start(wednesday, TimeZone.UTC, null, words, { image }, {}) {}
        val pending = store.pending(space, kinds, 100, null)
        for ((row, field) in listOf(note to """"text":"My edit"""", photo to """"subjectId":"${id(9)}"""")) {
            val revived = pending.single { it.key == row.key }.record!!
            assertEquals(Instant.parse("2026-03-30T12:00:00.1234568Z"), RecordStamp.read(revived.json, TimeZone.UTC)?.updatedAt)
            val edited = """{"id":"${row.key.id}","updatedAt":"$now",$field}"""
            assertTrue(SyncRules.shouldApplyPull(edited, revived.json, TimeZone.UTC))
            assertFalse(SyncRules.replaces(revived.json, edited, TimeZone.UTC))
        }
    }

    @Test fun missingPhotoMetadataProtectsOrphanBytesAndAnEmptySlotCanBeReloaded() = runTest {
        val shot = ColeusFamily.photos.first()
        val family = ColeusFamily.records(space, now, TimeZone.UTC, null, words) { image.width to image.height }
        store.saveLocal(family.filterNot { it.key.id == shot.id })
        val orphan = byteArrayOf(99)
        media.putPhoto(space, shot.id, orphan, null, queue = false)
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertContentEquals(orphan, media.photo(space, shot.id, PhotoSize.Full))
        assertEquals(TourRoute.Full, start())
        assertNull(store.find(RecordKey(space, "photos", shot.id)))
        assertEquals(4, store.list(space, "photos").size)
        for (kind in listOf("plants", "timeline")) assertTrue(store.list(space, kind).none { shot.id in it.json })
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertContentEquals(orphan, media.photo(space, shot.id, PhotoSize.Full))
    }

    @Test fun matchingOrphansAreReusedAndOnlyMissingSizesAreAdded() = runTest {
        val shots = ColeusFamily.photos
        media.putPhoto(space, shots[0].id, image.full, null, queue = false)
        media.putPhoto(space, shots[1].id, image.full, image.thumbnail, queue = false)
        val watching = object : MediaStore by media {
            override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean) {
                assertTrue(id != shots[0].id && id != shots[1].id)
                media.putPhoto(space, id, full, thumbnail, queue)
            }
        }
        assertEquals(TourRoute.Full, start(watching))
        assertEquals(5, media.photoUploads(space, null, 10).size)
        for (shot in shots) {
            assertContentEquals(image.full, media.photo(space, shot.id, PhotoSize.Full))
            assertContentEquals(image.thumbnail, media.photo(space, shot.id, PhotoSize.Thumbnail))
        }
    }

    @Test fun individuallyDeletedProfilesReturnWithSurvivingEditsAndCanBeRemovedAgain() = runTest {
        start()
        val ctx = WriteContext(space, now, TimeZone.UTC, null) { error("Unexpected new record") }
        val role = CollectionRole.Editor
        suspend fun applyDeletion(writes: List<RecordWrite>) {
            val edit = writes.single() as RecordWrite.Edit
            store.edit(edit.key, edit.edits)
        }
        for (plant in ColeusFamily.plants)
            applyDeletion(PottedTogetherWrites.delete(plant, store.list(space, "plants"), role, ctx))
        for (cutting in store.list(space, "propagations"))
            applyDeletion(PropagationOutcomes(ctx, role).delete(cutting))
        val note = store.list(space, "timeline").first { "Note" in it.json }
        val edited = note.editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field("text")), kotlinx.serialization.json.JsonPrimitive("My edit"))))
        store.saveLocal(listOf(edited))
        val photo = ColeusFamily.photos.first()
        media.putPhoto(space, photo.id, byteArrayOf(91), byteArrayOf(92))
        val uploads = media.photoUploads(space, null, 10)
        val before = store.list(space, "timeline") + store.list(space, "photos")
        assertTrue((store.list(space, "plants") + store.list(space, "propagations")).all { it.isDeleted() })
        assertEquals(TourRoute.Full, start())
        assertEquals(before, before.map { store.find(it.key) })
        assertEquals(uploads, media.photoUploads(space, null, 10))
        assertContentEquals(byteArrayOf(91), media.photo(space, photo.id, PhotoSize.Full))
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        for (kind in listOf("plants", "propagations", "timeline", "photos"))
            assertTrue(store.list(space, kind).all { it.isDeleted() })
    }

    @Test fun aPhotoMovedToMyPlantSurvivesRemovalAndReload() = runTest {
        start()
        val shot = ColeusFamily.photos.first()
        val mine = RawRecord.read(space, "photos",
            """{"id":"${shot.id}","subjectType":"Plant","subjectId":"${id(9)}","updatedAt":"$now"}""")
        store.saveLocal(listOf(mine))
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertEquals(TourRoute.Full, start())
        assertEquals(mine, store.find(mine.key))
        assertContentEquals(image.full, media.photo(space, shot.id, PhotoSize.Full))
        assertTrue(store.list(space, "plants").none { shot.id in it.json })
    }

    @Test fun plantPottedFromTheExampleSurvivesWithNoBrokenCover() = runTest {
        start()
        val cutting = ColeusFamily.current
        val cover = ColeusFamily.photos.last { it.subject == cutting }.id
        val child = RawRecord.read(space, "plants",
            """{"id":"${id(3)}","fromPropagationId":"$cutting","coverPhotoId":"$cover","nickname":"Mine"}""")
        store.saveLocal(listOf(child))
        assertTrue(media.hasAnyPhoto(space, cover))
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        assertEquals(child, store.find(child.key))
        assertFalse(media.hasAnyPhoto(space, cover))
        assertNull(assertNotNull(PlantReader(store, space, TimeZone.UTC).loadOne(child.key.id)).cover)
    }

    @Test fun removeAndReloadBeatPendingChangesWithoutRestoringMyAdditions() = runTest {
        val person = "550e8400-e29b-41d4-a716-446655440000"
        val space = signedInCollection(person, "551e8400-e29b-41d4-a716-446655440000")
        val tour = ExampleTour(store, media, space)
        suspend fun load() = tour.start(now, TimeZone.UTC, person, words, { image }, {}) { saves++ }
        suspend fun remove() = tour.remove(now, TimeZone.UTC, {}) { saves++ }
        fun row(n: Int, kind: String, fields: String) = RawRecord.read(space, kind,
            """{"id":"550e8400-e29b-41d4-a716-44665544000$n","updatedAt":"$now",$fields}""")
        val plant = ColeusFamily.mother
        val cutting = ColeusFamily.current
        val mine = listOf(
            row(1, "plants", """"parentPlantId":"$plant","fromPropagationId":"$cutting""""),
            row(2, "propagations", """"parentPlantId":"$plant""""),
            row(3, "timeline", """"subjectId":"$plant","subjectType":"Pot""""),
        )
        val extras = listOf(
            row(4, "careLogs", """"plantId":"$plant""""),
            row(5, "propagationCareLogs", """"propagationId":"$cutting""""),
            row(6, "timeline", """"kind":"Note","text":"Mine","subjectId":"$plant""""),
            row(7, "photos", """"subjectType":"Propagation","subjectId":"$cutting""""),
        )
        load()
        store.saveLocal(mine + extras)
        media.putPhoto(space, extras.last().key.id, image.full, image.thumbnail)
        val kinds = (mine + extras).map { it.key.kind }.toSet()
        val sending = store.pending(space, kinds, 100, null)
        remove()
        store.markSent(sending)
        val removed = store.pending(space, kinds, 100, null)
        assertEquals(26, removed.size)
        assertTrue(removed.all { it.record!!.isDeleted() })
        assertTrue(media.photoUploads(space, null, 50).isEmpty())
        assertFalse(media.hasAnyPhoto(space, extras.last().key.id))
        val plants = store.list(space, "plants")
        val batches = store.list(space, "propagations")
        val entries = store.list(space, "timeline")
        val photos = store.list(space, "photos")
        assertTrue(RecentlyRemoved.list(plants, batches, photos, entries, emptySet(), now, TimeZone.UTC).items.isEmpty())
        assertFalse(RecentlyRemoved.putBack(RemovedKind.Note, extras[2].key.id, plants, batches, photos, entries,
            emptySet(), now, TimeZone.UTC, person, CollectionRole.Editor).putBack)
        load()
        store.markSent(removed)
        val back = store.pending(space, kinds, 100, null)
        assertEquals(22, back.size)
        for (change in back) {
            val old = removed.single { it.key == change.key }.record!!
            assertTrue(SyncRules.replaces(change.record!!.json, old.json, TimeZone.UTC))
            assertTrue(change.record!!.isLiveForLinks())
        }
        assertTrue(extras.all { store.find(it.key)!!.isDeleted() })
        assertEquals(5, media.photoUploads(space, null, 50).size)
        remove()
        assertTrue(back.all { store.find(it.key)!!.isDeleted() })
        assertEquals(mine, mine.map { store.find(it.key) })
        assertEquals(4, saves)
    }

    @Test fun reloadRecognisesStrippedServerCopiesButNeverReplacesALiveNote() = runTest {
        start()
        val note = store.list(space, "timeline").first()
        ExampleTour(store, media, space).remove(now, TimeZone.UTC, {}) {}
        val stripped = listOf("plants", "propagations", "timeline", "photos").flatMap { kind ->
            store.list(space, kind).map { RawRecord.read(space, kind, SyncRules.asStored(kind, it.json, TimeZone.UTC)) }
        }
        store.saveLocal(stripped)
        store.saveLocal(listOf(note))
        assertEquals(TourRoute.Full, start())
        assertEquals(note, store.find(note.key))
        for (old in stripped.filterNot { it.key == note.key }) assertTrue(SyncRules.replaces(store.find(old.key)!!.json, old.json, TimeZone.UTC))
    }

    @Test fun accessLostAtCommitOrFailedWriteKeepsTheWholeFamilyAndBothImages() = runTest {
        start()
        val uploads = media.photoUploads(space, null, 10)
        var writeFails = true
        var access = true
        val failing = object : RecordStore by store {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                                             batch: RestoreBatch?, checkActive: () -> Unit) {
                store.saveRestore(records, originals, batch) {
                    if (writeFails) error("Write failed")
                    access = false
                    checkActive()
                }
            }
        }
        repeat(2) { attempt ->
            writeFails = attempt == 0
            assertFailsWith<IllegalStateException> {
                ExampleTour(failing, media, space).remove(now, TimeZone.UTC, { check(access) }) { saves++ }
            }
        }
        assertEquals(1, saves)
        assertEquals(uploads, media.photoUploads(space, null, 10))
        for (photo in ColeusFamily.photos) for (size in PhotoSize.entries) assertTrue(media.hasPhoto(space, photo.id, size))
        assertTrue(store.list(space, "plants").all { it.isLiveForLinks() })
        assertTrue(store.list(space, "timeline").all { it.isLiveForLinks() })
    }
}
