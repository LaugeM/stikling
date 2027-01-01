package app.stikling.photos

import android.content.Context
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
import java.io.ByteArrayInputStream
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real photo queue and record transaction, using only made-up images, roles and records. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEntryTransactionTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val clock = object : Clock { override fun now() = app.stikling.today.TodayRecords.now }
    private val records = MemoryRecordStore()
    private val images = MemoryMediaStore { now }
    private var who = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
    private val target = PhotoTarget(who.space, SubjectType.Plant, id(1))
    private val form = target.copy(id = id(2), draft = true)
    private val height = MeasurementForm.fields(emptyList(), emptyList(), MeasureDraft()).single { it.kind == MeasureKind.Height }
    private val reading = MeasurementForm.type(height, "3,5", emptyList(), MeasureDraft(), false, true)
    private fun camera(store: RecordStore = records) = Photos(
        CoroutineScope(SupervisorJob() + Dispatchers.Default), PhotoInbox(context, clock), { store }, { images },
        { who }, {}, clock, { TimeZone.UTC },
    )
    private fun image(name: String) = Uri.parse("content://gallery.test/$name").also {
        shadowOf(context.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
    }
    private suspend fun seed() {
        records.saveLocal(listOf(RawRecord.read(who.space, "plants", """{"id":"${target.id}","nickname":"Pip"}""")))
    }
    private suspend fun assertNoPartialSave() {
        for (kind in listOf("photos", "timeline", "measurements")) assertTrue(kind, records.list(target.space, kind).isEmpty())
        assertTrue(images.photosWithThumbnail(target.space).isEmpty())
        assertTrue(images.photoUploads(target.space, null, 100).isEmpty())
    }

    @Test fun failedRecordWriteKeepsTheExactPhotoAndARepeatAddsOnlyOneLinkedMeasurement() = runBlocking {
        seed()
        var fail = true
        val store = object : RecordStore by records {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (fail && records.any { it.key.kind == "measurements" }) error("Synthetic failed transaction")
                this@PhotoEntryTransactionTest.records.saveLocal(records)
            }
        }
        val camera = camera(store)
        camera.add(listOf(image("leaf")), form)!!.join()
        val shot = camera.state.value.waiting!!.single()
        val bytes = shot.full.readBytes()
        val receipt = id(401)
        camera.placeEntry(listOf(shot.id), target, "new leaf", null, reading, form, receipt)!!.join()
        assertEquals(PhotoFailure.NotSaved, camera.state.value.button?.failure)
        assertEquals(form.id, camera.state.value.button?.sourceDraft)
        assertNoPartialSave()
        assertArrayEquals(bytes, camera.state.value.waiting!!.single().full.readBytes())

        fail = false
        camera.placeEntry(listOf(shot.id), target, "new leaf", null, reading, form, receipt)!!.join()
        assertEquals(1, camera.state.value.button?.added)
        val entry = records.list(target.space, "timeline").single()
        val measure = records.list(target.space, "measurements").single()
        assertEquals(receipt, measure.key.id)
        assertEquals(receipt, camera.state.value.button?.measureReceipt)
        assertEquals(shot.id, records.list(target.space, "photos").single().key.id)
        assertEquals(entry.key.id, measure.data.getValue("entryId").toString().trim('"'))
        assertEquals("3.5", measure.data.getValue("value").toString())
        assertTrue(camera.state.value.waiting!!.isEmpty())
        camera.placeEntry(listOf(shot.id), target, "new leaf", null, reading, form, receipt)!!.join()
        assertEquals(1, records.list(target.space, "measurements").size)
        assertEquals(1, records.list(target.space, "timeline").size)
    }

    @Test fun differentFormViewerHelperAndChangedCollectionCannotConsumeTheImageOrReading() = runBlocking {
        seed()
        val editor = who
        val camera = camera()
        camera.add(listOf(image("leaf")), form)!!.join()
        val shot = camera.state.value.waiting!!.single().id
        suspend fun attempt(from: PhotoTarget = form) {
            camera.placeEntry(listOf(shot), target, null, null, reading, from)!!.join()
            assertTrue(camera.state.value.button?.failure != null)
            assertNoPartialSave()
            assertEquals(shot, camera.state.value.waiting!!.single().id)
        }
        attempt(form.copy(id = id(301)))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            who = editor.copy(role = role)
            attempt()
        }
        who = ActiveRecords(Login(null), id(97), id(99), CollectionRole.Editor)
        attempt()
        who = editor
        camera.placeEntry(listOf(shot), target, null, null, reading, form)!!.join()
        assertEquals(1, records.list(target.space, "measurements").size)
    }

    @Test fun aLateAnswerCannotClearNewTextOrADifferentDay() {
        val choices = PhotoChoices(note = "leaf", day = 42L, measures = reading)
        choices.submitPhotos(listOf(id(3)), target, id(4))
        choices.measures = reading.copy(open = false)
        assertTrue(choices.sameEntry)
        choices.note = "another leaf"
        assertFalse(choices.sameEntry)
        choices.note = "leaf"
        choices.day = null
        assertFalse(choices.sameEntry)
    }

    @Test fun aMissingPhotoDoesNotConsumeTheRestOfAMeasuredBatch() = runBlocking {
        seed()
        val camera = camera()
        camera.add(listOf(image("leaf")), null)!!.join()
        val shot = camera.state.value.waiting!!.single().id
        camera.placeEntry(listOf(shot, id(600)), target, null, null, reading)!!.join()
        assertEquals(PhotoFailure.NotSaved, camera.state.value.page?.failure)
        assertEquals(shot, camera.state.value.waiting!!.single().id)
        assertNoPartialSave()
    }

    @Test fun leavingAnUnsubmittedPhotoMeasurementDropsOnlyThatPrivateStage() = runBlocking {
        seed()
        val camera = camera()
        camera.add(listOf(image("keep-loose")), null)!!.join()
        camera.add(listOf(image("cancel")), form)!!.join()
        val loose = camera.state.value.waiting!!.single { it.draft == null }.id
        camera.drop(form).join()
        assertEquals(loose, camera.state.value.waiting!!.single().id)
        assertNoPartialSave()
    }
}
