package app.stikling.wishes

import app.stikling.R

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import app.stikling.settle
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.wishes.WishFallbacks
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun order(n: Int, json: String) =
        RawRecord.read(space, "orders", """{"id":"${id(n)}",$json}""")

    private fun item(n: Int, order: Int, json: String) =
        RawRecord.read(space, "orderItems", """{"id":"${id(n)}","orderId":"${id(order)}",$json}""")

    private fun show(vararg records: RawRecord, viewer: Boolean = false) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    if (viewer) ViewerScreen() else WishlistScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    /** The list of this phone, shown to someone who may only look at it. */
    @Composable
    private fun ViewerScreen() {
        val model: WishlistViewModel = viewModel(key = wishlistViewModelKey(space), factory = WishlistViewModel.Factory)
        val names = WishFallbacks("Unnamed wish", "Name lost")
        LaunchedEffect(Unit) { model.load(CollectionView(space), "en", names) }
        WishlistScreen(application, model, CollectionView(space),
            ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Viewer),
            "en", LocalResources.current, names, onBack = {})
    }

    private fun wishes(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "wishes") }.map { it.data }

    private fun items(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "orderItems") }.map { it.data }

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
    fun aReadCancelledWhileTheStoreOpensDoesNotStopTheNextOne() {
        val model = ViewModelProvider(app.activity, WishlistViewModel.Factory)[wishlistViewModelKey(space), WishlistViewModel::class.java]
        val never = CompletableDeferred<Unit>()
        var opened = 0
        model.openStore = {
            if (++opened == 1) never.await()
            application.records.open()
        }
        // The main looper is paused, and only a semantics query idles it
        fun pump() { app.onAllNodes(isRoot()).fetchSemanticsNodes() }
        app.waitUntil(10_000) { pump(); application.sync.state.value.active != null }
        val load = { model.load(CollectionView(space), "en", WishFallbacks("Unnamed wish", "Name lost")) }

        app.runOnUiThread { load() }
        app.waitUntil(10_000) { pump(); opened == 1 }
        app.runOnUiThread { load() }
        app.waitUntil(10_000) { pump(); model.data(space) != null || model.failed }

        assertFalse(model.failed)
        assertEquals(2, opened)
    }

    @Test
    fun openWishesAreOrderedByPriorityThenCreated() {
        show(
            wish(1, """"genus":"Monstera","priority":"Maybe","createdAt":"2024-01-01T00:00:00Z""""),
            wish(2, """"genus":"Hoya","priority":"MustHave","createdAt":"2024-01-03T00:00:00Z""""),
            wish(3, """"genus":"Ficus","priority":"MustHave","createdAt":"2024-01-02T00:00:00Z""""),
        )
        waitFor("Hoya")
        fun top(name: String) = app.onNodeWithText(name).fetchSemanticsNode().positionInRoot.y
        assertTrue(top("Ficus") < top("Hoya"))
        assertTrue(top("Hoya") < top("Monstera"))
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
    fun aFailedPutBackIsToldOnTheCardThatWasTapped() {
        val open = (2..12).map { wish(it, """"genus":"Hoya $it","createdAt":"2024-01-02T00:00:00Z"""") }
        show(
            wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true,"createdAt":"2024-01-01T00:00:00Z""""),
            *open.toTypedArray(),
        )
        waitFor("Hoya 2")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Put back"))
        runBlocking { application.records.close() }
        app.onNodeWithText("Put back").performClick()
        waitFor("Couldn't save that. Try again.")
        app.onNodeWithText("Couldn't save that. Try again.").assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        assertEquals("2024-01-15", wishes().single { it.text("id") == id(1) }.text("gotOn"))
        // The list was moved to it once, so it is left alone when the card comes back on screen
        val model = ViewModelProvider(app.activity, WishlistViewModel.Factory)[wishlistViewModelKey(space), WishlistViewModel::class.java]
        assertFalse(model.shouldBringIntoView())
    }

    @Test
    fun aViewerSeesAGotWishButCannotPutItBack() {
        show(wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true"""), viewer = true)
        waitFor("Got (1)")
        app.onNodeWithText("Monstera").assertIsDisplayed()
        app.onNodeWithText("Put back").assertDoesNotExist()
    }

    @Test
    fun theSharedTextHasTheNotesOnlyWhenTheyAreAskedFor() {
        show(wish(1, """"genus":"Monstera","notes":"Look for white leaves""""))
        waitFor("Share as text")
        app.onNodeWithText("Share as text").performClick()
        waitFor("What will be shared")
        app.onNodeWithText("- Monstera", substring = true).assertExists()
        app.onNodeWithText("- Monstera\n  Look for white leaves", substring = true).assertDoesNotExist()
        app.onNodeWithText("Notes").performScrollTo().performClick()
        waitFor("- Monstera\n  Look for white leaves")
    }

    private val goldenPothos get() = wish(1, """"genus":"Epipremnum","species":"aureum","name":"Mine"""")

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aCardShowsTheEverydayNameInDanish() {
        show(goldenPothos, wish(2, """"genus":"Monstera","species":"adansonii""""))
        waitFor("Guldranke")
        // English fills in where there is no Danish name
        waitFor("Swiss cheese vine")
        app.onNodeWithText("Mine").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aSearchFindsAWishByItsDanishName() {
        show(goldenPothos, wish(2, """"genus":"Hoya","species":"carnosa""""))
        waitFor("Hoya carnosa")
        waitFor("Guldranke")
        app.onNode(hasSetTextAction()).performTextInput("guldranke")
        waitForGone("Hoya carnosa")
        app.onNodeWithText("Epipremnum aureum").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theSharedTextHasTheDanishName() {
        show(goldenPothos)
        waitFor("Del som tekst")
        app.onNodeWithText("Del som tekst").performClick()
        waitFor("- Epipremnum aureum (Guldranke)")
    }

    @Test
    fun theCardAndTheSearchUseTheEnglishNamesInEnglish() {
        show(goldenPothos)
        waitFor("Pothos")
        app.onNode(hasSetTextAction()).performTextInput("guldranke")
        waitForGone("Epipremnum aureum")
    }

    @Test
    fun aPlantUnderItsOldNameCountsAsTheWishedOne() {
        show(wish(1, """"genus":"Dracaena","species":"trifasciata""""), plant(11, """"genus":"Sansevieria","species":"trifasciata""""))
        waitFor("You have 1")
    }

    @Test
    fun aViewerCannotOpenTheWishForm() {
        show(wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""), viewer = true)
        waitFor("Monstera")
        app.onNodeWithText("Add a wish").assertDoesNotExist()
        app.onNode(hasText("Monstera") and hasClickAction()).assertDoesNotExist()
        app.onNodeWithText("What plant is it?").assertDoesNotExist()
    }

    @Test
    fun theEmptyListShowsTheFirstRunCard() {
        show()
        waitFor("Keep the plants you're after here")
    }

    @Test
    fun theEmptyWishlistOpensTheLocalHelpQuestionWithoutNeedingAnEditor() {
        show(viewer = true)
        val link = application.getString(R.string.wishes_wishlist_help_link)
        waitFor(link)
        app.onNodeWithText(link).performClick()
        waitFor("How do I keep a list of plants I want?")
        app.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(link)
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val wishes = (10..49).map { wish(it, """"genus":"Genus$it","priority":"Maybe","createdAt":"2026-10-01T12:$it:00Z"""") }
        runBlocking { application.records.open().saveLocal(wishes) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        val restart = Restart(app)
        restart.show { WishlistScreen(CollectionView(space), onBack = {}) }
        fun row(n: Int) = hasText("Genus$n", substring = true)
        app.awaitNode(row(10) or row(49))
        val far = app.scrollFar(row(10), row(49))

        // The records are held back, so the page is drawn without them first
        val gate = CompletableDeferred<Unit>()
        restart.stop()
        restart.start { owner ->
            ViewModelProvider(owner, WishlistViewModel.Factory)[wishlistViewModelKey(space), WishlistViewModel::class.java].openStore =
                { gate.await(); application.records.open() }
        }
        app.settle()
        gate.complete(Unit)

        app.assertKept(far)
    }

    @Test
    fun aWishIsPutOnAnExistingOrderFromTheCard() {
        show(
            wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""),
            order(2, """"sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z""""),
            item(3, 2, """"name":"Fern","createdAt":"2026-12-01T00:00:00Z""""),
        )
        waitFor("Monstera")
        app.onNodeWithText("Got it").performScrollTo().performClick()
        waitFor("On an order")
        app.onNodeWithText("On an order").performScrollTo().performClick()
        waitFor("Order from Leaf shop")
        app.onNodeWithText("Order from Leaf shop").performScrollTo().performClick()
        // The editor opens with the wish on it, ready for a price.
        waitFor("Edit order")
        app.waitUntil(10_000) {
            app.onAllNodes(hasSetTextAction() and hasText("Monstera", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, items().count { it.text("wishId") == id(1) })
        assertNull(wishes().single().text("gotOn"))
    }

    @Test
    fun aWishStartsANewOrderWhenNoOrderIsOnTheWay() {
        show(wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""))
        waitFor("Monstera")
        app.onNodeWithText("Got it").performScrollTo().performClick()
        waitFor("On an order")
        app.onNodeWithText("On an order").performScrollTo().performClick()
        // With no order on the way the new order form opens with the wish as its first item
        waitFor("New order")
        app.waitUntil(10_000) {
            app.onAllNodes(hasSetTextAction() and hasText("Monstera", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aViewerSeesNoWayToPutAWishOnAnOrder() {
        show(
            wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""),
            order(2, """"sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z""""),
            item(3, 2, """"name":"Fern","createdAt":"2026-12-01T00:00:00Z""""),
            viewer = true,
        )
        waitFor("Monstera")
        app.onNodeWithText("Got it").assertDoesNotExist()
        app.onNodeWithText("On an order").assertDoesNotExist()
    }

    @Test
    fun aWishAlreadyOnAnOrderShowsTheOrderInsteadOfGotIt() {
        show(
            wish(1, """"genus":"Monstera","createdAt":"2024-01-01T00:00:00Z""""),
            order(2, """"sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z""""),
            item(3, 2, """"genus":"Monstera","wishId":"${id(1)}","createdAt":"2026-12-01T00:00:00Z""""),
        )
        waitFor("On order from Leaf shop")
        app.onNodeWithText("Got it").assertDoesNotExist()
    }
}
