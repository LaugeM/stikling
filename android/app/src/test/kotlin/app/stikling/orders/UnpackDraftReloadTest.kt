package app.stikling.orders

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class UnpackDraftReloadTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val note = "Synthetic arrival note"
    private val saveButton = hasText("Unpack 1 item") and hasClickAction()

    private fun write(kind: String, json: String) = runBlocking {
        app.records.open().saveLocal(listOf(RawRecord.read(space, kind, json)))
    }

    private fun await(node: SemanticsMatcher) {
        ui.waitUntil(15_000) { ui.onAllNodes(node).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        await(button)
        ui.onAllNodes(button).onLast().performScrollTo().performClick()
    }

    private fun restart() {
        ui.runOnUiThread { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
    }

    private fun typeArrival() {
        write("orders", """{"id":"${id(1)}","sellerName":"Example seller","orderedOn":"2026-12-01"}""")
        write("orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Example plant"}""")
        ui.onNodeWithText("More").performClick()
        tap("Orders")
        tap("Example seller")
        tap("Unpack")
        tap("More about how it arrived")
        val field = hasSetTextAction() and hasText("Note")
        await(field)
        ui.onNode(field).performScrollTo().performTextReplacement(note)
    }

    @Test fun aRemoteOrderDeletionDoesNotDiscardTheArrivalFormOrOfferToWriteTheDeletedOrder() {
        typeArrival()
        write("orders", """{"id":"${id(1)}","updatedAt":"2026-12-03T00:00:00Z","deletedAt":"2026-12-03T00:00:00Z"}""")
        restart()
        await(hasText("The order was deleted on another device, so it can't be saved."))
        ui.onNode(hasSetTextAction() and hasText(note)).assertExists()
        ui.onNode(saveButton).assertIsNotEnabled()
    }

    @Test fun aRemoteItemChangeKeepsTheTypedNoteVisibleAndNeverCreatesASecondPlant() {
        typeArrival()
        write("orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Example plant","didNotCome":true}""")
        restart()
        await(hasText("1 item had already been changed", substring = true))
        ui.onNode(hasSetTextAction() and hasText(note)).assertExists()
        ui.onNode(saveButton).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Unpack order from Example seller")).fetchSemanticsNodes().isEmpty() }
        await(hasText("Didn't come"))
        assertTrue(runBlocking { app.records.open().list(space, "plants").isEmpty() })
    }

    @After fun close() = runBlocking { app.records.close() }
}
