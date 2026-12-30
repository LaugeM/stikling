package app.stikling.photos

import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.identify.cameraFile
import app.stikling.identify.cameraShot
import app.stikling.identify.cleanIdentificationFiles
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotosTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val clock = object : Clock {
        override fun now(): Instant = app.stikling.today.TodayRecords.now
    }
    private val records = MemoryRecordStore()
    private val images = MemoryMediaStore { now }
    private val inbox = PhotoInbox(context, clock)
    private var active: ActiveRecords? = ActiveRecords()
    private val saves = mutableListOf<ActiveRecords>()
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))

    private fun photos(store: RecordStore = records, media: MediaStore = images, at: Clock = clock) = Photos(
        CoroutineScope(SupervisorJob() + Dispatchers.Default), PhotoInbox(context, at), { store }, { media },
        { active }, { synchronized(saves) { saves += it } }, at, { TimeZone.UTC },
    )

    private fun plant(extra: String = "", who: ActiveRecords = ActiveRecords()) = runBlocking {
        records.saveLocal(listOf(RawRecord.read(who.space, "plants", """{"id":"${id(1)}","nickname":"Fern","madeUp":7$extra}""")))
    }

    private fun gallery(name: String, open: () -> java.io.InputStream): Uri = Uri.parse("content://gallery.test/$name").also {
        shadowOf(context.contentResolver).registerInputStreamSupplier(it) { open() }
    }

    private fun photo(name: String, date: String? = "2026:05:03 10:20:30") = gallery(name) {
        ByteArrayInputStream(TestPhotos.jpeg(exif = date?.let { mapOf("DateTimeOriginal" to it) }.orEmpty()))
    }

    private fun all(kind: String, who: ActiveRecords = ActiveRecords()) = runBlocking { records.list(who.space, kind) }
    private fun RawRecord.text(name: String) = data.getValue(name).toString().trim('"')
    private fun uploads() = runBlocking { images.photoUploads(MainSpaces.collection, null, 100).map { it.id } }
    private fun images() = runBlocking { images.photosWithThumbnail(MainSpaces.collection) }

    @Test
    fun roundShotResumesForTheOriginalPlantOnceAfterTheProcessStops() = runBlocking {
        plant()
        val first = photos()
        val (receipt, file) = first.prepareRoundShot(target)
        assertTrue(runCatching { first.prepareRoundShot(target) }.isFailure)
        file.writeBytes(TestPhotos.jpeg())
        // Even after the month used for another app's URIs, this file is here and its destination still matters.
        val nextMonth = object : Clock {
            override fun now() = Instant.parse("2027-02-01T12:00:00Z")
        }
        photos(at = nextMonth).recoverCamera().join()
        photos(at = nextMonth).load().join()
        assertEquals(listOf(receipt.id), all("photos").map { it.key.id })
        assertEquals(target.id, all("photos").single().text("subjectId"))
        assertEquals(1, all("timeline").size)
        assertEquals(listOf(receipt.id), uploads())
        assertFalse(file.exists())
    }

    @Test
    fun aRoundShotTheCameraNeverWroteEndsAtTheNextStart() = runBlocking {
        plant()
        val (receipt, file) = photos().prepareRoundShot(target)
        assertFalse(file.exists())
        val next = photos()
        next.recoverCamera().join()
        next.load().join()
        assertTrue(all("photos").isEmpty())
        assertTrue(next.state.value.waiting.orEmpty().isEmpty())
        assertTrue("Nothing is left to try again", next.state.value.later.isEmpty())
        assertTrue(next.state.value.missing.none { it.again })
        assertEquals("The lost photo is told once", 1, next.state.value.missing.single { it.round == receipt.id }.count)
    }

    @Test
    fun helperCanPhotographACuttingButAChangedCollectionAndAViewerCannotReceiveTheShot() = runBlocking {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        active = helper
        val batch = PhotoTarget(helper.space, SubjectType.Propagation, id(2))
        records.saveLocal(listOf(RawRecord.read(helper.space, "propagations", """{"id":"${batch.id}","nickname":"Pip"}""")))
        val camera = photos()
        val (first, file) = camera.prepareRoundShot(batch)
        file.writeBytes(TestPhotos.jpeg())
        camera.finishRoundShot(first, true).join()
        camera.finishRoundShot(first, true).join() // A repeated callback is not a second capture.
        assertEquals("Propagation", all("photos", helper).single().text("subjectType"))
        assertEquals(batch.id, all("photos", helper).single().text("subjectId"))
        assertEquals(1, all("timeline", helper).size)

        val (second, next) = camera.prepareRoundShot(batch)
        next.writeBytes(TestPhotos.jpeg())
        val other = helper.copy(collectionId = id(100))
        active = other
        camera.finishRoundShot(second, true).join()
        assertEquals(PhotoFailure.OtherCollection, camera.state.value.button?.failure)
        assertTrue(all("photos", other).isEmpty())
        assertEquals(1, all("photos", helper).size)
        assertTrue(inbox.has(second.id))
        active = helper.copy(role = CollectionRole.Viewer)
        assertTrue(runCatching { camera.prepareRoundShot(batch) }.isFailure)
    }

    @Test
    fun cancellingAShutterDropsOnlyThatShotAndReleasesTheButton() = runBlocking {
        plant()
        val camera = photos()
        val (receipt, file) = camera.prepareRoundShot(target)
        file.writeBytes(byteArrayOf(1, 2)) // Camera error part way through.
        camera.finishRoundShot(receipt, false).join()
        photos().load().join()
        assertFalse(file.exists())
        assertTrue(camera.state.value.busy.isEmpty())
        assertTrue(inbox.list().isEmpty())
        assertTrue(all("photos").isEmpty())
    }

    @Test
    fun identificationNeverEntersCameraRecoveryOrTheUploadQueue() = runBlocking {
        val camera = cameraFile(context.cacheDir)
        camera.writeBytes(TestPhotos.jpeg())
        val photos = photos()
        photos.recoverCamera().join()
        val copy = cameraFile(context.cacheDir)
        val original = photos.fetchOriginal(photo("for-identification"), copy)
        assertEquals("2026:05:03 10:20:30", ExifInterface(copy.path).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertTrue(copy.exists())
        assertTrue(camera.exists())
        assertTrue(inbox.list().isEmpty())
        assertTrue(uploads().isEmpty())
        assertTrue(all("photos").isEmpty())
        cleanIdentificationFiles(context.cacheDir, Long.MAX_VALUE)
        assertFalse(camera.exists())

        copy.writeBytes(TestPhotos.jpeg(exif = mapOf("DateTimeOriginal" to "2026:05:03 10:20:30")))
        assertEquals(KeptPhoto.Added, photos.keepIdentification(original, target.copy(draft = true)))
        val waiting = inbox.list().single()
        assertEquals(target.id, waiting.draft)
        assertFalse(waiting.taken)
        assertEquals("2026:05:03 10:20:30", waiting.photo.cameraDate)
        assertFalse(copy.exists())
        assertTrue(uploads().isEmpty())
        assertTrue(all("photos").isEmpty())
    }

    @Test
    fun aNamedCameraPhotoThereIsNoRoomForIsKeptForTheNextStart() = runBlocking {
        plant()
        // A file where the folder should be makes every write fail, as a full phone does
        val root = File(context.filesDir, "photo-inbox").apply { writeText("") }
        val photos = photos()
        val shot = cameraShot(context.cacheDir).apply { writeBytes(TestPhotos.jpeg()) }
        assertEquals(KeptPhoto.Later, photos.keepIdentification(OriginalPhoto(shot, null, now, taken = true), target))
        assertTrue(photos.state.value.button!!.keptByCamera)
        // The sheet deletes its own file afterwards
        shot.delete()

        // One from the gallery is still there, so no copy of it is kept
        val copy = cameraFile(context.cacheDir).apply { writeBytes(TestPhotos.jpeg()) }
        assertEquals(KeptPhoto.No, photos.keepIdentification(OriginalPhoto(copy, null, now, taken = false), target))

        root.delete()
        photos.recoverCamera().join()
        assertEquals(1, photos.state.value.waiting!!.size)
    }

    @Test
    fun aNamedPhotoKeptOnAPlantHasItsOwnDate() = runBlocking {
        plant()
        val photos = photos()
        val original = photos.fetchOriginal(photo("named"), cameraFile(context.cacheDir))
        assertEquals(KeptPhoto.Added, photos.keepIdentification(original, target))
        assertEquals("2026-05-03T10:20:30+00:00", all("photos").single().text("takenAt"))
        assertTrue(inbox.list().isEmpty())
    }

    @Test
    fun aPhotoFromTheGalleryIsSavedWithItsRecordHistoryCoverAndUpload() = runBlocking {
        plant()
        val photos = photos()
        photos.add(listOf(photo("a")), target)!!.join()

        val result = photos.state.value.button!!
        assertEquals(1, result.added)
        assertEquals(0, result.undated)
        assertNull(result.failure)
        val record = all("photos").single()
        assertEquals("Plant", record.text("subjectType"))
        assertEquals(id(1), record.text("subjectId"))
        assertEquals("2026-05-03T10:20:30+00:00", record.text("takenAt"))
        assertEquals("400", record.text("width"))
        assertEquals("200", record.text("height"))
        assertEquals("null", record.text("createdBy"))
        val entry = all("timeline").single()
        assertEquals("Photo", entry.text("kind"))
        assertEquals("[\"${record.key.id}\"]", entry.data["photoIds"].toString())
        val plant = all("plants").single()
        assertEquals(record.key.id, plant.text("coverPhotoId"))
        assertEquals("7", plant.text("madeUp"))
        assertNotNull(images.photo(MainSpaces.collection, record.key.id, PhotoSize.Full))
        assertEquals(listOf(record.key.id), uploads())
        assertEquals(emptyList<WaitingPhoto>(), photos.state.value.waiting)
        assertEquals(listOf(ActiveRecords()), saves)
        assertTrue(photos.state.value.busy.isEmpty())
    }

    @Test
    fun leavingAPotFormOnlyDropsItsOwnPictures() = runBlocking {
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Pot, id(2), draft = true)
        val other = form.copy(id = id(3))
        assertEquals(form, readTarget(saveTarget(form)))
        val photos = photos()
        photos.add(listOf(photo("first")), form)!!.join()
        photos.add(listOf(photo("second")), other)!!.join()
        photos.drop(form).join()
        assertEquals(other.id, photos.state.value.waiting!!.single().draft)
        assertTrue(all("photos").isEmpty())
        assertTrue(uploads().isEmpty())
    }

    @Test
    fun potPhotosWaitForSaveAndDirectCameraShotsUseTheSameQueue() = runBlocking {
        val pot = target.copy(type = SubjectType.Pot)
        val form = pot.copy(id = id(2), draft = true)
        val photos = photos()
        val session = app.stikling.pots.PotsSession(records, active!!, clock, TimeZone.UTC, { true }, {})
        photos.add(listOf(photo("pot", date = null)), form)!!.join()
        assertTrue(all("photos").isEmpty())
        assertTrue(uploads().isEmpty())
        assertEquals(0, photos.state.value.button!!.undated)
        session.save(pot.id, app.stikling.core.pots.LibraryPot(name = "Jar"), null, emptySet(),
            photos = photos, target = form)
        val first = all("photos").single()
        assertEquals("Pot", first.text("subjectType"))
        assertEquals(pot.id, first.text("subjectId"))
        assertTrue(photos.state.value.waiting!!.isEmpty())
        photos.taken(photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }, pot).join()
        val ids = all("photos").map { it.key.id }.toSet()
        assertEquals(2, ids.size)
        assertEquals(ids, uploads().toSet())
        assertEquals(ids, images().toSet())
        assertTrue(all("timeline").isEmpty())
        for (id in ids) assertNotNull(images.photo(pot.space, id, PhotoSize.Full))
        session.cover(pot.id, first.key.id)
        assertEquals(first.key.id, all("pots").single().text("coverPhotoId"))
    }

    private val draft = target.copy(draft = true)
    private val whole: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord> = { _, taken ->
        listOf(RawRecord.read(draft.space, "plants", """{"id":"${id(1)}","nickname":"Fern"}""")) +
            taken.map { RawRecord.read(draft.space, "photos", """{"id":"${it.id}","subjectType":"Plant","subjectId":"${id(1)}"}""") }
    }

    @Test
    fun aNewPlantsPhotosWaitForItAndAreSavedWithIt() = runBlocking {
        photos().add(listOf(photo("a"), photo("b")), draft)!!.join()
        // Started again, as after the app was stopped, they still wait for the same form
        val photos = photos()
        photos.load().join()
        assertEquals(listOf(id(1), id(1)), photos.state.value.waiting!!.map { it.draft })
        assertTrue(all("photos").isEmpty())

        photos.saveWith(draft, ActiveRecords(), plan = whole)

        assertEquals(1, all("plants").size)
        assertEquals(2, all("photos").size)
        assertEquals(all("photos").map { it.key.id }.toSet(), images().toSet())
        assertEquals(2, uploads().size)
        assertTrue(photos.state.value.waiting!!.isEmpty())
        assertTrue(inbox.list().isEmpty())
    }

    @Test
    fun aPhotoForAPlantThatIsNotSavedSaysWhenItsDayIsAGuess() = runBlocking {
        val photos = photos()
        photos.add(listOf(photo("dated"), photo("undated", date = null)), draft)!!.join()
        assertEquals(1, photos.state.value.button!!.undated)
        assertEquals(0, photos.state.value.button!!.added)

        // The ones before it are not counted again, and one just taken is from now
        photos.add(listOf(photo("another")), draft)!!.join()
        assertEquals(0, photos.state.value.button!!.undated)
        val file = photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }
        photos.taken(file, draft).join()
        assertEquals(0, photos.state.value.button!!.undated)
        assertEquals(4, photos.state.value.waiting!!.size)
    }

    @Test
    fun aPlantThatIsntSavedLeavesItsPhotosWaiting() = runBlocking {
        val photos = photos()
        photos.add(listOf(photo("a")), draft)!!.join()

        // The form was refused
        photos.saveWith(draft, ActiveRecords()) { _, _ -> emptyList() }
        // The collection was changed while it was saved
        val other = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        val failed = runCatching { photos.saveWith(draft, ActiveRecords()) { store, taken -> active = other; whole(store, taken) } }

        assertTrue(failed.isFailure)
        assertTrue(all("plants").isEmpty() && all("photos").isEmpty())
        assertTrue(images().isEmpty() && uploads().isEmpty())
        assertEquals(1, inbox.list().size)
    }

    @Test
    fun aPhotoThatComesInAfterTheFormWasLeftIsNotKept() = runBlocking {
        val photos = photos()
        photos.drop(draft).join()
        photos.add(listOf(photo("a")), draft)!!.join()
        photos.add(listOf(photo("b")), draft.copy(id = id(2)))!!.join()

        assertEquals(listOf(id(2)), inbox.list().map { it.draft })
    }

    @Test
    fun leavingANewPlantDropsOnlyItsOwnPhotos() = runBlocking {
        val photos = photos()
        photos.add(listOf(photo("a"), photo("b")), draft)!!.join()
        photos.add(listOf(photo("c")), draft.copy(id = id(2)))!!.join()
        val first = photos.state.value.waiting!!.first { it.draft == id(1) }.id

        photos.drop(draft, listOf(first))!!.join()
        assertEquals(2, inbox.list().size)
        photos.drop(draft)!!.join()

        assertEquals(listOf(id(2)), inbox.list().map { it.draft })
    }

    @Test
    fun whatGoesWrongWithOnePhotoLeavesTheOthersSaved() {
        plant()
        val photos = photos()
        runBlocking {
            photos.add(listOf(
                photo("good"),
                gallery("damaged") { ByteArrayInputStream(TestPhotos.jpeg().copyOf(30)) },
                gallery("text") { ByteArrayInputStream("Not a photo at all".toByteArray()) },
                gallery("gone") { throw FileNotFoundException() },
                photo("undated", date = null),
            ), target)!!.join()
        }
        val result = photos.state.value.button!!
        assertEquals(2, result.added)
        assertEquals(1, result.undated)
        assertEquals(mapOf(PhotoProblem.Unreadable to 1, PhotoProblem.Unsupported to 1, PhotoProblem.Gone to 1), result.problems)
        assertEquals(2, all("photos").size)
    }

    @Test
    fun aHelpersPhotoGoesOnANoteAndLeavesTheCover() {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        active = helper
        plant(who = helper)
        runBlocking { photos().add(listOf(photo("a")), target.copy(space = helper.space))!!.join() }

        assertEquals(id(98), all("photos", helper).single().text("createdBy"))
        assertEquals("Note", all("timeline", helper).single().text("kind"))
        assertFalse("coverPhotoId" in all("plants", helper).single().data)
    }

    @Test
    fun aViewerAddsNothingAndThePhotoWaits() {
        val viewer = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Viewer)
        active = viewer
        plant(who = viewer)
        val photos = photos()
        runBlocking { photos.add(listOf(photo("a")), target.copy(space = viewer.space))!!.join() }

        assertEquals(PhotoFailure.NotAllowed, photos.state.value.button!!.failure)
        assertEquals(0, all("photos", viewer).size)
        assertEquals(1, photos.state.value.waiting!!.size)
    }

    @Test
    fun aPlantThatIsDeletedOrMissingTakesNoPhotosAndTheyWait() {
        val photos = photos()
        runBlocking { photos.add(listOf(photo("a")), target)!!.join() }
        assertEquals(PhotoFailure.SubjectGone, photos.state.value.button!!.failure)

        plant(""","deletedAt":"2026-12-01T10:00:00+00:00"""")
        val waiting = photos.state.value.waiting!!.map { it.id }
        runBlocking { photos.place(waiting, target, null, null)!!.join() }
        assertEquals(PhotoFailure.SubjectGone, photos.state.value.page!!.failure)
        assertEquals(waiting, photos.state.value.waiting!!.map { it.id })
        assertEquals(0, all("photos").size)
        assertTrue(images().isEmpty())
    }

    @Test
    fun aPlantsDeletionIsReadFromItsLastSpelling() = runBlocking {
        val photos = photos()
        plant(""","deletedAt":null,"DeletedAt":"2026-12-01T10:00:00+00:00"""")
        photos.add(listOf(photo("a")), target)!!.join()
        assertEquals(PhotoFailure.SubjectGone, photos.state.value.button!!.failure)
        assertEquals(0, all("photos").size)

        plant(""","deletedAt":"2026-12-01T10:00:00+00:00","DeletedAt":null""")
        photos.place(photos.state.value.waiting!!.map { it.id }, target, null, null)!!.join()
        assertNull(photos.state.value.page!!.failure)
        assertEquals(1, all("photos").size)
    }

    @Test
    fun aLatePhotoForAWishFollowsItToAPlantThatIsBack() = runBlocking {
        plant(""","deletedAt":"2026-12-01T10:00:00+00:00","DeletedAt":null""")
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "wishes",
            """{"id":"${id(5)}","name":"Fern","gotOn":"2026-12-01","plantId":"${id(1)}"}""")))
        photos().add(listOf(photo("a")), target.copy(type = SubjectType.Wish, id = id(5)))!!.join()

        assertEquals(id(1), all("photos").single().text("subjectId"))
    }

    @Test
    fun aDoubleTapAddsThePhotosOnce() = runBlocking {
        plant()
        val gate = CompletableDeferred<Unit>()
        val slow = object : MediaStore by images {
            override suspend fun putPhoto(
                space: app.stikling.core.storage.RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean,
            ) {
                gate.await()
                images.putPhoto(space, id, full, thumbnail, queue)
            }
        }
        val photos = photos(media = slow)
        photos.add(listOf(photo("a"), photo("b")), null)!!.join()
        val ids = photos.state.value.waiting!!.map { it.id }
        assertEquals(2, ids.size)

        val first = photos.place(ids, target, "New leaf", LocalDate(2026, 12, 1))
        assertNull(photos.place(ids, target, "New leaf", LocalDate(2026, 12, 1)))
        assertNull(photos.discard(ids))
        gate.complete(Unit)
        first!!.join()

        assertEquals(ids.toSet(), all("photos").map { it.key.id }.toSet())
        assertEquals(setOf("2026-12-01T12:00:00+00:00"), all("photos").map { it.text("takenAt") }.toSet())
        val entry = all("timeline").single()
        assertEquals("Note", entry.text("kind"))
        assertEquals("New leaf", entry.text("text"))
        assertEquals(1, saves.size)
    }

    @Test
    fun aChangeOfCollectionWhileTheImagesAreSavedAddsNothingAnywhere() = runBlocking {
        plant()
        val other = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        val switching = object : MediaStore by images {
            override suspend fun putPhoto(
                space: app.stikling.core.storage.RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean,
            ) {
                images.putPhoto(space, id, full, thumbnail, queue)
                active = other
            }
        }
        val photos = photos(media = switching)
        photos.add(listOf(photo("a")), target)!!.join()

        assertEquals(PhotoFailure.OtherCollection, photos.state.value.button!!.failure)
        assertEquals(0, all("photos").size + all("photos", other).size)
        assertTrue(images().isEmpty() && uploads().isEmpty())
        assertEquals(1, photos.state.value.waiting!!.size)
        assertTrue(saves.isEmpty())
    }

    @Test
    fun aDatabaseErrorLeavesNoFilesBehindAndTheNextTrySaves() = runBlocking {
        plant()
        var fail = true
        val store = object : RecordStore by records {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (fail) throw IllegalStateException("Made up")
                this@PhotosTest.records.saveLocal(records)
            }
        }
        val photos = photos(store)
        photos.add(listOf(photo("a")), target)!!.join()
        assertEquals(PhotoFailure.NotSaved, photos.state.value.button!!.failure)
        assertTrue(images().isEmpty() && uploads().isEmpty())
        val waiting = photos.state.value.waiting!!.single().id

        fail = false
        photos.place(listOf(waiting), target, null, null)!!.join()
        assertEquals(waiting, all("photos").single().key.id)
        assertEquals(setOf(waiting), images())
        assertEquals(0, photos.state.value.waiting!!.size)
    }

    @Test
    fun aCoverThatCannotBeSavedIsSetWhenThePhotoIsTriedAgain() = runBlocking {
        plant()
        var fail = true
        val store = object : RecordStore by records {
            override suspend fun edit(
                key: app.stikling.core.storage.RecordKey, edits: List<app.stikling.core.storage.JsonEdit>,
            ): RawRecord? = if (fail) throw IllegalStateException("Made up") else records.edit(key, edits)

            override suspend fun saveLocal(records: List<RawRecord>) {
                if (fail && records.any { it.key.kind == "plants" }) throw IllegalStateException("Made up")
                this@PhotosTest.records.saveLocal(records)
            }
        }
        val photos = photos(store)
        photos.add(listOf(photo("a")), target)!!.join()
        assertEquals(PhotoFailure.NotSaved, photos.state.value.button!!.failure)
        val waiting = photos.state.value.waiting!!.single().id
        assertEquals(0, all("photos").size + all("timeline").size)
        assertTrue(images().isEmpty())

        fail = false
        photos.place(listOf(waiting), target, null, null)!!.join()
        assertEquals(waiting, all("photos").single().key.id)
        assertEquals(1, all("timeline").size)
        assertEquals(waiting, all("plants").single().text("coverPhotoId"))
        assertEquals(0, photos.state.value.waiting!!.size)
    }

    /** An inbox where the first [failures] moves are refused, and how many times it tried to move something. */
    private fun refusing(failures: Int): Pair<PhotoInbox, () -> Int> {
        var tries = 0
        return PhotoInbox(context, clock) { from, to ->
            if (++tries <= failures) throw IOException("Refused")
            java.nio.file.Files.move(from.toPath(), to.toPath())
        } to { tries }
    }

    @Test
    fun aMoveThatIsRefusedTwiceIsTriedAgainAndThePhotoWaits() {
        val (inbox, tries) = refusing(2)
        inbox.add(id(5), photo("a"))
        assertEquals(3, tries())
        val waiting = inbox.list().single()
        assertEquals(id(5), waiting.id)
        assertTrue(waiting.full.length() > 0 && waiting.thumbnail.length() > 0)
    }

    @Test
    fun aMoveThatIsAlwaysRefusedSaysThePhoneIsFullAndLeavesNothingHalfDone() {
        val (inbox, tries) = refusing(Int.MAX_VALUE)
        val problem = org.junit.Assert.assertThrows(PhotoException::class.java) { inbox.add(id(5), photo("a")) }
        assertEquals(PhotoProblem.Full, problem.problem)
        assertEquals(4, tries())
        assertTrue(inbox.list().isEmpty())
        assertEquals(0, File(context.filesDir, "photo-inbox/tmp").list()!!.size)
    }

    @Test
    fun aFullPhoneSaysSoAndThePhotosWait() = runBlocking {
        plant()
        val full = object : MediaStore by images {
            override suspend fun putPhoto(
                space: app.stikling.core.storage.RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean,
            ) = throw IOException("write failed: ENOSPC (No space left on device)")
        }
        val photos = photos(media = full)
        photos.add(listOf(photo("a")), target)!!.join()
        assertEquals(PhotoFailure.NoSpace, photos.state.value.button!!.failure)
        assertEquals(1, photos.state.value.waiting!!.size)
        assertEquals(0, all("photos").size)
    }

    @Test
    fun aPhotoThatCannotBeKeptIsCountedAndACameraPhotoKeepsItsFile() = runBlocking {
        plant()
        // A file where the folder should be makes every write fail, as a full phone does
        val root = File(context.filesDir, "photo-inbox").apply { writeText("") }
        val photos = photos()
        photos.add(listOf(photo("a")), target)!!.join()
        assertEquals(mapOf(PhotoProblem.Full to 1), photos.state.value.button!!.problems)

        val file = photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }
        photos.taken(file, target).join()
        assertTrue(photos.state.value.button!!.keptByCamera)
        assertTrue(file.exists())

        root.delete()
        photos.recoverCamera().join()
        assertFalse(file.exists())
        assertEquals(listOf(file.nameWithoutExtension), photos.state.value.waiting!!.map { it.id })
    }

    @Test
    fun aPhotoJustTakenIsDatedNowAndItsDayIsNoGuess() = runBlocking {
        plant()
        val photos = photos()
        val file = photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }
        file.setLastModified(now.toEpochMilliseconds() - 60_000)
        photos.taken(file, target).join()
        val result = photos.state.value.button!!
        assertEquals(1 to 0, result.added to result.undated)
        assertEquals("2026-12-17T11:59:00+00:00", all("photos").single().text("takenAt"))
        assertFalse(file.exists())
    }

    @Test
    fun aStopBeforeTheRecordsWereSavedFreesTheImagesAndThePhotoWaits() = runBlocking {
        plant()
        photos().add(listOf(photo("a")), null)!!.join()
        val id = inbox.list().single().id
        inbox.startPlacing(MainSpaces.collection.id, listOf(id))
        images.putPhoto(MainSpaces.collection, id, TestPhotos.jpeg(), TestPhotos.jpeg())

        val restarted = photos()
        restarted.load().join()
        assertEquals(listOf(id), restarted.state.value.waiting!!.map { it.id })
        assertTrue(images().isEmpty() && uploads().isEmpty())
        assertNull(inbox.placing())
    }

    @Test
    fun aStopAfterTheRecordsWereSavedFinishesWithoutAddingTwice() = runBlocking {
        plant()
        photos().add(listOf(photo("a")), null)!!.join()
        val id = inbox.list().single().id
        inbox.startPlacing(MainSpaces.collection.id, listOf(id))
        images.putPhoto(MainSpaces.collection, id, TestPhotos.jpeg(), TestPhotos.jpeg())
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "photos", """{"id":"$id"}""")))

        val restarted = photos()
        restarted.load().join()
        assertEquals(0, restarted.state.value.waiting!!.size)
        assertEquals(setOf(id), images())
        assertEquals(1, all("photos").size)
    }

    @Test
    fun theSameShareStartedOverIsTakenInOnce() = runBlocking {
        val uris = listOf(photo("a"), photo("b"))
        photos().share("token", uris).join()
        val again = photos()
        again.share("token", uris).join()
        assertEquals(2, again.state.value.waiting!!.size)
        assertTrue(again.state.value.page!!.problems.isEmpty())
    }

    @Test
    fun anotherAppCannotPointAtStiklingsOwnFiles() = runBlocking {
        val photos = photos()
        val own = File(context.filesDir, "own.jpg").apply { writeBytes(TestPhotos.jpeg()) }
        photos.share("token", listOf(Uri.fromFile(own), Uri.parse("content://${context.packageName}.photos/camera/own.jpg"))).join()
        assertEquals(mapOf(PhotoProblem.Gone to 2), photos.state.value.page!!.problems)
        assertEquals(0, photos.state.value.waiting!!.size)
    }

    @Test
    fun discardingTakesOnlyThePickedPhotosOffTheList() = runBlocking {
        val photos = photos()
        photos.add(listOf(photo("a"), photo("b")), null)!!.join()
        val (first, second) = photos.state.value.waiting!!.map { it.id }
        photos.discard(listOf(first))!!.join()
        assertEquals(listOf(second), photos.state.value.waiting!!.map { it.id })
        assertEquals(listOf(second), File(context.filesDir, "photo-inbox/waiting").list()!!.toList())
    }

    @Test
    fun aPhotoFromTheCameraWaitsForTheSignInOfAnAppThatJustStarted() = runBlocking {
        plant()
        active = null
        val read = CompletableDeferred<Unit>()
        val photos = Photos(
            CoroutineScope(SupervisorJob() + Dispatchers.Default), PhotoInbox(context, clock), { records }, { images },
            { active }, { synchronized(saves) { saves += it } }, clock, { TimeZone.UTC }, signInRead = { read.await() },
        )
        val job = photos.taken(photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }, target)
        while (inbox.list().isEmpty()) kotlinx.coroutines.delay(10)
        active = ActiveRecords()
        read.complete(Unit)
        job.join()

        assertNull(photos.state.value.button!!.failure)
        assertEquals(id(1), all("photos").single().text("subjectId"))
    }

    @Test
    fun aWishDraftSurvivesTheAppBeingClosedBehindTheCamera() = runBlocking {
        val wishDraft = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(2), draft = true)
        val photos = photos()
        photos.add(listOf(photo("a")), wishDraft)!!.join()

        // Started again, as after the app was stopped, the photo still waits for the same wish form
        val restarted = photos()
        restarted.load().join()
        assertEquals(listOf(id(2)), restarted.state.value.waiting!!.map { it.draft })
        assertTrue(all("photos").isEmpty())
        assertTrue(all("wishes").isEmpty())
    }

    @Test
    fun anOldSavedDraftTextIsStillAPlant() {
        // The older version saved "Draft|id|space" for a plant draft
        val restored = readTarget("Draft|${id(1)}|${MainSpaces.collection.id}")
        assertEquals(SubjectType.Plant, restored.type)
        assertTrue(restored.draft)
        assertEquals(id(1), restored.id)
    }

    @Test
    fun aWishDraftTextKeepsItsType() {
        val saved = saveTarget(PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(2), draft = true))
        val restored = readTarget(saved)
        assertEquals(SubjectType.Wish, restored.type)
        assertTrue(restored.draft)
        assertEquals(id(2), restored.id)
        assertEquals("wishes", restored.key.kind)
    }

    @Test
    fun aPropagationDraftTextKeepsItsType() {
        val draft = PhotoTarget(MainSpaces.collection, SubjectType.Propagation, id(2), draft = true)
        assertEquals(draft, readTarget(saveTarget(draft)))
    }
}
