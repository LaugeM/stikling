package app.stikling.rooms

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.awaitNode
import app.stikling.awaitUiSignal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomListDrawingArrivalTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val space = RecordSpace(RecordOwner.Collection, "room-drawing-test")
    private val revision = mutableLongStateOf(0)
    private val room = hasText("Reading room") and hasClickAction()
    private val drawing get() = hasContentDescription(ui.activity.getString(R.string.map_home_row_detail))

    private fun show(beforeMapRead: suspend () -> Unit) {
        val records = MemoryRecordStore()
        runBlocking {
            records.saveLocal(listOf("Reading room", "West room").mapIndexed { i, name ->
                RawRecord.read(space, "places",
                    """{"id":"00000000-0000-4000-8000-00000000000${i + 1}","name":"$name","createdAt":"2026-03-01T12:00:00Z"}""")
            })
        }
        val store = object : RecordStore by records {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                // Only the map reads pots; the real room list and detail can load normally.
                if (kind == "pots") beforeMapRead()
                return records.list(space, kind)
            }
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    RoomsScreen(CollectionView(space, revision.longValue), openStore = { store }, language = "en",
                        onBack = {}, openPage = {})
                }
            }
        }
    }

    private fun roomPosition(): Offset {
        ui.awaitNode(room)
        return ui.onNode(room).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
    }

    private fun tapOriginalPositionAndCheckBack(position: Offset) {
        // Tap the coordinate the person aimed for, not the new centre of a looked-up node.
        val root = ui.onRoot()
        val point = position - root.fetchSemanticsNode().boundsInRoot.topLeft
        root.performTouchInput { click(point) }
        ui.awaitNode(hasContentDescription("More about Reading room"))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.awaitNode(room)
        ui.onNode(hasText("West room") and hasClickAction()).assertExists()
    }

    @Test fun completingTheFirstMapReadDoesNotMoveTheRoomAboutToBeTapped() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        show { entered.complete(Unit); release.await() }
        ui.awaitUiSignal("Map read is held", 5_000) { entered.isCompleted }
        val aimedAt = roomPosition()
        ui.onNode(drawing).assertDoesNotExist()
        release.complete(Unit)
        ui.awaitNode(drawing)
        val after = roomPosition()
        tapOriginalPositionAndCheckBack(aimedAt)
        assertEquals(aimedAt, after)
    }

    @Test fun aFailedMapRereadAfterSyncDoesNotMoveOrDisableTheRoomRows() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        show {
            if (reads.incrementAndGet() == 2) {
                entered.complete(Unit)
                release.await()
                error("Synthetic map read failed")
            }
        }
        ui.awaitNode(drawing)
        val aimedAt = roomPosition()
        ui.runOnIdle { revision.longValue++ }
        ui.awaitUiSignal("Map reread is held", 5_000) { entered.isCompleted }
        assertEquals(aimedAt, roomPosition())
        release.complete(Unit)
        ui.awaitNode(hasText(ui.activity.getString(R.string.rooms_try_again)) and hasClickAction())
        val after = roomPosition()
        tapOriginalPositionAndCheckBack(aimedAt)
        assertEquals(aimedAt, after)
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rGB-w240dp-h1500dp", fontScale = 2f)
    fun hugeTextKeepsTheWholeRetryButtonAndTheRoomRowStill() {
        // The tall test window lets us inspect the row and the error panel at once, without moving the list.
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        show {
            if (reads.incrementAndGet() == 1) {
                entered.complete(Unit)
                release.await()
                error("Synthetic map read failed")
            }
        }
        val retry = hasText(ui.activity.getString(R.string.rooms_try_again)) and hasClickAction()
        ui.awaitUiSignal("First map read is held", 5_000) { entered.isCompleted }
        val aimedAt = roomPosition()
        ui.onNode(retry).assertDoesNotExist()
        release.complete(Unit)
        ui.awaitNode(retry)
        assertEquals(aimedAt, roomPosition())

        val message = ui.onNodeWithText(ui.activity.getString(R.string.rooms_failed), useUnmergedTree = true)
        val lines = mutableListOf<TextLayoutResult>()
        message.assertIsDisplayed().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
            .action!!.invoke(lines)
        assertTrue(!lines.single().didOverflowHeight)
        assertTrue((0 until lines.single().lineCount).none { lines.single().isLineEllipsized(it) })

        val button = ui.onNode(retry).assertIsEnabled().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val bounds = button.getUnclippedBoundsInRoot()
        val window = ui.onRoot().getUnclippedBoundsInRoot()
        assertTrue(bounds.top >= window.top && bounds.bottom <= window.bottom)
        assertTrue(bounds.left >= window.left && bounds.right <= window.right)
        // Physically touch retry once; disabled or clipped measurement content cannot pass this.
        button.performTouchInput { click(center) }
        ui.awaitNode(drawing)
        assertEquals(2, reads.get())
        ui.onNode(retry).assertDoesNotExist()
        assertEquals(aimedAt, roomPosition())
        tapOriginalPositionAndCheckBack(aimedAt)
    }
}
