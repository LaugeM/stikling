package app.stikling.pots

import android.os.Looper
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.edits.EditQuestion
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.PhotoSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PotsViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun waitFor(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun deletingAPotRemovesOnlyItsOrdinaryPhotoFilesWithoutAScreen() {
        val received = RawRecord.read(space, "photos",
            """{"id":"${id(10)}","subjectType":"Pot","subjectId":"${id(1)}","ReceivedHistoryId":"${id(11)}","future":42}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(space, "pots", """{"id":"${id(1)}","name":"Box","group":"Inner","topCm":"13"}"""),
                RawRecord.read(space, "photos", """{"id":"${id(9)}","subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-01-01T00:00:00Z"}"""),
            ))
            app.media.putPhoto(space, id(9), byteArrayOf(1), byteArrayOf(2))
        }
        val active = runBlocking { app.sync.active() }
        assertEquals(space, active.space)
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        model.load(view, "en") { "Box" }
        waitFor { model.data(space) != null || model.failed }
        assertNotNull("The pot library did not load", model.data(space))

        // This received photo arrives after the library opened. Re-read inside the deletion lock.
        runBlocking {
            app.records.open().saveLocal(listOf(received))
            app.media.putPhoto(space, id(10), byteArrayOf(3), byteArrayOf(4))
        }
        model.remove(view, "en", id(1), { "Box" })

        waitFor { model.removedId != null || model.saveError(space) || !model.busy }
        assertTrue("The delete did not finish", model.removedId == id(1))
        assertFalse(runBlocking { app.media.hasPhoto(space, id(9), PhotoSize.Full) })
        assertFalse(runBlocking { app.media.hasPhoto(space, id(9), PhotoSize.Thumbnail) })
        assertEquals(received, runBlocking { app.records.open().find(received.key) })
        assertArrayEquals(byteArrayOf(3), runBlocking { app.media.photo(space, id(10), PhotoSize.Full) })
        assertArrayEquals(byteArrayOf(4), runBlocking { app.media.photo(space, id(10), PhotoSize.Thumbnail) })
    }

    @Test
    fun aSaveSetsTheSavedFormStateForTheScreenToActOn() {
        runBlocking {
            app.records.open().saveLocal(emptyList())
        }
        val active = runBlocking { app.sync.active() }
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        model.load(view, "en") { "Box" }
        waitFor { model.data(space) != null || model.failed }

        val pot = LibraryPot(
            kind = LibraryKind.Inner,
            name = "Box",
            topCm = "13",
        )
        model.save(view, "en", id(1), pot, null, emptySet(), { "Box" }, anotherSize = true)

        waitFor { model.savedForm != null || model.saveError(space) || !model.busy }
        assertEquals(id(1) to true, model.savedForm)
        assertFalse("The save should not have failed", model.saveError(space))

        model.clearSavedForm()
        assertEquals(null, model.savedForm)
    }

    @Test
    fun aPotSavedBeforeTheLibraryIsReadIsStillSaved() {
        runBlocking { app.records.open().saveLocal(emptyList()) }
        runBlocking { app.sync.active() }
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        val opened = CompletableDeferred<Unit>()
        model.openStore = {
            opened.await()
            app.records.open()
        }
        model.load(view, "en") { "Box" }
        val pot = LibraryPot(kind = LibraryKind.Inner, name = "Box", topCm = "13")
        model.save(view, "en", id(1), pot, null, emptySet(), { "Box" }, anotherSize = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("The form has to show that it is saving", model.busy)

        // A new revision starts the read again while the save waits
        model.load(view, "en") { "Box" }
        opened.complete(Unit)

        waitFor { !model.busy }
        assertEquals(id(1) to false, model.savedForm)
        assertFalse(model.saveError(space))
        assertNotNull(runBlocking { app.records.open().find(RecordKey(space, "pots", id(1))) })
    }

    @Test
    fun aPotSavedWhenTheLibraryCannotBeReadSaysSo() {
        runBlocking { app.sync.active() }
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        model.openStore = { error("No store") }
        model.load(view, "en") { "Box" }
        waitFor { model.failed }
        val pot = LibraryPot(kind = LibraryKind.Inner, name = "Box", topCm = "13")
        model.save(view, "en", id(1), pot, null, emptySet(), { "Box" }, anotherSize = false)

        waitFor { model.saveError(space) }
        assertTrue(model.saveError(space))
        assertFalse(model.busy)
        assertEquals(null, model.savedForm)
    }

    @Test
    fun anOpenFormReportsADeletionInsteadOfClosingAfterSave() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(space, "pots", """{"id":"${id(1)}","name":"Box","group":"Inner","topCm":"13"}"""),
            ))
        }
        val active = runBlocking { app.sync.active() }
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        model.load(view, "en") { "Box" }
        waitFor { model.data(space) != null || model.failed }

        model.readPot(view, id(1))

        waitFor { model.potRead != null || model.readError(space) }
        val read = model.potRead
        assertNotNull("The read did not finish", read)
        assertEquals(id(1), read!!.id)
        assertNotNull(read.record)
        assertFalse("The read should not have failed", model.readError(space))

        model.clearPotRead()
        assertEquals(null, model.potRead)

        val original = requireNotNull(read.record)
        val edited = LibraryPot.from(original.data).copy(name = "New name")
        val deleted = RawRecord.read(space, "pots", """{"id":"${id(1)}","deletedAt":"2026-01-01T00:00:00Z"}""")
        runBlocking { app.records.open().saveLocal(listOf(deleted)) }
        model.save(view, "en", id(1), edited, original, emptySet(), { "Box" }, anotherSize = false)

        waitFor { !model.busy }
        assertEquals(EditQuestion.Deleted, model.question.question)
        assertEquals(null, model.savedForm)
    }

    @Test
    fun aPhotoBroughtBackUnderAnotherSpellingKeepsItsFiles() {
        val photo = """"id":"${id(9)}","subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-01-01T00:00:00Z""""
        val store = runBlocking {
            app.records.open().also { store ->
                store.saveLocal(listOf(
                    RawRecord.read(space, "pots", """{"id":"${id(1)}","name":"Box","group":"Inner","topCm":"13"}"""),
                    RawRecord.read(space, "photos", "{$photo}"),
                ))
                app.media.putPhoto(space, id(9), byteArrayOf(1), byteArrayOf(2))
            }
        }
        val view = CollectionView(space, revision = System.nanoTime())
        app.collectionView.value = view
        val model = PotsViewModel(app)
        model.load(view, "en") { "Box" }
        waitFor { model.data(space) != null || model.failed }

        // Holds back the freeing of the files until the photo has been brought back, as a sync can
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = CoroutineScope(Dispatchers.IO).launch {
            app.media.withSpaceLock(space) {
                held.complete(Unit)
                release.await()
            }
        }
        runBlocking { held.await() }
        model.remove(view, "en", id(1), { "Box" })
        fun deletedAt() = runBlocking {
            store.findMany(space, "photos", listOf(id(9))).single().data["deletedAt"] as? JsonPrimitive
        }
        waitFor { deletedAt()?.isString == true }
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(space, "photos", """{$photo,"deletedAt":${deletedAt()},"DeletedAt":null}""")))
        }
        release.complete(Unit)
        waitFor { model.removedId != null }
        runBlocking { holder.join() }

        assertEquals(id(1), model.removedId)
        assertTrue(runBlocking { app.media.hasPhoto(space, id(9), PhotoSize.Full) })
    }
}
