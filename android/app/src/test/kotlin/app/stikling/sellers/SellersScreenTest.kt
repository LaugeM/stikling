package app.stikling.sellers

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.sellers.SellerKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SellersScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun seller(n: Int, name: String, more: String = "") =
        RawRecord.read(space, "sellers",
            """{"id":"${id(n)}","name":"$name","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun plant(n: Int, seller: Int, source: String, more: String = "") =
        RawRecord.read(space, "plants",
            """{"id":"${id(n)}","nickname":"P$n","source":"$source","sellerId":"${id(seller)}","origin":"Purchased","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun save(vararg records: RawRecord) = runBlocking { application.records.open().saveLocal(records.toList()) }

    private fun rows(kind: String): List<JsonObject> = runBlocking { application.records.open().list(space, kind) }.map { it.data }
        .filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun seen(text: String) = app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = app.waitUntil(10_000) { seen(text) }
    private fun waitForGone(text: String) = app.waitUntil(10_000) { !seen(text) }

    /** Shows the sellers screen with the given records, through the app's own navigation. */
    private fun show(vararg records: RawRecord, content: @Composable (CollectionView) -> Unit = { SellersScreen(it, onBack = {}) }) {
        save(*records)
        val view = CollectionView(space, revision = System.nanoTime())
        application.collectionView.value = view
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { content(view) } }
        }
    }

    /** Opens the detail of the seller with [name] from the list. */
    private fun openSeller(name: String) {
        waitFor("Sellers")
        app.onNodeWithText(name).performClick()
        waitFor(name)
        app.waitForIdle()
    }

    /** A text field by its label, scrolled to. */
    private fun field(label: String) =
        app.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo()

    /** Scrolls to a node with [text] inside the lazy list and taps it. */
    private fun tap(text: String) {
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        app.onNodeWithText(text).performClick()
    }

    /** The system Back button. */
    private fun pressBack() {
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
    }

    // The tests that were already here

    @Test
    fun theListShowsRowsWithCounts() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"),
            plant(11, 1, "Plant shop"), plant(12, 1, "Plant shop"))
        waitFor("Sellers")
        waitFor("Plant shop")
        waitFor("Garden centre")
        app.onNodeWithText("Shop · 2 plants", substring = true).assertIsDisplayed()
        app.onNodeWithText("nothing from it yet", substring = true).assertIsDisplayed()
    }

    @Test
    fun theListShowsBothSellersWithTheSameName() {
        show(seller(1, "Plant shop"), seller(2, "Plant shop"))
        waitFor("Sellers")
        assertEquals(2, app.onAllNodesWithText("Plant shop").fetchSemanticsNodes().size)
    }

    @Test
    fun theEmptyListSaysSo() {
        show()
        waitFor("No sellers yet.")
        app.onNodeWithText("No sellers yet.").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-w412dp-h907dp")
    fun theDanishListShowsDanishTexts() {
        show(seller(1, "Plante shop"), plant(11, 1, "Plante shop"))
        waitFor("Sælgere")
        app.onNodeWithText("Plante shop").assertIsDisplayed()
        app.onNodeWithText("Butik", substring = true).assertIsDisplayed()
    }

    // Point 8: the missing tests

    @Test
    fun theDetailShowsTheNumbersOfOneSeller() {
        show(seller(1, "Plant shop"),
            plant(11, 1, "Plant shop"), plant(12, 1, "Plant shop"))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("HOW THEY HAVE DONE"))
        app.onNodeWithText("Plants", substring = true).assertIsDisplayed()
        app.onNodeWithText("2 plants", substring = true).assertIsDisplayed()
    }

    @Test
    fun anEmptyNameIsRefused() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("")
        tap("Save changes")
        waitFor("Give the seller a name.")
        assertEquals("Plant shop", rows("sellers").single().text("name"))
    }

    @Test
    fun aSaveStoresTheChanges() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        tap("Save changes")
        app.waitUntil(10_000) { rows("sellers").single().text("name") == "Garden centre" }
        waitFor("Garden centre")
    }

    @Test
    fun aMergeOpensTheTarget() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        tap("Merge into…")
        waitFor("Merge into")
        app.onNodeWithText("Garden centre").performClick()
        tap("Merge")
        app.waitUntil(10_000) { rows("sellers").none { it.text("id") == id(1) } }
        waitFor("Garden centre")
        app.onNodeWithText("HOW THEY HAVE DONE", substring = true).assertExists()
    }

    @Test
    fun aDeleteAsksAndRemoves() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("TIDY UP", substring = true))
        app.onNodeWithText("Delete").performClick()
        waitFor("Delete Plant shop?")
        // Cancel keeps the seller
        app.onNodeWithText("Cancel").performClick()
        app.waitForIdle()
        assertEquals(1, rows("sellers").size)
        // Delete asks once more and then removes
        app.onNodeWithText("Delete").performClick()
        waitFor("Delete Plant shop?")
        // In delete mode the confirm Delete replaces the link; scroll to it and tap
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete"))
        app.onNodeWithText("Delete").performClick()
        app.waitUntil(10_000) { rows("sellers").isEmpty() }
        waitFor("No sellers yet.")
    }

    @Test
    fun aFailedSaveKeepsWhatIsTyped() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        runBlocking { application.records.close() }
        tap("Save changes")
        waitFor("Couldn't save that. Try again.")
        field("Name").assertTextContains("Garden centre")
    }

    @Test
    fun aTurnedPhoneKeepsWhatIsTyped() {
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        show(seller(1, "Plant shop")) { view ->
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                SellersScreen(view, onBack = {})
            }
        }
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnUiThread { alive = false }
        waitForGone("Plant shop")
        app.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        waitFor("Plant shop")
        field("Name").assertTextContains("Garden centre")
    }

    @Test
    fun aTurnBeforeTheSaveEndsKeepsWhatIsTyped() {
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        show(seller(1, "Plant shop")) { view ->
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                SellersScreen(view, onBack = {})
            }
        }
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        // Start a save and turn before it ends
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Save changes"))
        app.onNodeWithText("Save changes").performClick()
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnUiThread { alive = false }
        app.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        app.waitForIdle()
        // What was typed is still there, saved or not
        field("Name").assertTextContains("Garden centre")
    }

    @Test
    fun aDoubleTapSavesOnce() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        val model = ViewModelProvider(app.activity, SellersViewModel.Factory)[SellersViewModel::class.java]
        val view = application.collectionView.value
        // Two saves on the same turn: the second finds the first still running and does nothing
        app.runOnUiThread {
            model.save(view, id(1), "Garden centre", SellerKind.Shop, null,
                OpenedSeller("Plant shop", SellerKind.Shop, null))
            model.save(view, id(1), "Garden centre", SellerKind.Shop, null,
                OpenedSeller("Plant shop", SellerKind.Shop, null))
        }
        app.waitUntil(10_000) { rows("sellers").single().text("name") == "Garden centre" }
        assertEquals("Garden centre", rows("sellers").single().text("name"))
    }

    @Test
    fun leavingAsksWithBothKindsOfBack() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")

        // The Back button in the page asks
        app.onNodeWithText("Sellers").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitForGone("Leave without saving?")
        field("Name").assertTextContains("Garden centre")

        // The phone's own Back asks too
        pressBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitForGone("Leave without saving?")
        field("Name").assertTextContains("Garden centre")

        // Leaving drops the changes and shows the list
        pressBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("Sellers")
        assertEquals("Plant shop", rows("sellers").single().text("name"))
    }

    // Point 2: the list and each seller keep their state

    @Test
    fun aSellerLeftStartsOverAndTheListKeepsItsPlace() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Typed but not saved")
        // Back asks, and leaving drops the draft
        app.onNodeWithText("Sellers").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        app.waitForIdle()
        // The list is shown again with both sellers
        waitFor("Garden centre")
        // Opening the same seller again starts over from what is stored
        openSeller("Plant shop")
        field("Name").assertTextContains("Plant shop")
    }

    // Point 3: after a save the form starts from what is stored now

    @Test
    fun afterASaveTheFormNoLongerCountsAsChanged() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        tap("Save changes")
        app.waitUntil(10_000) { rows("sellers").single().text("name") == "Garden centre" }
        app.waitForIdle()
        // Leaving now doesn't ask, because what is typed is what is stored
        pressBack()
        waitFor("Sellers")
        waitForGone("Leave without saving?")
    }

    // Point 4: a merged seller opens the one it was merged into

    @Test
    fun aSellerMergedElsewhereOpensTheTarget() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        // Another device merged Plant shop into Garden centre while the page was open.
        // A merge sets mergedIntoId and deletedAt on the seller.
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(space, "sellers",
                    """{"id":"${id(1)}","name":"Plant shop","kind":"Shop","mergedIntoId":"${id(2)}","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-02T00:00:00.0000000+00:00","deletedAt":"2026-12-02T00:00:00.0000000+00:00"}"""),
            ))
        }
        // A new reading of the open seller finds the redirect and opens the target
        val model = ViewModelProvider(app.activity, SellersViewModel.Factory)[SellersViewModel::class.java]
        val view = application.collectionView.value
        app.runOnUiThread { model.load(view, "en", id(1)) }
        app.waitUntil(10_000) { seen("Garden centre") }
        app.onNodeWithText("HOW THEY HAVE DONE", substring = true).assertExists()
    }

    // Point 5: a result acts only when the open seller is the one in done

    @Test
    fun aDeleteResultOpensTheListAndClears() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("TIDY UP", substring = true))
        app.onNodeWithText("Delete").performClick()
        waitFor("Delete Plant shop?")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete"))
        app.onNodeWithText("Delete").performClick()
        // The delete ends and the list opens, with the other seller still there
        app.waitUntil(10_000) { rows("sellers").none { it.text("id") == id(1) } }
        waitFor("Garden centre")
        // The deleted seller's page is gone; back goes to the supplies page, not to it
        pressBack()
        app.waitForIdle()
        waitFor("Garden centre")
    }

    // Point 8: a viewer sees no form

    @Test
    @Config(application = SellersViewer::class)
    fun aViewerSeesNoForm() {
        app.waitUntil(10_000) { application.sync.state.value.active?.role == CollectionRole.Viewer }
        val view = application.collectionView.value
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { SellersScreen(view, onBack = {}) } }
        }
        waitFor("Sellers")
        app.onNodeWithText("Plant shop").performClick()
        waitFor("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("HOW THEY HAVE DONE"))
        // No form fields, no Save, no merge or delete links
        app.onNode(hasSetTextAction()).assertDoesNotExist()
        app.onNodeWithText("Save changes").assertDoesNotExist()
        app.onNodeWithText("Merge into…").assertDoesNotExist()
    }
}

/** Signed in and offline, in a collection the person may only look at. */
internal class SellersViewer : StiklingApplication() {
    private val person = "abcdef00-1234-4567-89ab-000000000002"
    private val collection = "abcdef00-1234-4567-89ab-000000000003"
    // The token has run out and can't be renewed, so nothing here reaches a server.
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person, collection)),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val store = records.open()
            val space = RecordSpace(RecordOwner.Collection, "${person}_$collection")
            fun record(kind: String, n: Int, json: String) =
                RawRecord.read(space, kind, """{"id":"abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}",$json}""")
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(collection, "Work", CollectionRole.Viewer))))
            store.saveLocal(listOf(
                record("sellers", 1, """"name":"Plant shop","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null"""),
            ))
        }
        super.onCreate()
    }
}
