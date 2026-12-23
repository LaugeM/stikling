package app.stikling.pots

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun pot(n: Int, json: String) =
        RawRecord.read(space, "pots", """{"id":"${id(n)}",$json}""")

    private fun plant(n: Int, json: String) =
        RawRecord.read(space, "plants", """{"id":"${id(n)}",$json}""")

    private fun show(vararg records: RawRecord, viewer: Boolean = false) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    if (viewer) ViewerScreen() else PotsScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    /** The list of this phone, shown to someone who may only look at it. */
    @Composable
    private fun ViewerScreen() {
        val model: PotsViewModel = viewModel(factory = PotsViewModel.Factory)
        val resources = LocalResources.current
        val text = PotsText(resources, danish = false, inches = false)
        val generatedName: (LibraryPot) -> String = { pot -> text.generatedName(pot) }
        LaunchedEffect(Unit) { model.load(CollectionView(space), "en", generatedName) }
        PotsScreen(application, model, CollectionView(space),
            ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Viewer),
            "en", text, generatedName, onBack = {})
    }

    private fun pots(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "pots") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun waitFor(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForGone(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun theTabsAndRowsAreShown() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","owned":3"""),
            pot(2, """"name":"Blue glazed","group":"Outer","topCm":"15","owned":1"""),
        )
        waitFor("Nursery")
        app.onNodeWithText("Nursery").assertExists()
        app.onNodeWithText("Outer").assertExists()
        app.onNodeWithText("On its own").assertExists()
        app.onNodeWithText("Propagation").assertExists()
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).assertExists()
    }

    @Test
    fun aViewerSeesNoButtons() {
        show(pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","owned":3"""), viewer = true)
        waitFor("13 cm")
        app.onNodeWithText("+ Add a nursery pot").assertDoesNotExist()
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("13 cm")
        app.onNodeWithText("Add to shopping list").assertDoesNotExist()
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Delete").assertDoesNotExist()
    }

    @Test
    fun savingANewPotAddsItToTheList() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        app.onAllNodes(hasSetTextAction())[0].performTextInput("Clear pot")
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        // The form closes when the save completes
        waitForGone("Add a pot")
        val saved = pots().single()
        assertEquals("Clear pot", saved.text("name"))
    }

    @Test
    fun theFormShowsErrorsAtTheBox() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("Propagation").performClick()
        waitFor("+ Add a container")
        app.onNodeWithText("+ Add a container").performClick()
        waitFor("Add a container")
        app.onNodeWithText("Add container").performScrollTo().performClick()
        waitFor("Give the container a name")
    }

    @Test
    fun deleteAsksAndSaysHowManyPlantsUseIt() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","owned":3"""),
            plant(11, """"innerPotId":"${id(1)}","status":"Active""""),
            plant(12, """"innerPotId":"${id(1)}","status":"Active""""),
        )
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Delete")
        app.onNodeWithText("Delete").performClick()
        waitFor("2 plants are using this pot")
    }
}
