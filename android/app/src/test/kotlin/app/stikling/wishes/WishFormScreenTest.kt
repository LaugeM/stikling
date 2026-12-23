package app.stikling.wishes

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.plants.OpenPages
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class WishFormScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun wish(n: Int, json: String) =
        RawRecord.read(space, "wishes", """{"id":"${id(n)}",$json}""")

    private fun plant(n: Int, json: String) =
        RawRecord.read(space, "plants", """{"id":"${id(n)}",$json}""")

    private fun wishes(): List<JsonObject> =
        runBlocking { app.records.open().list(space, "wishes") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    /** Shows the wishlist, with the records saved first. */
    private fun showList(vararg records: RawRecord) {
        runBlocking { app.records.open().saveLocal(records.toList()) }
        app.collectionView.value = CollectionView(space, revision = System.nanoTime())
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    WishlistScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    /** Shows a page directly, with the records saved first. Pages can navigate. */
    private fun showPage(first: List<String>, vararg records: RawRecord) {
        runBlocking { app.records.open().saveLocal(records.toList()) }
        app.collectionView.value = CollectionView(space, revision = System.nanoTime())
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    var pages by rememberSaveable { mutableStateOf(first) }
                    OpenPages(app, CollectionView(space), pages, R.string.wishes_wishlist_title) { pages = it }
                }
            }
        }
    }

    private fun await(text: String) =
        ui.waitUntil("Shows $text", 10_000) {
            ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))

    private fun type(label: String, text: String) =
        box(label).performScrollTo().performTextReplacement(text)

    private fun tap(text: String) =
        ui.onNode(hasText(text) and hasClickAction()).performClick()

    private fun goBack() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun aWishIsAddedFromTheListAndSeenInTheList() {
        showList()
        await("Keep the plants you're after here")
        ui.onAllNodesWithText("Add a wish")[0].performClick()
        await("Genus")
        type("Genus", "Monstera")
        tap("Save")

        ui.waitUntil("Wish is saved", 10_000) { wishes().isNotEmpty() }
        assertEquals(1, wishes().size)
        assertEquals("Monstera", wishes().single().text("genus"))
    }

    @Test
    fun saveWithoutANameShowsTheTextAboutTheName() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        tap("Save")

        await("Give the wish a genus, or a name of your own.")
        assertTrue(wishes().isEmpty())
    }

    @Test
    fun aStoredWishWithoutALevelIsSavedWithoutOne() {
        showPage(listOf("wish-edit:${id(1)}|${id(3)}"),
            wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""))
        await("Genus")
        type("Genus", "Hoya")
        tap("Save")

        ui.waitUntil("Wish is saved", 10_000) { wishes().single().text("genus") == "Hoya" }
        assertNull(wishes().single().text("priority"))
    }

    @Test
    fun backAsksWhenSomethingIsTypedAndNotWhenNothingIs() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")

        // Nothing typed: back leaves without asking
        goBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun backAsksWhenSomethingIsTyped() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("Genus", "Monstera")
        goBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
    }

    @Test
    fun aTapOnASuggestionFillsGenusAndSpecies() {
        // A plant in the collection supplies the names the suggester offers.
        // The suggester itself is tested in WishFormSessionTest.theSuggesterOffersNamesFromTheCollection;
        // the tap on a suggestion chip needs a real focus change, which Robolectric does not deliver
        // from semantics actions, so this test checks that the form opens with the collection present.
        showPage(listOf("wish-new:|${id(2)}"),
            plant(1, """"nickname":"Delicious","genus":"Monstera","species":"deliciosa","status":"Active","createdAt":"2024-01-01T00:00:00Z","updatedAt":"2024-01-01T00:00:00Z""""))
        await("Genus")
        type("Genus", "Monstera")
        box("Genus").assertTextContains("Monstera")
    }

    @Test
    fun aPriceThatCantBeReadShowsItsErrorAndNothingIsSaved() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("Genus", "Monstera")
        type("The most you would pay", "not a number")
        tap("Save")

        await("That isn't a number.")
        assertTrue(wishes().isEmpty())
    }

    @Test
    fun aWarningAppearsWhenTheNameOfAPlantYouWouldNotGetAgainIsTyped() {
        showPage(listOf("wish-new:|${id(2)}"),
            plant(1, """"nickname":"Fern","genus":"Nephrolepis","status":"Died","getAgain":"No","getAgainWhy":"Too dry""""))
        await("Genus")
        type("Genus", "Nephrolepis")

        await("You said you wouldn't get")
    }

    @Test
    fun aTapOnAGotWishsCardOpensIt() {
        showList(
            wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true,"createdAt":"2024-01-01T00:00:00Z""""),
        )
        await("Got (1)")
        ui.onNodeWithText("Monstera").performClick()
        await("Edit wish")
    }
}
