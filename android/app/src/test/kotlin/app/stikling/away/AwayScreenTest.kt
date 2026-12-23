package app.stikling.away

import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.AwayKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import androidx.lifecycle.ViewModelProvider
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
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
class AwayScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val view = CollectionView(space)
    private val fixedNow = Instant.parse("2025-06-15T12:00:00Z")

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun stretch(n: Int, json: String) =
        RawRecord.read(space, "awayStretches", """{"id":"${id(n)}",$json}""")

    private fun model(): AwayViewModel {
        val model = ViewModelProvider(app.activity, AwayViewModel.Factory)[AwayViewModel::class.java]
        model.clock = object : Clock {
            override fun now() = fixedNow
        }
        model.zone = TimeZone.UTC
        return model
    }

    private fun show(model: AwayViewModel, vararg records: RawRecord, active: ActiveRecords = ActiveRecords()) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        // The sign-in is read async, and load does nothing until a collection is open
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    LaunchedEffect(view) { model.load(view) }
                    AwayScreen(application, model, view, active, onBack = {})
                }
            }
        }
        waitForData(model)
    }

    /** The main looper is paused under Robolectric, and only a semantics query idles it. */
    private fun pump() {
        app.onAllNodes(isRoot()).fetchSemanticsNodes()
    }

    private fun waitForData(model: AwayViewModel) {
        app.waitUntil(10_000) {
            pump()
            model.data(space) != null || model.failed
        }
        app.waitForIdle()
    }

    private fun stretches(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "awayStretches") }.map { it.data }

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

    private fun tap(text: String, scroll: Boolean = false) {
        waitFor(text)
        val node = app.onNodeWithText(text)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun turn() {
        app.activityRule.scenario.recreate()
        app.waitForIdle()
    }

    @Test
    fun theCardsShowOnNowAndComingUp() {
        val model = model()
        show(
            model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            stretch(2, """"from":"2025-07-01","until":"2025-07-08","kind":"Quiet""""),
            stretch(3, """"from":"2025-05-01","until":"2025-05-08","kind":"Away""""),
        )

        waitFor("on now")
        assertEquals(1, app.onAllNodesWithText("· on now", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, app.onAllNodesWithText("· coming up", substring = true).fetchSemanticsNodes().size)
        assertEquals(2, app.onAllNodesWithText("Away").fetchSemanticsNodes().size)
        app.onNodeWithText("Quiet time").assertIsDisplayed()
    }

    @Test
    fun aNewTripHasTheDaysFollowingEachOther() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")

        // Leaving is today and Back on follows a week on
        app.onNodeWithText("15 Jun 2025", substring = true).assertIsDisplayed()
        app.onNodeWithText("22 Jun 2025", substring = true).assertIsDisplayed()

        // Leaving moved: Back on follows while nobody has picked it
        model.update { it.withFrom(LocalDate(2025, 7, 1)) }
        waitFor("8 Jul 2025")
        waitForGone("22 Jun 2025")

        // Picked themselves: Back on stays when Leaving moves
        model.update { it.copy(until = LocalDate(2025, 7, 20), untilTouched = true) }
        model.update { it.withFrom(LocalDate(2025, 7, 5)) }
        waitFor("20 Jul 2025")
        waitForGone("12 Jul 2025")
    }

    @Test
    fun quietTimeForAMonthFrom31January() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")
        model.update { it.copy(kind = AwayKind.Quiet, from = LocalDate(2025, 1, 31)) }
        model.update { it.copy(length = QuietLength.Month) }

        // A month from 31 January is 28 February, as C#'s AddMonths(1) gives it
        waitFor("28 February")
        app.onNodeWithText("A month").assertIsSelected()
    }

    @Test
    fun theErrorWhenTheEndIsNotAfterTheStart() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")
        model.update { it.copy(until = it.from) }
        pump()

        app.onNodeWithText("Save").performClick()
        waitFor("Back on has to be after you leave.")
        assertEquals(0, stretches().size)

        model.update { it.copy(kind = AwayKind.Quiet, length = QuietLength.Date) }
        pump()
        app.onNodeWithText("Save").performClick()
        waitFor("The end has to be after the start.")
        assertEquals(0, stretches().size)
    }

    @Test
    fun backAsksBeforeDroppingChanges() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")

        app.onNodeWithText("Quiet time").performClick()
        pump()
        app.onNodeWithText("Back").performClick()
        waitFor("Leave without saving?")

        // Keep editing keeps the form
        app.onNodeWithText("Keep editing").performClick()
        waitFor("Add away or quiet time")

        // Leaving drops the changes and shows the list
        app.onNodeWithText("Back").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("Nothing planned")
        assertEquals(null, model.draft)
    }

    @Test
    fun aDoubleTapSavesOnce() {
        val model = model()
        show(model)

        // The Save button writes the stretch and closes the form
        model.openNew()
        waitFor("Add away or quiet time")
        app.onNodeWithText("Save").performClick()
        waitFor("on now")
        assertEquals(1, stretches().size)
        assertEquals(null, model.draft)

        // Two taps on the same turn: the looper cannot run in between, so the second
        // finds the first save still running and does nothing
        model.openNew()
        waitFor("Add away or quiet time")
        model.save(view)
        model.save(view)
        waitForGone("Add away or quiet time")
        pump()

        assertEquals(2, stretches().size)
        assertEquals(true, stretches().all { it.text("from") == "2025-06-15" && it.text("until") == "2025-06-22" })
        assertEquals(null, model.draft)
    }

    @Test
    fun deleteAsks() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))
        waitFor("on now")

        app.onNodeWithText("Away").performClick()
        waitFor("Away or quiet time")
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this?")
        app.onNodeWithText("Delete this? Today goes back to asking for things on these days.", substring = true)
            .assertIsDisplayed()

        // Cancel keeps the stretch
        app.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        waitFor("Away or quiet time")
        assertEquals(null, stretches().single().text("deletedAt"))

        // Delete asks once more and then deletes
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this?")
        app.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        waitFor("Nothing planned")
        assertEquals(1, stretches().size)
        assertEquals(true, stretches().single().text("deletedAt") != null)
    }

    @Test
    fun aViewerSeesNoAddAndNoTapOnACard() {
        val model = model()
        show(
            model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            active = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer),
        )

        waitFor("on now")
        app.onNodeWithText("Add").assertDoesNotExist()
        app.onNodeWithText("Away").assertHasNoClickAction()
        // The back list's length is a personal setting, so it is offered to a viewer too
        app.onNodeWithText("All").assertIsDisplayed()
    }

    @Test
    fun aTurnedPhoneKeepsTheChoices() {
        tap("More")
        tap("Away and quiet time", scroll = true)
        tap("Add")
        tap("Quiet time")
        tap("2 weeks", scroll = true)

        turn()

        waitFor("Quiet time")
        app.onNodeWithText("Quiet time").performScrollTo().assertIsSelected()
        app.onNodeWithText("2 weeks").performScrollTo().assertIsSelected()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishListAndForm() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))

        waitFor("Ude og pause")
        app.onNodeWithText("· i gang", substring = true).assertIsDisplayed()
        app.onNodeWithText("Ude").assertIsDisplayed()
        app.onNodeWithText("Alle").assertIsDisplayed()

        model.openNew()
        waitFor("Tilføj ude eller pause")
        app.onNodeWithText("Afrejse").assertIsDisplayed()
        // "Tilbage" is both the Back button and the Back on label
        assertEquals(2, app.onAllNodesWithText("Tilbage").fetchSemanticsNodes().size)
        app.onNodeWithText("Gem").assertIsDisplayed()
        app.onNodeWithText("Pause").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishQuietTimeForAMonthFrom31January() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Tilføj ude eller pause")
        model.update { it.copy(kind = AwayKind.Quiet, from = LocalDate(2025, 1, 31)) }
        model.update { it.copy(length = QuietLength.Month) }

        waitFor("februar")
        app.onNodeWithText("En måned").assertIsSelected()
    }
}
