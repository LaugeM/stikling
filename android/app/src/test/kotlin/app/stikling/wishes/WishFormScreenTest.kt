package app.stikling.wishes

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.photos.PhotoInbox
import app.stikling.photos.PhotoRound
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.plants.OpenPages
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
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
import org.robolectric.Shadows.shadowOf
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
                    // As the app does it, so the list is read again after a save
                    val view by app.collectionView.collectAsState()
                    WishlistScreen(view, onBack = {})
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
                    var pages by rememberSaveable(first) { mutableStateOf(first) }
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
    private fun awaitDescription(text: String) = ui.waitUntil("Shows $text", 10_000) {
        ui.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tapDescription(text: String) {
        awaitDescription(text)
        ui.onNodeWithContentDescription(text).performScrollTo().performClick()
    }

    @Test
    fun aWishIsAddedFromTheListAndSeenInTheList() {
        showList()
        await("Keep the plants you're after here")
        ui.onAllNodesWithText("Add a wish")[0].performClick()
        await("Genus")
        type("Genus", "Monstera")
        tap("Save")

        await("Share as text")
        ui.onNode(hasText("Monstera") and hasClickAction()).assertIsDisplayed()
        ui.onNode(hasSetTextAction() and hasText("Genus")).assertDoesNotExist()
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

        // Nothing typed: back leaves without asking, and the form closes
        goBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        box("Genus").assertDoesNotExist()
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
    fun theTabThatIsShownAsksBeforeItClosesAWishThatIsTyped() {
        await("More")
        tap("More")
        await("Wishlist")
        ui.onNode(hasText("Wishlist") and hasClickAction()).performScrollTo().performClick()
        await("Keep the plants you're after here")
        ui.onAllNodesWithText("Add a wish")[0].performClick()
        await("Genus")
        type("Genus", "Monstera")

        tap("More")
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        box("Genus").assertTextContains("Monstera")

        tap("More")
        ui.onNodeWithText("Leave").performClick()
        await("Wishlist")
        box("Genus").assertDoesNotExist()
        assertTrue(wishes().isEmpty())
    }

    @Test
    fun aTapOnASuggestionFillsGenusAndSpecies() {
        showPage(listOf("wish-new:|${id(2)}"),
            plant(1, """"nickname":"Delicious","genus":"Monstera","species":"deliciosa","status":"Active","createdAt":"2024-01-01T00:00:00Z","updatedAt":"2024-01-01T00:00:00Z""""))
        await("Genus")
        type("Genus", "Monst")
        tapSuggestion("Monstera")
        box("Genus").assertTextContains("Monstera")
        // The next box has the focus now, with the species of the plant in the collection first
        tapSuggestion("deliciosa")
        box("Species").assertTextContains("deliciosa")
    }

    @Test
    fun theSpeciesBoxIsHiddenForSpAndALostNameAndWhatWasTypedComesBack() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("Genus", "Monstera")
        type("Species", "deliciosa")
        tap("Not sure of the name?")
        ui.onNodeWithContentDescription("How sure: Sure").performClick()
        ui.onNodeWithText("sp. (species not known)").performClick()
        box("Species").assertDoesNotExist()
        box("Genus").assertTextContains("Monstera")

        ui.onNodeWithContentDescription("How sure: sp. (species not known)").performClick()
        ui.onNodeWithText("Name lost").performClick()
        box("Species").assertDoesNotExist()

        ui.onNodeWithContentDescription("How sure: Name lost").performClick()
        ui.onNodeWithText("cf. (looks like this species)").performClick()
        box("Species").assertTextContains("deliciosa")
    }

    @Test
    fun theEverydayNameIsShownUnderTheNameBoxes() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("Genus", "Monstera")
        type("Species", "deliciosa")
        await("Everyday name: Swiss cheese plant")
    }

    @Test
    fun aSearchResultFillsAllThreeNameBoxesInTheWishForm() {
        showPage(listOf("wish-new:|${id(2)}"),
            plant(1, """"genus":"Testus","species":"hidden","cultivar":"Chosen""""))
        await("Genus")
        type("Your own name for it", "Keep me")
        type("What plant is it?", "testus")
        tapDescription("Testus hidden 'Chosen'")

        box("Genus").assertTextContains("Testus")
        box("Species").assertTextContains("hidden")
        box("Cultivar / variety").assertTextContains("Chosen")
        box("Your own name for it").assertTextContains("Keep me")
        assertEquals("", box("What plant is it?").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun theSearchResultsAreThereAgainAfterThePhoneIsTurned() {
        await("More")
        tap("More")
        await("Wishlist")
        ui.onNode(hasText("Wishlist") and hasClickAction()).performScrollTo().performClick()
        await("Keep the plants you're after here")
        ui.onAllNodesWithText("Add a wish")[0].performClick()
        await("Genus")
        type("What plant is it?", "snake plant")
        val description = "Snake plant, Dracaena trifasciata"
        awaitDescription(description)

        ui.activityRule.scenario.recreate()

        awaitDescription(description)
        box("What plant is it?").assertTextContains("snake plant")
    }

    @Test
    fun aSearchPickFillsHiddenSpeciesAndLeavesTheQualifierAndOtherText() {
        showPage(listOf("wish-new:|${id(2)}"),
            plant(1, """"genus":"Testus","species":"hidden","cultivar":"Chosen""""))
        await("Genus")
        type("Your own name for it", "Keep me")
        tap("Not sure of the name?")
        ui.onNodeWithContentDescription("How sure: Sure").performClick()
        ui.onNodeWithText("sp. (species not known)").performClick()
        box("Species").assertDoesNotExist()

        type("What plant is it?", "testus")
        tapDescription("Testus hidden 'Chosen'")

        box("Genus").assertTextContains("Testus")
        box("Species").assertDoesNotExist()
        box("Cultivar / variety").assertTextContains("Chosen")
        box("Your own name for it").assertTextContains("Keep me")
        ui.onNodeWithContentDescription("How sure: sp. (species not known)").assertExists()

        ui.onNodeWithContentDescription("How sure: sp. (species not known)").performClick()
        ui.onNodeWithText("cf. (looks like this species)").performClick()
        box("Species").assertTextContains("hidden")
    }

    @Test
    fun anOldNameInTheWishFormFillsTheCurrentName() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("What plant is it?", "Scindapsus aureus")
        tapDescription("Scindapsus aureus, now Epipremnum aureum")

        box("Genus").assertTextContains("Epipremnum")
        box("Species").assertTextContains("aureum")
    }

    @Test
    fun aSearchAloneDoesNotAskBeforeLeavingTheWishForm() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("What plant is it?", "snake")
        goBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun aPriceThatCantBeReadShowsItsErrorAndNothingIsSaved() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("Genus", "Monstera")
        type("The most you would pay", "not a number")
        tap("Save")

        awaitNotice().assertTextContains("That isn't a number.")
        assertTrue(wishes().isEmpty())
    }

    @Test
    fun aGroupedPriceKeepsTheOldValueAndTheDraftUntilTheUserCorrectsIt() {
        showPage(listOf("wish-edit:${id(1)}|${id(3)}"),
            wish(1, """"genus":"Monstera","mostToPay":7.5,"createdAt":"2024-01-01T00:00:00Z""""))
        await("Genus")
        type("The most you would pay", "1,500")
        tap("Save")
        awaitNotice().assertTextContains("Write the number without a comma or point for thousands.")
        assertEquals("7.5", wishes().single().text("mostToPay"))
        box("The most you would pay").assertTextContains("1,500")

        type("The most you would pay", "1,5001")
        tap("Save")
        ui.waitUntil("Stores the exact price", 10_000) { wishes().single().text("mostToPay") == "1.5001" }
    }

    @Test
    fun aWrongPriceIsListedOnTopOnlyAfterATryAndTogetherWithAMissingName() {
        showPage(listOf("wish-new:|${id(2)}"))
        await("Genus")
        type("The most you would pay", "a lot")
        ui.onNodeWithText("Look at these before you save", substring = true).assertDoesNotExist()
        tap("Save")

        awaitNotice().assertTextContains("Give the wish a genus, or a name of your own.").assertTextContains("That isn't a number.")
    }

    /** What has to be put right, on top of the form, when the focus has come to it. */
    private fun awaitNotice(): SemanticsNodeInteraction {
        val notice = hasText("Look at these before you save") and isFocused()
        ui.waitUntil("The notice has the focus", 10_000) { ui.onAllNodes(notice).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(notice)
    }

    private fun tapSuggestion(name: String) {
        val chip = hasText(name) and hasClickAction() and !hasSetTextAction()
        ui.waitUntil("Suggests $name", 10_000) { ui.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(chip).performScrollTo().performClick()
    }

    private val monstera get() = wish(1, """"genus":"Monstera","notes":"Old note","createdAt":"2024-01-01T00:00:00Z"""")

    private fun photo(name: String): Uri = Uri.parse("content://gallery.test/$name").also {
        shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
    }

    private fun choosePhoto(photo: Uri) {
        ui.onNodeWithText("Add a photo").performScrollTo().performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        ui.activityRule.scenario.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult
            shadowOf(it).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(photo))
        }
        ui.waitUntil("The photo is in", 10_000) { app.photos.state.value.let { it.busy.isEmpty() && !it.waiting.isNullOrEmpty() } }
    }

    @Test
    fun aPhotoAddedAfterTheFormWasLeftOnceIsSavedWithTheWish() {
        showList(monstera)
        await("Monstera")
        ui.onNodeWithText("Monstera").performClick()
        await("Edit wish")
        ui.onNodeWithContentDescription("Wishlist").performClick()
        await("Share as text")
        ui.onNodeWithText("Monstera").performClick()
        await("Edit wish")

        choosePhoto(photo("a"))
        // Its day doesn't matter for a wish, so nothing is said about it
        ui.onNodeWithText("its day is a guess", substring = true).assertDoesNotExist()
        tap("Save")

        await("Share as text")
        val saved = runBlocking { app.records.open().list(space, "photos") }.single().data
        assertEquals("Wish", saved.text("subjectType"))
        assertEquals(id(1), saved.text("subjectId"))
    }

    @Test
    fun aPhotoStillOnItsWayWhenTheFormWasLeftIsDroppedAndTheNextOnesAreKept() {
        showPage(listOf("wish-edit:${id(1)}|${id(51)}"), monstera)
        await("Genus")
        val gate = CountDownLatch(1)
        val slow = Uri.parse("content://gallery.test/slow")
        shadowOf(app.contentResolver).registerInputStreamSupplier(slow) {
            gate.await()
            ByteArrayInputStream(TestPhotos.jpeg())
        }
        val first = PhotoTarget(space, SubjectType.Wish, id(51), draft = true)
        val late = app.photos.add(listOf(slow), first)!!
        ui.waitUntil(10_000) { first in app.photos.state.value.busy }
        goBack()
        ui.onNodeWithText("Leave").performClick()

        showPage(listOf("wish-edit:${id(1)}|${id(52)}"))
        await("Genus")
        gate.countDown()
        runBlocking { late.join() }
        choosePhoto(photo("b"))
        assertEquals(listOf(id(52)), app.photos.state.value.waiting!!.map { it.draft })
    }

    @Test
    fun aPhotoAndWhatIsTypedAreStillThereAfterAndroidEndedTheApp() {
        runBlocking { app.records.open().saveLocal(listOf(monstera)) }
        val restart = Restart(ui)
        restart.show(app, listOf("wish-edit:${id(1)}|${id(50)}"))
        await("Genus")
        type("Your own name for it", "Mine")
        choosePhoto(photo("a"))

        restart.now()
        await("Genus")
        box("Your own name for it").assertTextContains("Mine")
        // The photo is read from its file after the form is shown
        ui.waitUntil("Shows the photo", 10_000) {
            ui.onAllNodesWithContentDescription("Photo of the wish").fetchSemanticsNodes().isNotEmpty()
        }
        PhotoInbox(app).rounds.end(PhotoRound("round", PhotoTarget(space, SubjectType.Wish, id(50), draft = true), 1, emptyList()), missing = 2)
        runBlocking { app.photos.load().join() }
        await("2 photos didn’t come along. Choose them again.")
        tap("Save")

        ui.waitUntil("Wish is saved", 10_000) { wishes().single().text("name") == "Mine" }
        assertEquals(id(1), runBlocking { app.records.open().list(space, "photos") }.single().data.text("subjectId"))
    }

    @Test
    fun whatIsTypedStaysWhenTheWishWasDeletedWhileTheAppWasGone() {
        runBlocking { app.records.open().saveLocal(listOf(monstera)) }
        val restart = Restart(ui)
        restart.show(app, listOf("wish-edit:${id(1)}|${id(50)}"))
        await("Genus")
        type("Your own name for it", "Mine")

        restart.stop()
        runBlocking {
            app.records.open().saveLocal(listOf(wish(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z"""")))
        }
        restart.start()

        await("Genus")
        box("Your own name for it").assertTextContains("Mine")
        ui.onNodeWithText("Delete").assertDoesNotExist()
        ui.onNode(hasText("Save") and hasClickAction()).performClick()
        await("This was deleted somewhere else")
        assertEquals("2026-12-17T11:00:00Z", wishes().single().text("deletedAt"))

        ui.onNodeWithText("Undo the deletion and save").performScrollTo().performClick()
        ui.waitUntil("The wish is back", 10_000) { wishes().single().text("deletedAt") == null }
        assertEquals("Mine", wishes().single().text("name"))
    }

    @Test
    fun whatIsTypedStaysWhenTheRightToChangeTheWishIsTakenAway() {
        // A membership changes role; signing in as someone else is a different collection and must clear its draft.
        val editor = ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Editor)
        val stored = RawRecord.read(editor.space, "wishes", monstera.json)
        runBlocking { app.records.open().saveLocal(listOf(stored)) }
        var active by mutableStateOf(editor)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    WishFormRoute(app, WishFormSubject(id(1), isNew = false), id(50), active, 1, R.string.back, leave = {}, saved = {})
                }
            }
        }
        await("Genus")
        type("Your own name for it", "Mine")

        ui.runOnIdle { active = editor.copy(role = CollectionRole.Helper) }

        await("You can't change wishes in this collection.")
        box("Your own name for it").assertTextContains("Mine")
        ui.onNode(hasText("Save") and hasClickAction()).assertIsNotEnabled()
        assertEquals(stored, runBlocking { app.records.open().find(stored.key) })

        ui.runOnIdle { active = editor.copy(collectionId = id(96)) }
        await(app.getString(R.string.wishes_wish_edit_not_found))
        ui.onNode(hasSetTextAction() and hasText("Mine")).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aStoredPriceHasACommaInDanish() {
        showPage(listOf("wish-edit:${id(1)}|${id(50)}"), wish(1, """"genus":"Monstera","mostToPay":12.5"""))
        await("Slægt")
        box("Det højeste du vil betale").assertTextContains("12,5")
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

    @Test
    fun theDeleteLinkAndButtonSayDelete() {
        showPage(listOf("wish-edit:${id(1)}|${id(50)}"), monstera)
        await("Genus")
        ui.onNode(hasText("Delete") and hasClickAction()).performScrollTo().performClick()
        await("Delete this wish?")
        ui.onNodeWithText("Delete account").assertDoesNotExist()
        ui.onNode(hasText("Delete") and hasClickAction()).assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theDeleteLinkAndButtonSaySletInDanish() {
        showPage(listOf("wish-edit:${id(1)}|${id(50)}"), monstera)
        await("Slægt")
        ui.onNode(hasText("Slet") and hasClickAction()).performScrollTo().performClick()
        await("Slet dette ønske?")
        ui.onNodeWithText("Slet konto").assertDoesNotExist()
        ui.onNode(hasText("Slet") and hasClickAction()).assertExists()
    }
}
