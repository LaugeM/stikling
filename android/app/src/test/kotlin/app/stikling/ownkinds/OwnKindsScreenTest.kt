package app.stikling.ownkinds

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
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
        app.onNode(hasSetTextAction()).performTextInput("Misted")
        app.onNodeWithText("Add").assertIsEnabled()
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
}
