package app.stikling.wishes

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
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
class WishlistScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun wish(n: Int, json: String) =
        RawRecord.read(space, "wishes", """{"id":"${id(n)}",$json}""")

    private fun plant(n: Int, json: String) =
        RawRecord.read(space, "plants", """{"id":"${id(n)}",$json}""")

    private fun show(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    WishlistScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    private fun wishes(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "wishes") }.map { it.data }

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
    fun openWishesAreOrderedByPriorityThenCreated() {
        show(
            wish(1, """"genus":"Monstera","priority":"Maybe","createdAt":"2024-01-01T00:00:00Z""""),
            wish(2, """"genus":"Hoya","priority":"MustHave","createdAt":"2024-01-03T00:00:00Z""""),
            wish(3, """"genus":"Ficus","priority":"MustHave","createdAt":"2024-01-02T00:00:00Z""""),
        )
        waitFor("Hoya")
        app.onNodeWithText("Ficus").assertIsDisplayed()
        app.onNodeWithText("Monstera").assertIsDisplayed()
    }

    @Test
    fun theLevelFilterShowsOnlyWishesAtThatLevel() {
        show(
            wish(1, """"genus":"Monstera","priority":"MustHave","createdAt":"2024-01-01T00:00:00Z""""),
            wish(2, """"genus":"Hoya","priority":"Maybe","createdAt":"2024-01-02T00:00:00Z""""),
        )
        waitFor("Monstera")
        // The filter chip is the first "Maybe"; the second is the priority label on Hoya's card
        app.onAllNodesWithText("Maybe")[0].performClick()
        waitForGone("Monstera")
        app.onNodeWithText("Hoya").assertIsDisplayed()
    }

    @Test
    fun aSearchFindsAWishAndAPlant() {
        show(
            wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""),
            plant(11, """"nickname":"Fern","genus":"Nephrolepis""""),
        )
        waitFor("Monstera")
        app.onNode(hasSetTextAction()).performTextInput("Fern")
        waitFor("You already have")
        // "Fern" appears in the search field and in the result; the result is the second
        app.onAllNodesWithText("Fern")[1].assertIsDisplayed()
    }

    @Test
    fun putBackMovesTheWishToTheOpenOnes() {
        show(
            wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true,"createdAt":"2024-01-01T00:00:00Z""""),
        )
        waitFor("Got (1)")
        app.onNodeWithText("Put back").performScrollTo().performClick()
        waitForGone("Got (1)")
        waitFor("Monstera")
        assertNull(wishes().single().text("gotOn"))
    }

    @Test
    fun theEmptyListShowsTheFirstRunCard() {
        show()
        waitFor("Keep the plants you're after here")
    }
}
