package app.stikling.propagations

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApp
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.reachItem
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayUi
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class RestoredReturnPathsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val input get() = ui.onNode(hasSetTextAction())

    @After fun closeStore() = runBlocking { app.records.close() }

    // Some ids intentionally occur in both collections; clearing a missing id would not prove isolation.
    private fun cutting(n: Int, name: String, stage: String, note: String, space: RecordSpace = MainSpaces.collection) =
        RawRecord.read(space, "propagations", """{"id":"${id(n)}","nickname":"$name","stage":"$stage","startedOn":"2026-03-01","notes":"$note"}""")

    private fun seed(vararg rows: RawRecord) {
        started()
        runBlocking { app.records.open().saveLocal(rows.toList()) }
    }

    /** The activity starts the collection in the background. Neither the stored rows nor a drawn page can race it. */
    private fun started() = ui.waitUntil(20_000) {
        app.sync.state.value.run { localLoaded && active != null }
    }

    private fun start(active: () -> ActiveRecords = { ActiveRecords() }): Restart {
        started()
        val application = app
        return Restart(ui).also { restart ->
            restart.show {
                val owner = active()
                StiklingApp(application.account, TodayUi.Loading, SyncStatus(localLoaded = true, active = owner),
                    {}, CollectionView(owner.space), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                    systemColoursAvailable = false, onSystemColoursChanged = {})
            }
        }
    }

    private fun back() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun inputIs(value: String) {
        assertEquals(value, input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    private fun listControl(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        return ui.onNode(matcher)
    }

    private fun openSearchHit(query: String, name: String, note: String) {
        ui.onNodeWithContentDescription("Search").performClick()
        ui.awaitNode(hasText("Search everything"))
        input.performTextReplacement(query)
        ui.awaitNode(hasText(name) and hasClickAction())
        ui.onNodeWithText(name).performClick()
        ui.awaitNode(hasText(note))
        ui.onNodeWithText("Back to search").assertIsDisplayed()
    }

    @Test fun afterProcessDeathBackRetracesTheSearchHitAndTheFilteredCutting() {
        seed(cutting(1, "Spearmint batch", "Done", "Kept on the shaded shelf"),
            cutting(2, "Spearmint in water", "Rooting", "Freshly cut"),
            cutting(3, "Finished sage", "Done", "Rooted in spring"),
            cutting(4, "Amber beacon", "Rooting", "Marked with a blue stick"))
        val restart = start()
        ui.onNodeWithText("Propagate").performClick()
        ui.reachItem(id(2), 10_000)
        val finished = hasText("Finished") and hasClickAction()
        listControl(finished).performClick()
        listControl(hasSetTextAction()).performTextReplacement("spear")
        ui.reachItem(id(1), 10_000)
        ui.onNodeWithText("Spearmint batch").performClick()
        ui.awaitNode(hasText("Kept on the shaded shelf"))
        openSearchHit("beacon", "Amber beacon", "Marked with a blue stick")

        // Drops every ViewModel, not just the composition, while both source pages are covered.
        restart.now()
        ui.awaitNode(hasText("Marked with a blue stick"))
        back()
        ui.awaitNode(hasText("PROPAGATIONS · 1"))
        inputIs("beacon")
        ui.onNodeWithText("Amber beacon").assertIsDisplayed()
        back()
        ui.awaitNode(hasText("Kept on the shaded shelf"))
        back()
        ui.reachItem(id(1), 10_000)
        ui.onNodeWithText("Spearmint batch").assertIsDisplayed()
        // Check the list's keys, not just absence from the current viewport.
        val index = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        assertTrue("Wrong stage", index(id(2)) < 0)
        assertTrue("Wrong name", index(id(3)) < 0)
        listControl(finished).assertIsSelected()
        listControl(hasSetTextAction())
        inputIs("spear")
    }

    @Test fun restoringInAnotherCollectionDropsTheOpenHitFilterAndPickedLabelEvenForTheSameIds() {
        // Two collections of the same synthetic person, without signing in or changing any real account.
        val first = ActiveRecords(personId = "test-gardener", collectionId = "east")
        val second = first.copy(collectionId = "west")
        val owner = mutableStateOf(first)
        seed(cutting(1, "East mint", "Done", "In the east tray", first.space),
            cutting(2, "Amber beacon", "Rooting", "Behind the blue stick", first.space))
        seed(cutting(1, "West basil", "Rooting", "In the west tray", second.space),
            cutting(2, "West thyme", "Rooting", "Behind the yellow stick", second.space))
        val restart = start { owner.value }
        ui.onNodeWithText("Propagate").performClick()
        ui.reachItem(id(2), 10_000)
        listControl(hasText("Finished") and hasClickAction()).performClick()
        listControl(hasSetTextAction()).performTextReplacement("mint")
        ui.reachItem(id(1), 10_000)
        listControl(hasText("Select") and hasClickAction()).performClick()
        ui.reachItem(id(1), 10_000)
        ui.onNodeWithText("East mint").performClick()
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        openSearchHit("beacon", "Amber beacon", "Behind the blue stick")

        restart.stop()
        ui.runOnIdle { owner.value = second }
        restart.start()
        ui.awaitNode(hasText("Search everything"))
        inputIs("") // The search term can be a recent search for this person, but must not be in the field.
        ui.onNodeWithText("Back to search").assertDoesNotExist()
        ui.onNodeWithText("Behind the yellow stick").assertDoesNotExist()
        input.performTextReplacement("thyme")
        ui.awaitNode(hasText("West thyme") and hasClickAction())
        back()
        ui.reachItem(id(1), 10_000)
        ui.onNodeWithText("West basil").assertIsDisplayed()
        listControl(hasText("In progress") and hasClickAction()).assertIsSelected()
        listControl(hasSetTextAction())
        inputIs("")
        listControl(hasText("Select") and hasClickAction()).performClick()
        ui.onNodeWithText("0 selected").assertIsDisplayed()
        ui.reachItem(id(1), 10_000)
        ui.onNode(hasText("West basil") and isToggleable()).assertIsOff()
    }
}
