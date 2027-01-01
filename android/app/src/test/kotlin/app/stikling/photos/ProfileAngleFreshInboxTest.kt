package app.stikling.photos

import android.content.Context
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.photos.ProfileAngleDraft
import app.stikling.core.photos.ghostChoices
import app.stikling.core.storage.MainSpaces
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A new Photos + PhotoInbox. Only the files and the serialized form survive, not the old button/result/flow. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileAngleFreshInboxTest {
    @Test fun retakeWaitsForAReadableInboxAndAResolvedCandidate() {
        val subject = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        val kept = subject.copy(id = id(41), draft = true)
        val pending = ProfileAngleDraft(saveTarget(subject), kept = kept.id).aim(id(42)).captured()
        val inbox = PhotosState(waiting = emptyList())
        val resolved = inbox.restoreAngleCandidate(subject, pending, recovered = true)
        assertFalse(inbox.canAim(pending, kept, recovered = true))
        assertFalse(inbox.canAim(resolved, kept, recovered = false))
        assertFalse(PhotosState().canAim(resolved, kept, recovered = true))
        assertFalse(inbox.copy(readFailed = true).canAim(resolved, kept, recovered = true))
        assertFalse(inbox.copy(busy = mapOf(kept to 1)).canAim(resolved, kept, recovered = true))
        assertTrue(inbox.canAim(resolved, kept, recovered = true))
    }

    @Test fun anUnreadableReplacementWithoutItsOldReceiptCanStillSaveTheOriginal() = runBlocking {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val store = MemoryRecordStore()
        val media = MemoryMediaStore { now }
        val subject = PhotoTarget(MainSpaces.collection, SubjectType.Propagation, id(1))
        val kept = subject.copy(id = id(41), draft = true)
        val next = subject.copy(id = id(42), draft = true)
        val scopes = mutableListOf<CoroutineScope>()
        fun service() = Photos(CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it },
            PhotoInbox(ctx), { store }, { media }, { ActiveRecords() }, {})
        try {
            store.put("propagations", """{"id":"${id(1)}","nickname":"Pip","startedOn":"2026-03-01"}""")
            val previous = service()
            previous.load().join()
            val (receipt, cameraFile) = previous.prepareRoundShot(kept)
            cameraFile.writeBytes(TestPhotos.jpeg(48, 24))
            previous.finishRoundShot(receipt, true).join()
            val original = checkNotNull(previous.state.value.waiting).single().id
            val uri = Uri.parse("content://gallery.test/unreadable")
            shadowOf(ctx.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(byteArrayOf(1, 2)) }
            val draft = ProfileAngleDraft(saveTarget(subject)).aim(kept.id).accept(kept.id)
                .aim(next.id).usePicker().captured()
            checkNotNull(previous.add(listOf(uri), next)).join()
            assertTrue(checkNotNull(previous.state.value.button).problems.isNotEmpty())
            // The screen didn't observe the failure before shutdown.
            val savedForm = Json.encodeToString(draft)
            scopes.first().cancel()
            val fresh = service()
            assertEquals(PhotosState(), fresh.state.value)
            val restored = Json.decodeFromString<ProfileAngleDraft>(savedForm)
            assertEquals(restored, fresh.state.value.restoreAngleCandidate(subject, restored, recovered = false))
            fresh.load().join()
            assertNull(fresh.state.value.button)
            val ready = fresh.state.value.restoreAngleCandidate(subject, restored, recovered = true)
            assertNull(ready.next)
            assertEquals(kept.id, ready.kept)
            val ids = fresh.state.value.waiting.orEmpty().filter { it.draft == ready.kept }.map { it.id }
            assertEquals(listOf(original), ids)
            assertTrue(ready.maySave(true, true, false, ids.size))
            // There are no earlier reference choices to offer a way out via Retake.
            assertTrue(store.ghostChoices(subject.space, subject.type, subject.id, TimeZone.UTC).isEmpty())
            checkNotNull(fresh.placeEntry(ids, subject, "Old note", null, MeasureDraft(), kept, angleUser = ActiveRecords())).join()
            assertEquals(original, store.list(subject.space, "photos").single().key.id)
            assertEquals("Old note", store.list(subject.space, "timeline").single().data.getValue("text").jsonPrimitive.content)
            assertTrue(fresh.state.value.waiting!!.isEmpty())
        } finally { scopes.forEach { it.cancel() } }
    }
}
