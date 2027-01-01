package app.stikling.sellers

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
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
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForms
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.reminders.reminderScope
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app's store, counting the pages' saves and holding them back while [gate] is set. */
private class HeldStore(private val inner: RecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var failReads = false
    @Volatile var failReadsAfterSave = false

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
        if (failReads) throw IOException()
        return inner.list(space, kind)
    }

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        gate?.await()
        inner.saveLocal(records)
        if (failReadsAfterSave) failReads = true
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SellersScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    private var held: HeldStore? = null

    // Nothing may be left running: the scope is the whole process's, and later tests wait for it
    @After
    fun closeStore() {
        held?.gate?.complete(Unit)
        val model = model()
        // The app is still on the screen, so its timer would keep running
        application.sync.hidden()
        // A sign-in keeps a sync loop going until it is signed out of
        if (application is SellersViewer) runBlocking { withTimeout(10_000) { application.account.signOut() } }
        try {
            val scope = checkNotNull(reminderScope.coroutineContext[Job])
            await { !model.busy && scope.children.none() }
        } finally {
            runBlocking { withTimeout(10_000) { application.records.close() } }
        }
    }

    /** Waits for something the screen doesn't show. This is the main thread, so its looper is run too. */
    private fun await(done: () -> Boolean) = app.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }

    private fun model() = ViewModelProvider(app.activity, SellersViewModel.Factory)[sellersViewModelKey(space), SellersViewModel::class.java]

    /** Has the pages read and write through a store the test can count and hold back. Call before [show]. */
    private fun heldStore(): HeldStore {
        val store = HeldStore(runBlocking { application.records.open() })
        val model = model()
        app.runOnUiThread { model.openStore = { store } }
        held = store
        return store
    }

    private fun release(store: HeldStore) {
        store.gate?.complete(Unit)
        val model = model()
        await { !model.busy }
        app.waitForIdle()
    }

    /** Shows the sellers screen with the guard the app has around it, and gives the guard back. */
    private fun showGuarded(vararg records: RawRecord): () -> UnsavedForms {
        var forms: UnsavedForms? = null
        show(*records) { view ->
            val guard = rememberUnsavedForms()
            forms = guard
            CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.More) {
                SellersScreen(view, onBack = {})
            }
        }
        return { checkNotNull(forms) }
    }

    /** Opens the plant's own page from the seller, and its edit form, and types a nickname. */
    private fun typeOnThePlant() {
        tap("P11")
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription("Edit plant")).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithContentDescription("Edit plant").performClick()
        app.waitUntil(10_000) {
            app.onAllNodes(hasSetTextAction() and hasText("Nickname")).fetchSemanticsNodes().isNotEmpty()
        }
        field("Nickname").performTextReplacement("Typed on the plant")
        app.waitForIdle()
    }

    /** What another device did: Plant shop was merged into Garden centre. */
    private fun mergeElsewhere() = runBlocking {
        application.records.open().saveLocal(listOf(
            RawRecord.read(space, "sellers",
                """{"id":"${id(1)}","name":"Plant shop","kind":"Shop","mergedIntoId":"${id(2)}","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-02T00:00:00.0000000+00:00","deletedAt":"2026-12-02T00:00:00.0000000+00:00"}"""),
        ))
    }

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
        await { application.sync.state.value.active != null }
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
    fun aSellerWithAPlantAndCuttingThatShareAnIdOpensEachProfile() {
        save(seller(1, "Synthetic shop"), plant(11, 1, "Synthetic shop"),
            RawRecord.read(space, "propagations",
                """{"id":"${id(11)}","nickname":"Synthetic cutting","sellerId":"${id(1)}","type":"Cutting","startedOn":"2026-03-01"}"""))
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Sellers").performScrollTo().performClick()
        waitFor("Synthetic shop")
        openSeller("Synthetic shop")
        waitFor("HOW THEY HAVE DONE")
        tap("P11")
        await { app.onAllNodes(hasContentDescription("Edit plant")).fetchSemanticsNodes().isNotEmpty() }
        pressBack()
        waitFor("HOW THEY HAVE DONE")
        tap("Synthetic cutting")
        await { app.onAllNodes(hasContentDescription("Edit propagation")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theListsBackLinkStandsAtTheLeft() {
        show(seller(1, "Plant shop"))
        waitFor("Sellers")
        val link = app.onNodeWithText("Supplies", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val page = app.onRoot().fetchSemanticsNode().size.width
        assertTrue("The link starts at ${link.left} of $page", link.left < page / 4)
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
        await { rows("sellers").single().text("name") == "Garden centre" }
        waitFor("Garden centre")
    }

    @Test
    fun aMergeOpensTheTarget() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        tap("Merge into…")
        waitFor("Merge into")
        tap("Garden centre")
        tap("Merge")
        await { rows("sellers").none { it.text("id") == id(1) } }
        // The view here gets no new revision, so only the merge's own result can open the target
        app.waitUntil(10_000) { !seen("Plant shop") && seen("HOW THEY HAVE DONE") }
    }

    @Test
    fun aDeleteAsksAndRemoves() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        tap("Delete")
        waitFor("Delete Plant shop?")
        // Cancel keeps the seller
        app.onNodeWithText("Cancel").performClick()
        app.waitForIdle()
        assertEquals(1, rows("sellers").size)
        // Delete asks once more and then removes
        tap("Delete")
        waitFor("Delete Plant shop?")
        // In delete mode the confirm Delete replaces the link; scroll to it and tap
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete"))
        app.onNodeWithText("Delete").performClick()
        await { rows("sellers").isEmpty() }
        waitFor("No sellers yet.")
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rGB-w412dp-h480dp")
    fun theDeleteQuestionIsShownWholeOnAShortScreen() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        tap("Delete")
        waitFor("Delete Plant shop?")
        app.waitForIdle()

        val screen = app.onRoot().getUnclippedBoundsInRoot()
        for (button in listOf("Delete", "Cancel")) {
            val bounds = app.onNodeWithText(button).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$button is cut off: $bounds in $screen", bounds.bottom <= screen.bottom)
        }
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
        val store = heldStore()
        show(seller(1, "Plant shop")) { view ->
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                SellersScreen(view, onBack = {})
            }
        }
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        store.gate = CompletableDeferred()
        tap("Save changes")
        await { store.saves.get() == 1 }
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnUiThread { alive = false }
        app.waitForIdle()
        app.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        app.waitForIdle()
        // The save still runs: what was typed is there, and can't be changed. A box that is off
        // takes no text, so it is found by what it says.
        app.onNode(hasText("Name") and hasText("Garden centre")).assertIsNotEnabled()
        assertEquals("Plant shop", rows("sellers").single().text("name"))
        release(store)
        assertEquals("Garden centre", rows("sellers").single().text("name"))
        field("Name").assertTextContains("Garden centre")
    }

    @Test
    fun eachCollectionGetsItsOwnSellerModel() {
        val provider = ViewModelProvider(app.activity, SellersViewModel.Factory)
        val other = RecordSpace(RecordOwner.Collection, "other")
        val first = model()
        assertTrue(first === model())
        assertTrue(first !== provider[sellersViewModelKey(other), SellersViewModel::class.java])
    }

    @Test
    fun aDoubleTapSavesOnce() {
        val store = heldStore()
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        val model = model()
        // The first save is held, so it still runs when the second comes. Without that a quick save
        // can be over before the call that started it returns, and the second is then a new save
        store.gate = CompletableDeferred()
        app.runOnUiThread {
            model.save(id(1), "Garden centre", SellerKind.Shop, null,
                OpenedSeller("Plant shop", SellerKind.Shop, null))
            model.save(id(1), "Garden centre", SellerKind.Shop, null,
                OpenedSeller("Plant shop", SellerKind.Shop, null))
        }
        release(store)
        assertEquals("Garden centre", rows("sellers").single().text("name"))
        assertEquals(1, store.saves.get())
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

    // The list and each seller keep their state

    @Test
    fun aSellerLeftStartsOver() {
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

    // Point 4: a merged seller opens the one it was merged into

    @Test
    fun aSellerMergedElsewhereOpensTheTarget() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        // Another device merged Plant shop into Garden centre while the page was open
        mergeElsewhere()
        // A new reading of the open seller finds the redirect and opens the target
        val model = model()
        val view = application.collectionView.value
        app.runOnUiThread { model.load(view, "en", id(1)) }
        app.waitUntil(10_000) { seen("Garden centre") }
        app.onNodeWithText("HOW THEY HAVE DONE", substring = true).assertExists()
    }

    // Pages opened from a seller stay open when the seller underneath changes

    @Test
    fun aMergeElsewhereLeavesTheOpenFormAlone() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"), plant(11, 1, "Plant shop"))
        openSeller("Plant shop")
        typeOnThePlant()
        mergeElsewhere()
        val model = model()
        val view = application.collectionView.value
        app.runOnUiThread { model.load(view, "en", id(1)) }
        // The target is read once the seller underneath has changed
        await { model.data(space, id(2)) != null }
        app.waitForIdle()
        field("Nickname").assertTextContains("Typed on the plant")
    }

    @Test
    fun anOwnMergeThatEndsLeavesTheOpenFormAloneAndForgetsTheSellersForm() {
        val store = heldStore()
        val guard = showGuarded(seller(1, "Plant shop"), seller(2, "Garden centre"), plant(11, 1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Typed on the seller")
        tap("Merge into…")
        tap("Garden centre")
        store.gate = CompletableDeferred()
        tap("Merge")
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        await { store.saves.get() == 1 }
        typeOnThePlant()
        val form = "seller|${space.id}|${id(1)}"
        assertTrue(guard().knows(form))
        release(store)
        field("Nickname").assertTextContains("Typed on the plant")
        assertFalse(guard().knows(form))
    }

    @Test
    fun anOwnDeleteThatEndsLeavesTheOpenPageAlone() {
        val store = heldStore()
        show(seller(1, "Plant shop"), plant(11, 1, "Plant shop"))
        openSeller("Plant shop")
        tap("Delete")
        waitFor("Delete Plant shop?")
        store.gate = CompletableDeferred()
        tap("Delete")
        await { store.saves.get() == 1 }
        tap("P11")
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription("Edit plant")).fetchSemanticsNodes().isNotEmpty() }
        release(store)
        app.onNodeWithContentDescription("Edit plant").assertIsDisplayed()
        // Back then leads to the list, since the seller is gone
        pressBack()
        waitFor("No sellers yet.")
    }

    // After a save the form starts again from what is stored

    @Test
    fun aNameStoredDifferentlyIsShownAsStored() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden  centre")
        tap("Save changes")
        await { rows("sellers").single().text("name") == "Garden centre" }
        val model = model()
        await { !model.busy }
        app.waitForIdle()
        field("Name").assertTextContains("Garden centre")
    }

    @Test
    fun aKindChangedElsewhereIsShownAfterASave() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        // Another device changed the kind, which the open page hasn't read
        save(RawRecord.read(space, "sellers",
            """{"id":"${id(1)}","name":"Plant shop","kind":"Person","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-02T00:00:00.0000000+00:00","deletedAt":null}"""))
        tap("Save changes")
        await { rows("sellers").single().text("name") == "Garden centre" }
        val model = model()
        await { !model.busy }
        app.waitForIdle()
        val chip = hasText("Person") and isSelectable()
        app.onNode(hasScrollToNodeAction()).performScrollToNode(chip)
        app.onNode(chip).assertIsSelected()
        // Nothing is left to ask about
        pressBack()
        waitFor("Everyone your plants came from")
        assertFalse(seen("Leave without saving?"))
    }

    // A merge into a seller that has just gone

    @Test
    fun aMergeIntoASellerThatIsGoneAsksForAnother() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"), seller(3, "Market"))
        openSeller("Plant shop")
        tap("Merge into…")
        tap("Garden centre")
        // Another device deleted it, which the open page hasn't read
        save(RawRecord.read(space, "sellers",
            """{"id":"${id(2)}","name":"Garden centre","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-02T00:00:00.0000000+00:00","deletedAt":"2026-12-02T00:00:00.0000000+00:00"}"""))
        tap("Merge")
        waitFor("Pick another seller to merge into.")
        assertFalse(seen("Couldn't save that."))
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Merge"))
        app.onNodeWithText("Merge").assertIsNotEnabled()
    }

    // An empty name

    @Test
    fun anEmptyNameGoesToTheNameBoxAndSaysSo() {
        show(seller(1, "Plant shop"), plant(11, 1, "Plant shop"), plant(12, 1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("")
        tap("Save changes")
        waitFor("Give the seller a name.")
        app.waitForIdle()
        val box = app.onNode(hasSetTextAction() and hasText("Name"))
        box.assertIsFocused()
        box.assertIsDisplayed()
        app.onNodeWithText("Give the seller a name.")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun arrivalProblemsShowAlsoWhenNothingIsRated() {
        show(seller(1, "Plant shop"), plant(11, 1, "Plant shop", ""","arrivalProblems":["RootRot","Pests"]"""))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Not rated", substring = true))
        app.onNodeWithText("pests 1, root rot 1", substring = true).assertExists()
    }

    // Point 5: a result acts only when the open seller is the one in done

    @Test
    fun aDeleteResultOpensTheListAndClears() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        tap("Delete")
        waitFor("Delete Plant shop?")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete"))
        app.onNodeWithText("Delete").performClick()
        // The delete ends and the list opens, with the other seller still there
        await { rows("sellers").none { it.text("id") == id(1) } }
        waitFor("Garden centre")
        // The deleted seller's page is gone; back goes to the supplies page, not to it
        pressBack()
        app.waitForIdle()
        waitFor("Garden centre")
    }

    // What is typed is never dropped without a word

    /** The pages opened again after Android stopped the app, with [store] behind a new model. */
    private fun restarted(store: HeldStore): () -> UnsavedForms {
        var forms: UnsavedForms? = null
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        var owner by mutableStateOf<ViewModelStoreOwner>(app.activity)
        show(seller(1, "Plant shop")) { view ->
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry,
                LocalViewModelStoreOwner provides owner) {
                val guard = rememberUnsavedForms()
                forms = guard
                CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.More) {
                    SellersScreen(view, onBack = {})
                }
            }
        }
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        app.waitForIdle()
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnUiThread { alive = false }
        app.waitForIdle()
        app.runOnUiThread {
            val fresh = object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
                override val viewModelStore = ViewModelStore()
                override val defaultViewModelProviderFactory get() = app.activity.defaultViewModelProviderFactory
                override val defaultViewModelCreationExtras get() = app.activity.defaultViewModelCreationExtras
            }
            ViewModelProvider(fresh, SellersViewModel.Factory)[sellersViewModelKey(space), SellersViewModel::class.java].openStore = { store }
            owner = fresh
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        return { checkNotNull(forms) }
    }

    @Test
    fun backBeforeTheRestoredFormIsDrawnAsks() {
        val store = HeldStore(runBlocking { application.records.open() })
        store.failReads = true
        val guard = restarted(store)
        val form = "seller|${space.id}|${id(1)}"
        waitFor("Try again")

        pressBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitForGone("Leave without saving?")
        assertTrue(guard().knows(form))

        pressBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitForGone("Leave without saving?")
        assertFalse(guard().knows(form))
    }

    @Test
    fun aMergeWithAChangedFormAsksFirst() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Typed but not saved")
        tap("Merge into…")
        tap("Garden centre")
        tap("Merge")
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitForGone("Leave without saving?")
        assertEquals(2, rows("sellers").size)
        tap("Merge")
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        await { rows("sellers").none { it.text("id") == id(1) } }
    }

    @Test
    fun aDeleteQuestionSaysThatWhatIsTypedIsNotSaved() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Typed but not saved")
        tap("Delete")
        waitFor("What you changed here isn't saved yet.")
        tap("Delete")
        await { rows("sellers").isEmpty() }
        waitFor("No sellers yet.")
        assertFalse(seen("Leave without saving?"))
    }

    @Test
    fun theDeleteAndMergeQuestionsCloseTheKeyboard() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        for (link in listOf("Delete", "Merge into…")) {
            app.onNode(hasScrollToNodeAction()).performScrollToNode(hasSetTextAction() and hasText("Name", substring = true))
            field("Name").performClick()
            field("Name").assertIsFocused()
            tap(link)
            app.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
            tap("Cancel")
        }
    }

    @Test
    fun aSaveThatEndsUnderAPlantReachesTheGuard() {
        val store = heldStore()
        val guard = showGuarded(seller(1, "Plant shop"), plant(11, 1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        store.gate = CompletableDeferred()
        tap("Save changes")
        await { store.saves.get() == 1 }
        tap("P11")
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription("Edit plant")).fetchSemanticsNodes().isNotEmpty() }
        val form = "seller|${space.id}|${id(1)}"
        assertTrue(guard().knows(form))
        release(store)
        assertFalse(guard().knows(form))
    }

    @Test
    fun theSameSellerOpenedFromItsCuttingLeavesWhatWasTypedGuarded() {
        val guard = showGuarded(seller(1, "Plant shop"),
            RawRecord.read(space, "propagations",
                """{"id":"${id(11)}","nickname":"Synthetic cutting","sellerId":"${id(1)}","type":"Cutting","startedOn":"2026-03-01"}"""))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        tap("Synthetic cutting")
        val link = hasText("Plant shop", substring = true) and hasClickAction()
        app.waitUntil(10_000) {
            runCatching { app.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(link) }.isSuccess
        }
        app.onNode(link).performScrollTo().performClick()
        waitFor("HOW THEY HAVE DONE")
        field("Name").assertTextContains("Plant shop")
        assertTrue(guard().knowsUndrawn(sellerForm(space, id(1))))

        // Leaving the inner one leaves the first one's text where it was
        pressBack()
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription("Edit propagation")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(guard().knows(sellerForm(space, id(1))))
        pressBack()
        waitFor("HOW THEY HAVE DONE")
        field("Name").assertTextContains("Garden centre")
        app.runOnIdle { guard().ask({ _, _ -> true }) { throw AssertionError("It left without asking") } }
        assertEquals(1, guard().asked.size)
    }

    @Test
    fun aReadingThatFailsAfterASaveSaysSo() {
        val store = heldStore()
        val guard = showGuarded(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Name").performTextReplacement("Garden centre")
        store.failReadsAfterSave = true
        tap("Save changes")
        waitFor("Couldn't load your supplies.")
        assertEquals("Garden centre", rows("sellers").single().text("name"))
        assertFalse(guard().knows("seller|${space.id}|${id(1)}"))
        store.failReadsAfterSave = false
        store.failReads = false
        app.onNodeWithText("Try again").performClick()
        waitFor("HOW THEY HAVE DONE")
        field("Name").assertTextContains("Garden centre")
        pressBack()
        waitFor("Everyone your plants came from")
        assertFalse(seen("Leave without saving?"))
    }

    @Test
    fun anOrderRowPutsTheCountUnderTheDateAtLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        show(seller(1, "Plant shop"), RawRecord.read(space, "orders",
            """{"id":"${id(31)}","sellerId":"${id(1)}","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}"""))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("0 plants", substring = true))
        val state = app.onNode(hasText("· arrived", substring = true) or hasText("· on the way", substring = true),
            useUnmergedTree = true).fetchSemanticsNode()
        val count = app.onNodeWithText("0 plants", useUnmergedTree = true).fetchSemanticsNode()
        // Side by side they took width from each other, and the date was split over three lines
        assertEquals(state.boundsInRoot.left, count.boundsInRoot.left, 0.5f)
        assertTrue(count.boundsInRoot.top >= state.boundsInRoot.bottom)
    }

    // Orders

    private fun order(n: Int, seller: Int) = RawRecord.read(space, "orders",
        """{"id":"${id(n)}","sellerId":"${id(seller)}","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")

    private fun sellerBox(name: String) = app.waitUntil(10_000) {
        app.onAllNodes(hasSetTextAction() and hasText("Seller") and hasText(name)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun anOrderRowOpensTheOrderAndBackLeadsToTheSeller() {
        show(seller(1, "Plant shop"), order(31, 1))
        openSeller("Plant shop")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("0 plants", substring = true))
        app.onNodeWithText("0 plants", substring = true).performClick()
        waitFor("Order from Plant shop")
        pressBack()
        waitForGone("Order from Plant shop")
        waitFor("New order")
    }

    @Test
    fun aNewOrderStartsWithTheSellerAndAsksBeforeItIsLeft() {
        showGuarded(seller(1, "Plant shop"))
        openSeller("Plant shop")
        tap("New order")
        sellerBox("Plant shop")
        field("Shipping").performTextReplacement("5")
        app.waitForIdle()
        pressBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        app.onNodeWithText("Save").performClick()
        await { rows("orders").size == 1 }
        assertEquals(id(1), rows("orders").single().text("sellerId"))
        // The order is shown where its form was, and Back leads to the seller
        waitFor("Order from Plant shop")
        pressBack()
        waitForGone("Order from Plant shop")
        waitFor("New order")
    }

    @Test
    fun aNewOrderTakesTheNameTheSellerHasNow() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        tap("New order")
        sellerBox("Plant shop")
        pressBack()
        waitFor("HOW THEY HAVE DONE")
        field("Name").performTextReplacement("Garden centre")
        tap("Save changes")
        await { rows("sellers").single().text("name") == "Garden centre" }
        waitFor("Garden centre")
        tap("New order")
        sellerBox("Garden centre")
    }

    // Point 8: a viewer sees no form

    @Test
    @Config(application = SellersViewer::class)
    fun aViewerSeesNoForm() {
        await { application.sync.state.value.active?.role == CollectionRole.Viewer }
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
        app.onNodeWithText("New order").assertDoesNotExist()
    }

    @Test
    fun whatIsTypedStaysWhenTheSellerIsMergedElsewhere() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        field("Notes").performTextReplacement("By the station")

        mergeElsewhere()
        val model = model()
        val view = application.collectionView.value
        app.runOnUiThread { model.load(view, "en", id(1)) }
        await { model.data(space, id(1))?.redirect != null || model.data(space, id(2)) != null }
        app.waitForIdle()

        field("Notes").assertTextContains("By the station")

        // It is saved onto the seller it was merged into, and that one opens
        tap("Save changes")
        await { rows("sellers").single().text("notes") == "By the station" }
        waitFor("Garden centre")
        field("Name").assertTextContains("Garden centre")
        field("Notes").assertTextContains("By the station")
    }

    @Test
    fun whatIsTypedInTheFrameWhereTheMergeIsReadStays() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"))
        openSeller("Plant shop")
        val notes = field("Notes")
        mergeElsewhere()
        val model = model()
        val view = application.collectionView.value

        // No frame is drawn between the typing and the reading, so the page hears of both at once
        app.mainClock.autoAdvance = false
        notes.performTextReplacement("By the station")
        app.runOnUiThread { model.load(view, "en", id(1)) }
        await { model.data(space, id(1))?.redirect != null }
        app.mainClock.autoAdvance = true
        app.waitForIdle()

        field("Notes").assertTextContains("By the station")
    }

    @Test
    fun aSellerDeletedElsewhereIsAskedAboutAndComesBack() {
        show(seller(1, "Plant shop"))
        openSeller("Plant shop")
        field("Notes").performTextReplacement("By the station")
        save(RawRecord.read(space, "sellers",
            """{"id":"${id(1)}","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-02T00:00:00.0000000+00:00","deletedAt":"2026-12-02T00:00:00.0000000+00:00"}"""))
        val model = model()
        val view = application.collectionView.value
        app.runOnUiThread { model.load(view, "en", id(1)) }
        await { model.data(space, id(1))?.detail == null }
        app.waitForIdle()

        tap("Save changes")
        await { model.question.question != null && !model.busy }
        app.waitForIdle()
        app.onNodeWithText("Undo the deletion and save").performScrollTo().performClick()

        await { rows("sellers").singleOrNull()?.text("notes") == "By the station" }
        await { !model.busy }
        app.waitForIdle()
        assertEquals("Plant shop", rows("sellers").single().text("name"))
        assertEquals(null, model.question.question)
        waitFor("HOW THEY HAVE DONE")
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
