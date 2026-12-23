package app.stikling.pots

import android.os.Looper
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.PhotoSize
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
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
    fun deletingAPotRemovesItsPhotoFilesWithoutAScreen() {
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
        val done = AtomicBoolean()

        model.remove(view, "en", id(1), { "Box" }) { done.set(true) }

        waitFor { done.get() || model.saveError(space) || !model.busy }
        assertTrue("The delete did not finish", done.get())
        assertFalse(runBlocking { app.media.hasPhoto(space, id(9), PhotoSize.Full) })
        assertFalse(runBlocking { app.media.hasPhoto(space, id(9), PhotoSize.Thumbnail) })
    }
}
