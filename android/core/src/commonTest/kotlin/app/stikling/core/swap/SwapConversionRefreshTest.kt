package app.stikling.core.swap

import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*
import kotlin.time.Instant

class SwapConversionRefreshTest {
    @Test fun anUnrelatedNewerNoteDoesNotBlockTheConversionOrGetOverwritten() = runTest {
        val old = plant(1, """"nickname":"Mint","tags":["For swap"],"notes":"Old","future":[1]""")
        val fresh = plant(1, """"nickname":"Mint","tags":["For swap"],"notes":"New","future":[2],"updatedAt":"2026-01-03T10:00:00Z"""")
        val other = plant(2, """"nickname":"Fern","tags":["For swap"]""")
        val shown = swapList(old)
        val ctx = WriteContext(old.key.space, Instant.parse("2026-01-02T10:00:00Z"), TimeZone.UTC, null) { error("new id") }
        val edits = swapList(fresh).convertTagged(shown, "UpForSwap", CollectionRole.Editor, ctx)
        val saved = fresh.editToSave((edits.single() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive("UpForSwap"), saved.data.webField("spare"))
        assertEquals(fresh.data["notes"], saved.data["notes"])
        assertEquals(fresh.data["future"], saved.data["future"])
        // The same count is not enough: never substitute a different plant.
        assertFailsWith<IllegalStateException> {
            swapList(other).convertTagged(shown, "UpForSwap", CollectionRole.Editor, ctx)
        }
    }
}
