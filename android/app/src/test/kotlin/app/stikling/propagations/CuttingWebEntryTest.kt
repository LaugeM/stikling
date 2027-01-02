package app.stikling.propagations

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.core.storage.MainSpaces
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.reachItem
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Goes from the real Today navigation into the stored, completely fictional collection. No network or login. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CuttingWebEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val parent = "fa240000-0000-4000-8000-000000000001"
    private val child = "fa240000-0000-4000-8000-000000000002"
    private val original = RawRecord.read(MainSpaces.collection, "propagations", """{"id":"$child","nickname":"Mint",
        "startedOn":"2026-02-02","firstRootOn":"2026-02-05","splitFromId":"$parent","traits":["Stripe"],"future":{"exact":1.00}}""")
    @After fun close() = runBlocking { app.records.close() }

    private fun open() {
        runBlocking { app.records.open().saveLocal(listOf(original, RawRecord.read(MainSpaces.collection,
            "propagations", """{"id":"$parent","nickname":"Fern","startedOn":"2026-02-01"}"""))) }
        ui.onNodeWithText(app.getString(R.string.propagate)).performClick()
        ui.reachItem(child, 15_000)
    }
    private fun listControl(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        // The list is filtered in the background, so what is looked for can come a moment after typing.
        ui.waitUntil("The list has ${matcher.description}", 15_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher) }.isSuccess
        }
        return ui.onNode(matcher).performScrollTo()
    }
    private fun command(id: Int) = hasText(app.getString(id)) and hasClickAction()

    @Test fun narrowingAfterPickingDoesNotPrintHiddenLabels() {
        open()
        listControl(command(R.string.label_selection_select)).performClick()
        ui.onNode(command(R.string.label_selection_select_all)).performClick()
        listControl(hasSetTextAction()).performTextReplacement("Mint")
        listControl(hasText(app.getString(R.string.cutting_list_shown_of, 1, 2))).assertIsDisplayed()
        ui.onNode(command(R.string.labels_title)).performClick()
        ui.awaitNode(hasText("Leave out Mint"))
        ui.onNodeWithText("Leave out Fern").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        ui.awaitNode(command(R.string.label_selection_done))
        listControl(hasSetTextAction()).performTextReplacement("Nobody")
        listControl(hasText(app.getString(R.string.cutting_list_shown_of, 0, 2))).assertIsDisplayed()
        ui.onNode(command(R.string.labels_title)).assertIsNotEnabled()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2.0f)
    fun recordedRootLinksToItsOwnEditFieldAndSourceReturnsToTheSameProfile() {
        open()
        ui.onNodeWithText("Mint").performClick()
        ui.reachItem("profile-links", 15_000)
        ui.onNodeWithText(app.getString(R.string.cutting_split_from, "Fern")).performScrollTo().performClick()
        ui.reachItem("about-toggle", 15_000)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.reachItem("milestones", 15_000)
        val root = hasText(app.getString(R.string.prop_first_root), substring = true) and hasClickAction()
        listControl(root).performClick()
        // A profile link also contains "First root": prove it opened the form and its real editor
        // for this field, not merely that the link remains in the old semantics tree.
        ui.awaitNode(hasText(app.getString(R.string.batch_form_edit)))
        val field = hasText(app.getString(R.string.prop_first_root)) and hasClickAction()
        ui.awaitNode(field) // the title is there before the record is read
        ui.onNode(field).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        val useDay = hasText(app.getString(R.string.plant_page_pick_date)) and hasClickAction()
        ui.awaitNode(useDay)
        ui.onNode(useDay).assertIsDisplayed().assertIsEnabled()
        ui.onNode(hasText(app.getString(R.string.plant_page_cancel)) and hasClickAction()).performClick()
        assertEquals(original, runBlocking { app.records.open().find(original.key) })
    }
}
