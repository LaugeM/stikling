package app.stikling.promises

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.model.PromiseOf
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
import app.stikling.pressBackInSheet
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app's store, counting the card's saves and holding them back while [gate] is set. */
private class HeldStore(private val inner: RecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var failsReads = false
    @Volatile var settingsGate: CompletableDeferred<Unit>? = null

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
        if (failsReads) throw IOException() else inner.list(space, kind)

    override suspend fun saveLocal(records: List<RawRecord>) {
        // The person's preference goes in a call of its own, and isn't a second promise
        if (records.any { it.key.space == MainSpaces.collection }) saves.incrementAndGet()
        gate?.await()
        if (records.any { it.key.kind == "settings" }) settingsGate?.await()
        inner.saveLocal(records)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PromisesCardTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private var held: HeldStore? = null
    private var model: PromisesViewModel? = null

    // Nothing may be left running: the scope is the whole process's, and later tests wait for it
    @After
    fun closeStore() {
        held?.gate?.complete(Unit)
        held?.settingsGate?.complete(Unit)
        // The app is still on the screen, so its timer would keep running
        application.sync.hidden()
        // A sign-in keeps a sync loop going until it is signed out of
        if (application is PromisesViewer) runBlocking { withTimeout(10_000) { application.account.signOut() } }
        try {
            val scope = checkNotNull(reminderScope.coroutineContext[Job])
            await { model?.busy != true && scope.children.none() }
        } finally {
            runBlocking { withTimeout(10_000) { application.records.close() } }
        }
    }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun plant(n: Int, more: String = "") =
        RawRecord.read(space, "plants",
            """{"id":"${id(n)}","nickname":"Fern","status":"Active","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun batch(n: Int, remaining: Int, more: String = "", name: String = "Cuttings") =
        RawRecord.read(space, "propagations",
            """{"id":"${id(n)}","nickname":"$name","stage":"Rooted","initialCount":$remaining,"pottedUpCount":0,"failedCount":0,"givenAwayCount":0,"remainingCount":$remaining,"startedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun promise(n: Int, of: String, subject: Int, to: String, state: String = "Reserved",
        count: Int? = null, price: String? = null, note: String? = null, updated: String = "2026-12-01",
        madeOn: String = "2026-12-01") =
        RawRecord.read(space, "promises",
            """{"id":"${id(n)}","of":"$of","subjectId":"${id(subject)}","to":"$to","state":"$state","madeOn":"$madeOn","count":${count?.toString() ?: "null"},"price":${price ?: "null"},"note":${note?.let { "\"$it\"" } ?: "null"},"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"${updated}T00:00:00.0000000+00:00","deletedAt":null}""")

    private fun save(vararg records: RawRecord) = runBlocking { application.records.open().saveLocal(records.toList()) }

    private fun rows(kind: String): List<JsonObject> = runBlocking { application.records.open().list(space, kind) }.map { it.data }
        .filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun string(res: Int, vararg args: Any) = app.activity.getString(res, *args)
    private fun seen(text: String) = app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** This is the main thread, so its looper is run while it waits, or no coroutine gets back to it. */
    private fun await(done: () -> Boolean) = app.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }
    private fun waitFor(text: String) = await { seen(text) }
    private fun waitForGone(text: String) = await { !seen(text) }
    private fun waitForNode(what: SemanticsMatcher) = await { app.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    /** The view model of the card shown by [show]. */
    private fun modelOf(of: PromiseOf) = ViewModelProvider(app.activity, PromisesViewModel.factory(application))[
        "promises|$of|${id(1)}|${space.id}", PromisesViewModel::class.java]

    /** Shows the card of the plant or the batch with id 1 and the given records. */
    private fun show(vararg records: RawRecord, of: PromiseOf = PromiseOf.Plant, showWhenEmpty: Boolean = true) {
        save(*records)
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        await { application.sync.state.value.active != null }
        val store = HeldStore(runBlocking { application.records.open() })
        val shown = modelOf(of)
        app.runOnUiThread { shown.openStore = { store } }
        held = store
        model = shown
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PromisesRoute(of, id(1), asksCount = of != PromiseOf.Plant, showWhenEmpty = showWhenEmpty) }
            }
        }
        await { shown.data(space, id(1)) != null }
        app.waitForIdle()
    }

    private fun field(res: Int) = app.onNode(hasSetTextAction() and hasText(string(res))).performScrollTo()
    private fun type(res: Int, text: String) = field(res).performTextReplacement(text)

    private fun button(res: Int) = hasText(string(res)) and hasClickAction()

    /** Taps a button. A sheet or a question is above the card, so its button is the last with the text. */
    private fun tap(res: Int) {
        waitForNode(button(res))
        val all = app.onAllNodes(button(res))
        all[all.fetchSemanticsNodes().size - 1].performClick()
        app.waitForIdle()
    }

    private fun tapSave() {
        app.onNode(button(R.string.plant_page_save)).performScrollTo().performClick()
        app.waitForIdle()
    }

    private fun openForm() {
        tap(R.string.promises_sellers_promises_add)
        waitForNode(hasSetTextAction() and hasText(string(R.string.promises_sellers_promises_to)))
    }

    private fun saved() {
        await { model?.busy == false }
        app.waitForIdle()
    }

    @Test
    fun aRowShowsAllItsParts() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "150", note = "For the windowsill"))
        app.onNodeWithText("Anna", substring = true).assertIsDisplayed()
        app.onNodeWithText("asked 150", substring = true).assertIsDisplayed()
        app.onNodeWithText("Reserved", substring = true).assertIsDisplayed()
        app.onNodeWithText("For the windowsill", substring = true).assertIsDisplayed()
        app.onNodeWithText("1 December", substring = true).assertIsDisplayed()
    }

    @Test
    fun theCardIsHiddenOnAPlantWithNothingPromised() {
        show(plant(1), showWhenEmpty = false)
        app.onNodeWithText("Promised and reserved").assertDoesNotExist()
    }

    @Test
    fun theCardSaysThatNothingIsPromisedYet() {
        show(plant(1))
        app.onNodeWithText("Nothing is promised yet.").assertIsDisplayed()
    }

    @Test
    fun anEmptyNameIsRefused() {
        show(plant(1))
        openForm()
        app.onNodeWithText("Write who it is promised to.").assertDoesNotExist()
        tapSave()
        waitFor("Write who it is promised to.")
        assertEquals(0, held!!.saves.get())
        assertEquals(0, rows("promises").size)
    }

    @Test
    fun moreThanWhatIsLeftIsRefusedWithTheNumberAndWhatWasTypedStays() {
        show(batch(1, remaining = 3), promise(10, "Propagation", 1, "Anna", count = 2), of = PromiseOf.Propagation)
        openForm()
        type(R.string.promises_sellers_promises_to, "Ben")
        type(R.string.promises_sellers_promises_how_many, "2")
        tapSave()
        waitFor(app.activity.resources.getQuantityString(R.plurals.promises_sellers_promises_err_only_left, 1, 1))
        field(R.string.promises_sellers_promises_to).assertTextContains("Ben")
        assertEquals(1, rows("promises").size)
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aDanishPriceWithAThousandsMarkIsSavedAsFifteenHundred() {
        show(plant(1))
        openForm()
        type(R.string.promises_sellers_promises_to, "Anna")
        type(R.string.promises_sellers_promises_price, "-5")
        tapSave()
        waitFor(string(R.string.promises_sellers_promises_err_price))
        type(R.string.promises_sellers_promises_price, "1.500")
        tapSave()
        await { rows("promises").size == 1 }
        assertEquals("1500", rows("promises").single().text("price"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aPriceNobodyTouchedIsSavedAsItWas() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "12.5"))
        tap(R.string.rooms_edit)
        field(R.string.promises_sellers_promises_price).assertTextContains("12,5")
        type(R.string.promises_sellers_promises_to, "Ben")
        tapSave()
        await { rows("promises").single().text("to") == "Ben" }
        assertEquals("12.5", rows("promises").single().text("price"))
    }

    @Test
    fun aStateFromANewerVersionOfTheAppIsPickedUntilAnotherOneIs() {
        show(plant(1), promise(10, "Plant", 1, "Anna", state = "Lent"))
        tap(R.string.rooms_edit)
        val unknown = app.onNode(hasText("Unknown") and isSelectable())
        unknown.performScrollTo().assertIsSelected()

        app.onNode(hasText("Asked") and isSelectable()).performScrollTo().performClick()
        unknown.assertIsNotSelected()
        unknown.performClick()
        unknown.assertIsSelected()
        app.onNode(hasText("Asked") and isSelectable()).performClick()
        tapSave()

        await { rows("promises").single().text("state") == "Asked" }
    }

    @Test
    fun aNameChangedElsewhereIsAskedAboutBeforeItIsSaved() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        tap(R.string.rooms_edit)
        type(R.string.promises_sellers_promises_to, "Ben")
        save(promise(10, "Plant", 1, "Carl", updated = "2026-12-02"))
        app.runOnUiThread { application.collectionView.value = CollectionView(space, revision = System.nanoTime()) }
        // The card has read the change
        waitFor("Carl")
        tapSave()
        waitFor(string(R.string.newer_title))
        waitForNode(hasText(string(R.string.newer_title)) and isFocused())
        field(R.string.promises_sellers_promises_to).assertTextContains("Ben")
        assertEquals("Carl", rows("promises").single().text("to"))
        app.onNode(hasText("Ben") and isSelectable()).performScrollTo().performClick()
        tapSave()
        await { rows("promises").single().text("to") == "Ben" }
    }

    @Test
    fun handOverWithoutTheyPaidGivesThePlantAway() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "150"))
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("Hand it over to Anna?")
        tap(R.string.promises_sellers_promises_hand_over)
        saved()
        waitForGone("Hand it over to Anna?")
        waitFor("Handed over")
        assertEquals("HandedOver", rows("promises").single().text("state"))
        assertEquals("GivenAway", rows("plants").single().text("status"))
    }

    @Test
    fun handOverWithTheyPaidSellsThePlant() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "150"))
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("They paid 150")
        app.onNode(hasText("They paid 150") and isToggleable()).performClick()
        tap(R.string.promises_sellers_promises_hand_over)
        saved()
        waitFor("Sold")
        assertEquals("Sold", rows("promises").single().text("state"))
        assertEquals("Sold", rows("plants").single().text("status"))
        assertEquals("150", rows("plants").single().text("soldPrice"))
    }

    @Test
    fun aHandOverThatOnlyPartlySavedSaysSoOnTheCard() {
        // A corm size outside what a batch takes, so saving the batch fails
        show(batch(1, remaining = 5, more = ""","cormSizeMm":300"""),
            promise(10, "Propagation", 1, "Anna", count = 2), of = PromiseOf.Propagation)
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("Hand it over to Anna?")
        tap(R.string.promises_sellers_promises_hand_over)
        saved()
        waitFor("The promise to Anna is marked handed over")
        waitFor("Handed over")
        app.onNodeWithText("The promise to Anna is marked handed over", substring = true).assertIsDisplayed()
    }

    @Test
    fun theSheetClosesWithoutWaitingForPromisesOnToday() {
        show(plant(1))
        val store = held!!
        store.settingsGate = CompletableDeferred()
        openForm()
        type(R.string.promises_sellers_promises_to, "Anna")
        tapSave()
        saved()
        val name = hasSetTextAction() and hasText(string(R.string.promises_sellers_promises_to))
        await { app.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, rows("promises").size)
        store.settingsGate!!.complete(Unit)
    }

    @Test
    fun promisesOnTodayIsStillTurnedOnWhenThePageIsLeftAtOnce() {
        show(plant(1), promise(10, "Plant", 1, "Anna", state = "Asked"))
        val there = onAPage(PromiseOf.Plant)
        val store = held!!
        store.settingsGate = CompletableDeferred()
        openForm()
        type(R.string.promises_sellers_promises_to, "Ben")
        tapSave()
        saved()

        app.runOnUiThread { there.value = false }
        waitForGone("Anna")
        app.runOnUiThread { app.activity.viewModelStore.clear() }
        store.settingsGate!!.complete(Unit)

        await {
            runBlocking { application.records.open().list(MainSpaces.person, "settings") }
                .any { it.data.text("promisesOnToday") == "true" }
        }
    }

    @Test
    fun theHandOverNoteOfCuttingsSaysTheNumberAsTheWebDoes() {
        show(batch(1, remaining = 3), promise(10, "Propagation", 1, "Anna", count = 1), of = PromiseOf.Propagation)
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("Gave some away: 1 come off")
    }

    /** Shows the card again, with a way to leave its page and come back. */
    private fun onAPage(of: PromiseOf): MutableState<Boolean> {
        val there = mutableStateOf(true)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { if (there.value) PromisesRoute(of, id(1), asksCount = of != PromiseOf.Plant, showWhenEmpty = true) }
            }
        }
        waitFor("Anna")
        return there
    }

    private fun leaveAndComeBack(there: MutableState<Boolean>, name: String) {
        app.runOnUiThread { there.value = false }
        waitForGone(name)
        app.runOnUiThread { there.value = true }
        waitFor(name)
    }

    @Test
    fun aRefusedDropIsNotStillSaidAfterLeavingThePage() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        val there = onAPage(PromiseOf.Plant)
        save(promise(10, "Plant", 1, "Carl", updated = "2026-12-02"))
        tap(R.string.promises_sellers_promises_drop)
        waitFor(string(R.string.promises_sellers_promises_err_stale))
        waitFor("Carl")

        leaveAndComeBack(there, "Carl")

        app.onNodeWithText(string(R.string.promises_sellers_promises_err_stale)).assertDoesNotExist()
    }

    @Test
    fun thePartlySavedWarningIsGoneAfterLeavingThePage() {
        show(batch(1, remaining = 5, more = ""","cormSizeMm":300"""),
            promise(10, "Propagation", 1, "Anna", count = 2), of = PromiseOf.Propagation)
        val there = onAPage(PromiseOf.Propagation)
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("Hand it over to Anna?")
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("The promise to Anna is marked handed over")
        waitForGone("Hand it over to Anna?")

        leaveAndComeBack(there, "Handed over")

        app.onNodeWithText("The promise to Anna is marked handed over", substring = true).assertDoesNotExist()
    }

    /** The propagation's card is at the end of its page, under the history and the details. */
    private fun scrollToTheCard() {
        // Beside the list on a wide screen, the page is the last thing that scrolls
        waitForNode(hasScrollToKeyAction())
        val lists = app.onAllNodes(hasScrollToKeyAction())
        lists[lists.fetchSemanticsNodes().size - 1].performScrollToKey("promises")
        app.waitForIdle()
    }

    @Test
    fun theCardOnThePropagationPageKeepsWhatIsTypedAndSaidThroughATurn() {
        save(batch(1, remaining = 5, more = ""","cormSizeMm":300,"notes":"By the window"""", name = "Monstera"),
            promise(10, "Propagation", 1, "Anna", count = 2))
        app.onNodeWithText("Propagate").performClick()
        waitFor("Monstera")
        app.onNodeWithText("Monstera").performClick()
        scrollToTheCard()
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("Hand it over to Anna?")
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("The promise to Anna is marked handed over")
        waitForGone("Hand it over to Anna?")
        // The warning made the card longer, so its button is below the screen now
        app.onNode(button(R.string.promises_sellers_promises_add)).performScrollTo()
        openForm()
        type(R.string.promises_sellers_promises_to, "Ben")
        app.waitForIdle()

        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        app.activityRule.scenario.recreate()

        val ben = hasSetTextAction() and hasText("Ben")
        waitForNode(ben)
        tapSave()
        await { rows("promises").size == 2 }
        // The turn did not count as leaving the page, so the warning is still said
        await { app.onAllNodes(hasSetTextAction() and hasText("Ben")).fetchSemanticsNodes().isEmpty() }
        scrollToTheCard()
        waitFor("The promise to Anna is marked handed over")
    }

    @Test
    fun aDoubleTapSavesOnce() {
        show(plant(1))
        openForm()
        type(R.string.promises_sellers_promises_to, "Anna")
        val store = held!!
        store.gate = CompletableDeferred()
        tapSave()
        await { store.saves.get() == 1 }
        app.onNode(button(R.string.plant_page_save)).performScrollTo().assertIsNotEnabled().performClick()
        // Past the button too, the model takes no second write
        app.runOnUiThread {
            val shown = model!!
            shown.save(shown.data(space, id(1))!!, PromiseDraft(to = "Anna").toCardDraft(danish = false), null)
        }
        store.gate!!.complete(Unit)
        saved()
        assertEquals(1, store.saves.get())
        assertEquals(1, rows("promises").size)
    }

    @Test
    fun closingAsksOnlyWhenSomethingWasChanged() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        val leave = string(R.string.plant_form_leave_title)
        val name = hasSetTextAction() and hasText(string(R.string.promises_sellers_promises_to))
        // An edit nobody typed in closes at once
        tap(R.string.rooms_edit)
        waitForNode(name)
        app.pressBackInSheet()
        await { app.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
        app.onNodeWithText(leave).assertDoesNotExist()

        openForm()
        type(R.string.promises_sellers_promises_to, "Ben")
        app.pressBackInSheet()
        waitFor(leave)
        tap(R.string.plant_form_leave_no)
        field(R.string.promises_sellers_promises_to).assertTextContains("Ben")
        app.pressBackInSheet()
        waitFor(leave)
        tap(R.string.plant_form_leave_yes)
        await { app.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, rows("promises").size)
    }

    @Test
    fun deleteAsksFirst() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        tap(R.string.plant_page_delete_yes)
        waitFor("Delete this promise?")
        app.onNodeWithText("Keep it").assertDoesNotExist()
        tap(R.string.cancel)
        waitForGone("Delete this promise?")
        assertEquals(1, rows("promises").size)
        tap(R.string.plant_page_delete_yes)
        waitFor("Delete this promise?")
        tap(R.string.plant_page_delete_yes)
        saved()
        waitFor("Nothing is promised yet.")
        assertEquals(0, rows("promises").size)
    }

    @Test
    fun theMenuOpensTheFormOnAPlantWithNoCardAndATurnKeepsWhatIsTyped() {
        save(plant(1))
        app.onNodeWithText("Plants").performClick()
        waitFor("Fern")
        app.onNodeWithText("Fern").performClick()
        val menu = hasContentDescription("More about this plant")
        waitForNode(menu)
        app.onNodeWithText("Promised and reserved").assertDoesNotExist()
        app.onNode(menu).performClick()
        waitForNode(button(R.string.breeding_nav_plant_menu))
        app.onNode(button(R.string.breeding_nav_plant_menu)).performScrollTo().performClick()
        waitForNode(button(R.string.plant_form_swap))
        app.onNode(button(R.string.plant_form_swap)).performScrollTo().performClick()
        waitFor(string(R.string.promises_sellers_promises_menu_hint))
        app.onNode(button(R.string.promises_sellers_promises_add)).performScrollTo().performClick()
        val name = hasSetTextAction() and hasText(string(R.string.promises_sellers_promises_to))
        waitForNode(name)
        type(R.string.promises_sellers_promises_to, "Anna")
        app.waitForIdle()

        // On its side the page has two columns, and the card moves to the other place
        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        app.activityRule.scenario.recreate()

        waitForNode(hasSetTextAction() and hasText("Anna"))
        tapSave()
        await { rows("promises").size == 1 }
        assertEquals("Anna", rows("promises").single().text("to"))
    }

    @Test
    fun aStateFromANewerVersionIsCalledUnknown() {
        show(plant(1), promise(10, "Plant", 1, "Anna", state = "Lent"))
        app.onNodeWithText("Unknown").assertIsDisplayed()
        app.onNodeWithText("Reserved").assertDoesNotExist()
    }

    @Test
    fun aPriceIsShownWithAtMostTwoDecimals() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "12.345"))
        app.onNodeWithText("asked 12.35", substring = true).assertIsDisplayed()
        tap(R.string.promises_sellers_promises_hand_over)
        waitFor("They paid 12.35")
    }

    @Test
    fun saveGoesToTheFirstBoxThatIsWrong() {
        show(plant(1))
        openForm()
        type(R.string.promises_sellers_promises_price, "-5")
        tapSave()
        field(R.string.promises_sellers_promises_to).assertIsFocused()
        type(R.string.promises_sellers_promises_to, "Anna")
        tapSave()
        field(R.string.promises_sellers_promises_price).assertIsFocused()
    }

    @Test
    fun anEditOfAPromiseDatedAfterTodaySaysSo() {
        show(plant(1), promise(10, "Plant", 1, "Anna", madeOn = "2099-01-01"))
        tap(R.string.rooms_edit)
        type(R.string.promises_sellers_promises_to, "Ben")
        tapSave()
        waitFor(string(R.string.promises_sellers_promises_err_future))
        assertEquals("Anna", rows("promises").single().text("to"))
    }

    @Test
    fun whatIsTypedIsKnownToTheGuardForUnsavedForms() {
        show(plant(1))
        val guard = UnsavedForms({})
        val shown = model!!
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.Plants) {
                        PromisesRoute(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true)
                    }
                }
            }
        }
        await { shown.data(space, id(1)) != null }
        val form = "promise-Plant-${id(1)}"
        openForm()
        assertFalse(guard.knows(form))
        type(R.string.promises_sellers_promises_to, "Anna")
        await { guard.knows(form) }
        tapSave()
        saved()
        await { !guard.knows(form) }
    }

    @Test
    fun theMenuSaysSoWhenThePromisesCantBeRead() {
        save(plant(1))
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        await { application.sync.state.value.active != null }
        val store = HeldStore(runBlocking { application.records.open() }).apply { failsReads = true }
        val shown = modelOf(PromiseOf.Plant)
        app.runOnUiThread { shown.openStore = { store } }
        held = store
        model = shown
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PromisesRoute(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true) }
            }
        }
        await { shown.unread }
        app.runOnUiThread { shown.requestForm() }
        val failed = string(R.string.promises_sellers_promises_load_failed)
        waitFor(failed)
        tap(android.R.string.ok)
        waitForGone(failed)
        assertFalse(shown.formRequested)

        // Read again later, the card comes and no form pops up
        store.failsReads = false
        app.runOnUiThread { application.collectionView.value = CollectionView(space, revision = System.nanoTime()) }
        waitFor("Nothing is promised yet.")
        app.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theDanishCardShowsDanishTexts() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        waitFor("Lovet og reserveret")
        app.onNodeWithText("Reserveret", substring = true).assertIsDisplayed()
        app.onNodeWithText("Aflever", substring = true).assertIsDisplayed()
        app.onNodeWithText("Opgiv", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(application = PromisesViewer::class)
    fun aViewerSeesNoButtons() {
        await { application.sync.state.value.active?.role == CollectionRole.Viewer }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PromisesRoute(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true) }
            }
        }
        waitFor("Promised and reserved")
        app.onNodeWithText("Anna", substring = true).assertIsDisplayed()
        app.onNodeWithText("Hand over").assertDoesNotExist()
        app.onNodeWithText("Drop").assertDoesNotExist()
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Delete").assertDoesNotExist()
        app.onNodeWithText("Promise to someone").assertDoesNotExist()
    }

    @Test
    fun aDraftSurvivesProcessRestorationAndClearsOnSpaceSwitch() {
        save(plant(1))
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        await { application.sync.state.value.active != null }
        val restart = Restart(app)
        restart.show {
            PromisesRoute(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true)
        }
        waitFor("Nothing is promised yet.")
        openForm()
        type(R.string.promises_sellers_promises_to, "Anna")
        field(R.string.promises_sellers_promises_to).assertTextContains("Anna")

        // Process restoration keeps the open sheet and draft for the same space
        restart.stop()
        restart.start()
        waitForNode(hasSetTextAction() and hasText(string(R.string.promises_sellers_promises_to)))
        field(R.string.promises_sellers_promises_to).assertTextContains("Anna")

        // Switching to a different collection space and back drops the sheet and draft
        val other = RecordSpace(RecordOwner.Collection, "other-collection")
        app.runOnUiThread {
            application.collectionView.value = CollectionView(other, revision = System.nanoTime())
        }
        waitForGone("Anna")
        app.runOnUiThread {
            application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        }
        waitFor("Nothing is promised yet.")
        app.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}

/** Signed in and offline, in a collection the person may only look at. */
internal class PromisesViewer : StiklingApplication() {
    private val person = "abcdef00-1234-4567-89ab-000000000002"
    private val collection = "abcdef00-1234-4567-89ab-000000000003"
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
                record("plants", 1, """"nickname":"Fern","status":"Active","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null"""),
                record("promises", 10, """"of":"Plant","subjectId":"abcdef00-1234-4567-89ab-000000000001","to":"Anna","state":"Reserved","madeOn":"2026-12-01","count":null,"price":null,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null"""),
            ))
        }
        super.onCreate()
    }
}
