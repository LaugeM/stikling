package app.stikling.rooms

import android.os.Looper
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaceWriterTest {
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for PlaceWriter." }
            Thread.sleep(5)
        }
    }

    @Test
    fun recoversAfterCancellation() {
        val writer = PlaceWriter()
        assertTrue(writer.run("first") { throw CancellationException("cancelled") })
        await { !writer.busy }
        assertNull(writer.done)

        assertTrue(writer.run("second") { PlaceOutcome.Saved })
        await { !writer.busy && writer.done != null }
        assertFalse(writer.busy)
        assertEquals(PlaceDone("second", PlaceOutcome.Saved), writer.done)
    }

    @Test
    fun recoversAfterFailingWrite() {
        val writer = PlaceWriter()
        assertTrue(writer.run("first") { error("database unavailable") })
        await { !writer.busy && writer.done != null }
        assertEquals(PlaceDone("first", PlaceOutcome.Failed), writer.done)
        writer.taken()

        assertTrue(writer.run("second") { PlaceOutcome.Saved })
        await { !writer.busy && writer.done != null }
        assertFalse(writer.busy)
        assertEquals(PlaceDone("second", PlaceOutcome.Saved), writer.done)
    }
}
