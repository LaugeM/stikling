package app.stikling.wishes

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.reachItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WishAcquisitionScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val wish = "ad000000-0000-4000-8000-000000000001"
    private val name = "Invented paperleaf"
    @After fun close() = runBlocking { app.records.close() }
    private fun word(key: Int) = app.getString(key)

    private fun choose(target: Int) {
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); app.sync.state.value.active?.space == space }
        runBlocking { app.records.open().saveLocal(listOf(RawRecord.read(space, "wishes", """{"id":"$wish","name":"$name"}"""))) }
        ui.onNodeWithText(word(R.string.more)).performClick()
        ui.onNodeWithText(word(R.string.wishes_wishlist_title)).performScrollTo().performClick()
        ui.reachItem("open:$wish", 20_000)
        ui.onNodeWithContentDescription(app.getString(R.string.wishes_wishlist_got_it_label, name)).performClick()
        val option = ui.onNodeWithText(word(target))
        option.performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(word(target), useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        option.performClick()
        ui.awaitNode(hasText(name) and hasSetTextAction())
        // Opening the form or restoring it is not acceptance of the wish.
        assertNull(record().data.webField("gotOn"))
    }

    /** The portrait Save is fixed below, not inside, the scrolling form. */
    private fun submit(label: Int) =
        ui.onNode(hasText(word(label)) and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()

    private fun record() = runBlocking { app.records.open().list(space, "wishes").single() }

    @Test fun anOrdinaryCuttingDoesNotTakeAReplacementWishFromASync() = ordinaryCutting(true)

    @Test fun anOrdinaryCuttingDoesNotTakeAWishThatArrivesAfterTheFormWasShown() = ordinaryCutting(false)

    private fun ordinaryCutting(withFirst: Boolean) {
        val genus = "Inventagon"
        val another = "ad000000-0000-4000-8000-000000000002"
        val photo = RawRecord.read(space, "photos", """{"id":"ad000000-0000-4000-8000-000000000003",
            "subjectType":"Wish","subjectId":"$another","takenAt":"2026-01-01T00:00:00Z"}""")
        val first = RawRecord.read(space, "wishes", """{"id":"$wish","genus":"$genus"}""")
        val other = RawRecord.read(space, "wishes", """{"id":"$another","genus":"$genus"}""")
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); app.sync.state.value.active?.space == space }
        if (withFirst) runBlocking { app.records.open().saveLocal(listOf(first)) }
        ui.onNode(hasText("Propagate") and hasClickAction()).performClick()
        val start = hasText("Start a propagation") and hasClickAction()
        ui.awaitNode(start)
        ui.onNode(start).performScrollTo().performClick()
        val field = hasText("Genus") and hasSetTextAction()
        ui.awaitNode(field)
        ui.onNode(field).performScrollTo().performTextReplacement(genus)
        val tick = hasText(word(R.string.batch_form_wish_got))
        if (withFirst) ui.awaitNode(tick) else ui.onNode(tick).assertDoesNotExist()
        // Change only the store, not the displayed snapshot, just as a pull can win the write lock.
        runBlocking { app.records.open().saveLocal(buildList {
            if (withFirst) add(RawRecord.read(space, "wishes", """{"id":"$wish","genus":"$genus","deletedAt":"2026-03-01T00:00:00Z"}"""))
            add(other); add(photo)
        }) }
        submit(R.string.batch_form_add)
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            runBlocking { app.records.open().list(space, "propagations").size == 1 } }
        runBlocking {
            assertEquals(other.data, app.records.open().find(other.key)!!.data)
            assertEquals(photo.data, app.records.open().find(photo.key)!!.data)
        }
    }

    @Test fun aCuttingOpenedFromAWishAsksBeforeCreatingAnotherRecordAndKeepsWhatWasTyped() {
        choose(R.string.wishes_wishlist_a_cutting)
        val typed = "Synthetic cutting, keep this name"
        ui.onNode(hasText(name) and hasSetTextAction()).performScrollTo().performTextReplacement(typed)
        val winner = "ad000000-0000-4000-8000-000000000022"
        val fulfilled = RawRecord.read(space, "wishes", """{"id":"$wish","name":"$name","gotOn":"2026-03-01","plantId":"$winner"}""")
        runBlocking {
            app.records.open().saveLocal(listOf(fulfilled, RawRecord.read(space, "plants", """{"id":"$winner","nickname":"First device"}""")))
        }
        // A refresh can remove the checkbox, but must not remove the intent saved with the restored draft.
        ui.activityRule.scenario.recreate()
        ui.awaitNode(hasText(typed) and hasSetTextAction())
        submit(R.string.batch_form_add)
        val question = hasText(word(R.string.wish_acquisition_question))
        ui.awaitNode(question)
        assertTrue(runBlocking { app.records.open().list(space, "propagations").isEmpty() })
        assertEquals(fulfilled, record())
        ui.onNodeWithText(word(R.string.plant_form_leave_no)).performClick()
        ui.onNode(hasText(typed) and hasSetTextAction()).assertExists()
        submit(R.string.batch_form_add)
        ui.awaitNode(question)
        submit(R.string.wish_acquisition_independent)
        ui.waitUntil(20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            runBlocking { app.records.open().list(space, "propagations").any { it.data.webField("nickname") == JsonPrimitive(typed) } }
        }
        assertEquals(1, runBlocking { app.records.open().list(space, "propagations").size })
        assertEquals(fulfilled, record())
    }

    @Test fun anUnwritableWishExplainsTheFailureAndRetrySavesOneCutting() {
        choose(R.string.wishes_wishlist_a_cutting)
        val original = record()
        val damaged = RawRecord.read(space, "wishes", """{"id":"$wish","name":"$name","createdAt":"not a date"}""")
        runBlocking { app.records.open().saveLocal(listOf(damaged)) }
        submit(R.string.batch_form_add)
        ui.awaitNode(hasText(word(R.string.wish_acquisition_failed)))
        assertEquals(damaged, record())
        assertTrue(runBlocking { app.records.open().list(space, "propagations").isEmpty() })
        ui.onNode(hasText(name) and hasSetTextAction()).assertExists()
        runBlocking { app.records.open().saveLocal(listOf(original)) }
        submit(R.string.batch_form_add)
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); record().data.webField("propagationId") is JsonPrimitive }
        val only = runBlocking { app.records.open().list(space, "propagations").single() }
        assertEquals(JsonPrimitive(only.key.id), record().data.webField("propagationId"))
    }

    @Test fun moreWishlistCanTurnTheChosenWishIntoOnePlant() {
        choose(R.string.wishes_wishlist_a_plant)
        submit(R.string.plant_form_add)
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); record().data.webField("plantId") is JsonPrimitive }
        val made = runBlocking { app.records.open().list(space, "plants") }
        val linked = record().data.webField("plantId")!!.jsonPrimitive.content
        assertEquals(1, made.count { it.key.id == linked && it.data.webField("nickname") == JsonPrimitive(name) })
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2f)
    fun moreWishlistCanOpenACuttingButTurningOffTheTickKeepsTheWish() {
        choose(R.string.wishes_wishlist_a_cutting)
        ui.onNodeWithText(word(R.string.batch_form_wish_got)).performScrollTo().performClick()
        submit(R.string.batch_form_add)
        ui.waitUntil(20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            runBlocking { app.records.open().list(space, "propagations").any { it.data.webField("nickname") == JsonPrimitive(name) } }
        }
        assertNull(record().data.webField("gotOn"))
    }
}
