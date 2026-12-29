package app.stikling.ownkinds

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import app.stikling.settle
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasNoClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.MorePage
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.account.AccountSession
import app.stikling.account.AuthServer
import app.stikling.account.Login
import app.stikling.account.SignIn
import app.stikling.account.StoredAccount
import app.stikling.account.TokenGrant
import app.stikling.account.TokenStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class OwnKindsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun careKind(n: Int, json: String) =
        RawRecord.read(space, "ownCareKinds", """{"id":"${id(n)}",$json}""")

    private fun measureKind(n: Int, json: String) =
        RawRecord.read(space, "ownMeasureKinds", """{"id":"${id(n)}",$json}""")

    private fun careLog(n: Int, json: String) =
        RawRecord.read(space, "careLogs", """{"id":"${id(n)}",$json}""")

    private fun showCare(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    KindsOfCareScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    private fun showMeasure(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    MeasurementKindsScreen(CollectionView(space), onBack = {})
                }
            }
        }
    }

    /** The care page as one who may only look, with the sheet unable to open. */
    @Composable
    private fun ViewerCareScreen() {
        val model: OwnKindsViewModel = viewModel(key = kindsOfCareViewModelKey(space), factory = OwnKindsViewModel.Factory)
        LaunchedEffect(Unit) { model.load(CollectionView(space), false) }
        KindsOfCareScreen(model, CollectionView(space), false, false, onBack = {})
    }

    private fun showCareViewer(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    ViewerCareScreen()
                }
            }
        }
    }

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
    fun careUseLinesShowWhatEachKindCountsAs() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            careKind(2, """"name":"Fed","countsAs":"Fertilised","onHistory":true"""),
            careKind(3, """"name":"Rotated","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Counts as a watering").assertIsDisplayed()
        app.onNodeWithText("Counts as a feed · On the history").assertIsDisplayed()
        app.onNodeWithText("Counts as neither").assertIsDisplayed()
    }

    @Test
    fun measureUseLinesShowTypeAndUseCount() {
        showMeasure(
            measureKind(1, """"name":"Nodes","isLength":false"""),
            measureKind(2, """"name":"Height","isLength":true"""),
        )
        waitFor("Nodes")
        app.onNodeWithText("Count · not used yet").assertIsDisplayed()
        app.onNodeWithText("Length · not used yet").assertIsDisplayed()
    }

    @Test
    fun theAlsoChangeBoxIsShownOnlyWhenCountsAsChangedOnAKindWithEntries() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            careLog(11, """"ownKindId":"${id(1)}","kind":"Rotated","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")

        // No box yet: countsAs hasn't changed
        app.onNodeWithText("Also change the 1 entry already logged", substring = true).assertDoesNotExist()

        // Pick Watering: the box appears
        app.onNodeWithText("Watering").performClick()
        waitFor("Also change the 1 entry already logged")
    }

    @Test
    fun theTypeIsLockedOnAnExistingMeasurement() {
        showMeasure(
            measureKind(1, """"name":"Nodes","isLength":false"""),
        )
        waitFor("Nodes")
        app.onNodeWithText("Nodes").performClick()
        waitFor("Change a kind")

        // The type chips are not shown; the fixed line is
        app.onNodeWithText("Measured as").assertDoesNotExist()
        app.onNodeWithText("It stays a count so the measurements already taken keep their meaning.",
            substring = true).assertIsDisplayed()
    }

    @Test
    fun theTypeCanBeChosenForANewMeasurement() {
        showMeasure()
        waitFor("No kinds of your own yet.")
        app.onNodeWithText("Add a kind").performClick()
        waitFor("Add a kind")

        app.onNodeWithText("Measured as").assertIsDisplayed()
        app.onNodeWithText("Length").assertIsDisplayed()
        app.onNodeWithText("Count").assertIsDisplayed()
    }

    @Test
    fun aNameThatIsThereShowsTheError() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("+ Add a kind of care").performClick()
        waitFor("Add a kind of care")
        app.onNode(hasSetTextAction()).performTextInput("MISTED")
        app.onNodeWithText("Add").performClick()
        waitFor("You already have Misted")
    }

    @Test
    fun cancelClosesTheSheet() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Cancel").performClick()
        waitForGone("Edit kind of care")
    }

    @Test
    fun removeAsksFirst() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Remove").performClick()
        waitFor("Remove Misted?")
        app.onNodeWithText("Entries already logged keep their name.", substring = true).assertIsDisplayed()
    }

    @Test
    fun addAndSaveAreOffWhileTheNameIsEmpty() {
        showCare()
        waitFor("No kinds of your own yet.")
        app.onNodeWithText("Add a kind of care").performClick()
        waitFor("Add a kind of care")
        // The Add button is disabled while the name is empty; typing enables it
        app.onNodeWithText("Add").assertIsNotEnabled()
        app.onNode(hasSetTextAction()).performTextInput("Misted")
        app.onNodeWithText("Add").assertIsEnabled()
    }

    @Test
    fun saveIsOffWhileTheNameIsBlank() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp")
    fun danishTextsAreShown() {
        showCare(
            careKind(1, """"name":"Sprayet","countsAs":"Watered","onHistory":true"""),
        )
        waitFor("Sprayet")
        app.onNodeWithText("Plejetyper").assertIsDisplayed()
        app.onNodeWithText("Tæller som en vanding · Vises i historikken").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp")
    fun theMeasurePageInDanish() {
        showMeasure(
            measureKind(1, """"name":"Knuder","isLength":false"""),
        )
        waitFor("Knuder")
        app.onNodeWithText("Målinger").assertIsDisplayed()
        app.onNodeWithText("Antal · ikke brugt endnu").assertIsDisplayed()
        app.onNodeWithText("Knuder").performClick()
        waitFor("Rediger type")
        app.onNodeWithText("Den er altid et antal", substring = true).assertIsDisplayed()
    }

    @Test
    fun aKindRemovedElsewhereKeepsTheSheetAnEditWithWhatWasTyped() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Misted again")

        // Another device removes the kind, and the list is read again
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(space, "ownCareKinds",
                    """{"id":"${id(1)}","name":"Misted","countsAs":null,"onHistory":false,"deletedAt":"2024-01-20T00:00:00Z"}"""),
            ))
        }
        val model = ViewModelProvider(app.activity, OwnKindsViewModel.Factory)[kindsOfCareViewModelKey(space), OwnKindsViewModel::class.java]
        model.load(CollectionView(space), false)
        app.waitUntil(10_000) {
            app.waitForIdle()
            model.data(space)?.careKinds?.none { it.id == id(1) } == true
        }

        // The sheet still edits, with what was typed, and saving asks whether the kind comes back
        app.onNodeWithText("Edit kind of care").assertIsDisplayed()
        app.onNode(hasSetTextAction()).assertTextContains("Misted again")
        app.onNodeWithText("Save").performClick()
        waitFor("This was deleted somewhere else")
        app.onNode(hasSetTextAction()).assertTextContains("Misted again")
    }

    @Test
    fun theChangedEntriesLineShowsAfterTheSheetCloses() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
            careLog(12, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-16","plantId":"${id(21)}","waterLitres":"0.5""""),
            *(2..13).map { careKind(it, """"name":"Xkind $it","countsAs":null,"onHistory":false""") }.toTypedArray(),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Neither").performClick()
        app.onNode(hasText("Also change", substring = true) and hasClickAction()).performClick()
        app.onNodeWithText("Save").performClick()

        // The line is under the list, so it is scrolled into view, and the sheet is closed
        app.waitUntil(10_000) {
            runCatching {
                app.onNodeWithText("Changed 1 of the 2 entries", substring = true).assertIsDisplayed()
            }.isSuccess
        }
        app.onNodeWithText("Edit kind of care").assertDoesNotExist()
    }

    @Test
    fun theChangedEntriesLineForOneEntry() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}","waterLitres":"0.5""""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Neither").performClick()
        app.onNode(hasText("Also change", substring = true) and hasClickAction()).performClick()
        app.onNodeWithText("Save").performClick()
        waitFor("Changed 0 of the 1 entry")
        app.onNodeWithText("Edit kind of care").assertDoesNotExist()
    }

    @Test
    fun noAlsoChangeShowsNoLine() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            careLog(11, """"ownKindId":"${id(1)}","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Neither").performClick()
        app.onNodeWithText("Save").performClick()
        waitForGone("Edit kind of care")
        app.onNodeWithText("Changed", substring = true).assertDoesNotExist()
    }

    @Test
    fun aNewNameAloneShowsNoLine() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            careLog(11, """"ownKindId":"${id(1)}","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Sprayed")
        app.onNodeWithText("Save").performClick()
        waitForGone("Edit kind of care")
        waitFor("Sprayed")
        app.onNodeWithText("Changed", substring = true).assertDoesNotExist()
    }

    @Test
    fun theAlsoChangeBoxIsNotShownForAKindWithNoEntries() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Watering").performClick()
        app.onNodeWithText("Also change", substring = true).assertDoesNotExist()
    }

    @Test
    fun aKindMadeInANewerVersionSaysSoAndCannotBeSaved() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":99,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("made with a newer version", substring = true).assertIsDisplayed()
        app.onNodeWithText("Counts as neither").assertDoesNotExist()

        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onAllNodesWithText("made with a newer version", substring = true).assertCountEquals(2)
        app.onNodeWithText("Save").assertDoesNotExist()
        app.onNodeWithText("Remove").assertIsDisplayed()
    }

    @Test
    fun aKindThatCountsAsAnUnknownWordSaysSoAndCannotBeSaved() {
        showCare(careKind(1, """"name":"Misted","countsAs":"FutureKind","onHistory":false"""))
        waitFor("Misted")
        app.onNodeWithText("made with a newer version", substring = true).assertIsDisplayed()
        app.onNodeWithText("Counts as neither").assertDoesNotExist()

        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Save").assertDoesNotExist()
        app.onNodeWithText("Remove").assertIsDisplayed()
    }

    @Test
    fun renamingCareToATakenNameShowsTheNameTakenLine() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            careKind(2, """"name":"Fed","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Fed")
        app.onNodeWithText("Save").performClick()
        waitFor("You already have a kind of care called Fed")
    }

    @Test
    fun renamingMeasureToATakenNameShowsTheNameTakenLine() {
        showMeasure(
            measureKind(1, """"name":"Nodes","isLength":true"""),
            measureKind(2, """"name":"Aerial roots","isLength":false"""),
        )
        waitFor("Nodes")
        app.onNodeWithText("Nodes").performClick()
        waitFor("Change a kind")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Aerial roots")
        app.onNodeWithText("Save").performClick()
        waitFor("There is already a kind called Aerial roots")
    }

    @Test
    fun aMeasureNameThatIsAlwaysThereShowsTheBuiltInLine() {
        showMeasure()
        waitFor("No kinds of your own yet.")
        app.onNodeWithText("Add a kind").performClick()
        waitFor("Measured as")
        app.onNode(hasSetTextAction()).performTextInput("Height")
        app.onNodeWithText("Add").performClick()
        waitFor("Height is one of the kinds that are always there")
    }

    @Test
    fun aFailedRemoveIsToldOverTheQuestionAndRetryingWorks() {
        // An onHistory this version cannot read makes the removal fail
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":"sometimes""""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Remove").performClick()
        waitFor("Remove Misted?")
        app.onNodeWithText("Remove").performClick()
        waitFor("Couldn't save that. Try again.")
        app.onNodeWithText("Remove Misted?", substring = true).assertIsDisplayed()

        // The row is readable again, so trying again works
        runBlocking {
            application.records.open().saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            ))
        }
        app.onNodeWithText("Remove").performClick()
        waitFor("No kinds of your own yet.")
    }

    @Test
    fun cancelAsksWhenSomethingWasChanged() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextInput(" again")
        app.onNodeWithText("Cancel").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        app.onNodeWithText("Edit kind of care").assertIsDisplayed()

        app.onNodeWithText("Cancel").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitForGone("Edit kind of care")
    }

    @Test
    fun cancelAsksWhenATypeWasPickedOnANewMeasureKind() {
        showMeasure()
        waitFor("No kinds of your own yet.")
        app.onNodeWithText("Add a kind").performClick()
        waitFor("Measured as")
        app.onNodeWithText("Count").performClick()
        app.onNodeWithText("Cancel").performClick()
        waitFor("Leave without saving?")
    }

    @Test
    fun rowsAreButtonsOnlyForOneWhoCanEdit() {
        showCare(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted")
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))

        showCareViewer(
            careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
        )
        waitFor("Misted")
        app.onNodeWithText("Misted").assert(hasNoClickAction())
    }

    @Test
    fun theListFollowsTheLanguageWhileTheAppIsOpen() {
        showCare(
            careKind(1, """"name":"Aa","countsAs":null,"onHistory":false"""),
            careKind(2, """"name":"Ab","countsAs":null,"onHistory":false"""),
        )
        waitFor("Aa")
        fun top(name: String) = app.onNodeWithText(name).fetchSemanticsNode().positionInRoot.y
        assertTrue(top("Aa") < top("Ab"))

        val model = ViewModelProvider(app.activity, OwnKindsViewModel.Factory)[kindsOfCareViewModelKey(space), OwnKindsViewModel::class.java]
        model.load(CollectionView(space), true)
        // Danish reads Aa as Å, which sorts after z, so Ab comes first
        app.waitUntil(10_000) { top("Ab") < top("Aa") }
    }

    private val model get() = ViewModelProvider(app.activity, OwnKindsViewModel.Factory)[kindsOfCareViewModelKey(space), OwnKindsViewModel::class.java]

    /** Counts the saves, each of which takes the pull lock once. Reads don't. */
    private class CountingStore(private val inner: RecordStore) : RecordStore by inner {
        val saves = AtomicInteger()
        val gate = CompletableDeferred<Unit>()

        override suspend fun <T> withPullLock(block: suspend () -> T): T {
            saves.incrementAndGet()
            gate.await()
            return inner.withPullLock(block)
        }
    }

    @Test
    fun aLoadThatReplacesOneStillOpeningTheStoreStillReads() {
        runBlocking {
            application.records.open().saveLocal(listOf(careKind(1, """"name":"Misted","countsAs":null,"onHistory":false""")))
        }
        app.waitUntil(10_000) { application.sync.state.value.active?.space == space }
        val opened = CompletableDeferred<Unit>()
        app.activityRule.scenario.onActivity { activity ->
            val model = ViewModelProvider(activity, OwnKindsViewModel.Factory)[kindsOfCareViewModelKey(space), OwnKindsViewModel::class.java]
            model.openStore = { opened.await(); application.records.open() }
            model.load(CollectionView(space), false)
            model.load(CollectionView(space), false)
        }
        opened.complete(Unit)
        app.waitUntil(10_000) { model.data(space) != null || model.failed }
        assertFalse(model.failed)
        assertEquals("Misted", model.data(space)!!.careKinds.single().name)
    }

    @Test
    fun aNameThatIsTooLongAlreadyCanBeShortened() {
        val long = "a".repeat(70)
        showCare(careKind(1, """"name":"$long","countsAs":null,"onHistory":false"""))
        waitFor(long)
        app.onNodeWithText(long).performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextReplacement("b".repeat(65))
        app.onNode(hasSetTextAction()).assertTextContains("b".repeat(65))
    }

    @Test
    fun aLongPasteIsCutAsABrowserCutsIt() {
        assertEquals("a".repeat(60), withinLetters("", "a".repeat(80)))
        // Pasted in the middle: what follows stays
        assertEquals("x".repeat(30) + "p".repeat(20) + "y".repeat(10),
            withinLetters("x".repeat(30) + "y".repeat(10), "x".repeat(30) + "p".repeat(50) + "y".repeat(10)))
        assertEquals("a".repeat(65), withinLetters("a".repeat(70), "a".repeat(65)))
        assertEquals("a".repeat(70), withinLetters("a".repeat(70), "a".repeat(71)))
        // A leaf takes two characters and only one is left, so it stays out whole
        assertEquals("a".repeat(59), withinLetters("a".repeat(59), "a".repeat(59) + "\uD83C\uDF3F"))
        assertEquals("a".repeat(58) + "\uD83C\uDF3F", withinLetters("a".repeat(58), "a".repeat(58) + "\uD83C\uDF3F\uD83C\uDF3F"))
    }

    @Test
    fun aFailedSaveAndTheChangedLineStayThroughATurnOfThePhone() {
        runBlocking {
            application.records.open().saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
                careKind(2, """"name":"Fed","countsAs":null,"onHistory":false"""),
                careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}","waterLitres":"0.5""""),
            ))
        }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Kinds of care").performScrollTo().performClick()
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Fed")
        app.onNodeWithText("Save").performClick()
        waitFor("You already have a kind of care called Fed")

        app.activityRule.scenario.recreate()
        app.waitForIdle()
        waitFor("You already have a kind of care called Fed")

        app.onNode(hasSetTextAction()).performTextClearance()
        app.onNode(hasSetTextAction()).performTextInput("Misted")
        app.onNodeWithText("Neither").performClick()
        app.onNode(hasText("Also change", substring = true) and hasClickAction()).performClick()
        app.onNodeWithText("Save").performClick()
        waitFor("Changed 0 of the 1 entry")

        app.activityRule.scenario.recreate()
        app.waitForIdle()
        waitFor("Changed 0 of the 1 entry")
    }

    @Test
    fun aDoubleTapSavesOnce() {
        lateinit var store: CountingStore
        runBlocking { store = CountingStore(application.records.open()) }
        app.activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity, OwnKindsViewModel.Factory)[kindsOfCareViewModelKey(space), OwnKindsViewModel::class.java].openStore = { store }
        }
        showCare()
        waitFor("No kinds of your own yet.")
        app.onNodeWithText("Add a kind of care").performClick()
        waitFor("Add a kind of care")
        app.onNode(hasSetTextAction()).performTextInput("Misted")
        app.onNodeWithText("Add").performTouchInput { down(center); up(); down(center); up() }
        app.waitForIdle()
        store.gate.complete(Unit)
        // The row's line, since the name stands in the sheet's field before anything is saved
        waitFor("Counts as neither")
        app.waitForIdle()
        assertEquals(1, store.saves.get())
        val kinds = runBlocking { application.records.open().list(space, "ownCareKinds") }
        assertEquals(1, kinds.size)
    }

    @Test
    fun turningThePhoneKeepsTheBoxes() {
        runBlocking {
            application.records.open().saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
                careLog(11, """"ownKindId":"${id(1)}","kind":"Rotated","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
            ))
        }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Kinds of care").performScrollTo().performClick()
        waitFor("Misted")
        app.onNodeWithText("Misted").performClick()
        waitFor("Edit kind of care")
        app.onNodeWithText("Watering").performClick()
        app.onNode(hasText("Also change", substring = true) and hasClickAction()).performClick()
        app.onNode(hasText("Put it on the plant's history", substring = true) and hasClickAction()).performClick()

        app.activityRule.scenario.recreate()
        app.waitForIdle()
        waitFor("Edit kind of care")
        app.onNode(hasText("Also change", substring = true) and hasClickAction()).assertIsOn()
        app.onNode(hasText("Put it on the plant's history", substring = true) and hasClickAction()).assertIsOn()
    }

    @Test
    fun moreHasNoOwnKindRowsForOneWhoCannotEdit() {
        fun showMore(role: CollectionRole) {
            app.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    StiklingTheme {
                        MorePage(
                            account = AccountSession(NoTokens, NoAuth),
                            signIn = SignIn(false, false) {},
                            sync = SyncStatus(
                                signedIn = true,
                                active = ActiveRecords(Login("synthetic"), id(98), id(97), role),
                            ),
                            refresh = {},
                            onOpen = {},
                        )
                    }
                }
            }
        }
        showMore(CollectionRole.Viewer)
        app.onNodeWithText("Kinds of care").assertDoesNotExist()
        app.onNodeWithText("Measurements").assertDoesNotExist()

        showMore(CollectionRole.Editor)
        app.onNodeWithText("Kinds of care").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Measurements").performScrollTo().assertIsDisplayed()
    }

    private object NoTokens : TokenStore {
        override fun load(): StoredAccount? = null
        override fun save(account: StoredAccount) {}
        override fun clear() {}
        override fun hasEnded() = false
        override fun markEnded(ended: Boolean) {}
    }

    private object NoAuth : AuthServer {
        override fun signInIntent(): Intent = Intent()
        override suspend fun exchange(result: Intent?): TokenGrant = error("No server in a test")
        override suspend fun refresh(refreshToken: String, onSent: () -> Unit): TokenGrant = error("No server in a test")
        override suspend fun revoke(refreshToken: String) {}
    }

    /** Scrolls far down the page, starts it over while its records are held back, and looks for the same row. */
    private fun assertKeepsItsPlace(records: List<RawRecord>, modelKey: String, content: @Composable () -> Unit) {
        runBlocking { application.records.open().saveLocal(records) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        val restart = Restart(app)
        restart.show { content() }
        fun row(n: Int) = hasText("Kind $n", substring = true)
        app.awaitNode(row(10) or row(49))
        val far = app.scrollFar(row(10), row(49))

        val gate = CompletableDeferred<Unit>()
        restart.stop()
        restart.start { owner ->
            ViewModelProvider(owner, OwnKindsViewModel.Factory)[modelKey, OwnKindsViewModel::class.java].openStore =
                { gate.await(); application.records.open() }
        }
        app.settle()
        gate.complete(Unit)

        app.assertKept(far)
    }

    @Test
    fun theKindsOfCareStayWhereTheyWereWhenThePageStartsOver() =
        assertKeepsItsPlace(
            (10..49).map { careKind(it, """"name":"Kind $it","countsAs":null,"onHistory":false""") },
            kindsOfCareViewModelKey(space),
        ) {
            KindsOfCareScreen(CollectionView(space), onBack = {})
        }

    @Test
    fun theKindsOfMeasurementStayWhereTheyWereWhenThePageStartsOver() =
        assertKeepsItsPlace(
            (10..49).map { measureKind(it, """"name":"Kind $it","isLength":false""") },
            measurementKindsViewModelKey(space),
        ) {
            MeasurementKindsScreen(CollectionView(space), onBack = {})
        }
}
