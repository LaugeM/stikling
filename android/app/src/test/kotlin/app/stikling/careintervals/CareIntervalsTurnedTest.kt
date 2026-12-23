package app.stikling.careintervals

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.RecordKinds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Turning the phone in the real app, with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CareIntervalsTurnedTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(text: String) {
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String, scroll: Boolean = false) {
        waitFor(text)
        val node = app.onNodeWithText(text)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun field(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    private fun notes() = app.onNodeWithContentDescription("Notes")

    private fun turn() {
        app.activityRule.scenario.recreate()
        app.waitForIdle()
    }

    @Test
    fun whatIsTypedAndPickedStaysWhenThePhoneIsTurned() {
        tap("More")
        tap("Care intervals", scroll = true)
        tap("Add an interval")
        tap("Pruned", scroll = true)
        field("Every").performScrollTo().performTextReplacement("5")
        notes().performScrollTo().performTextInput("Keep after turning")

        turn()

        app.waitUntil(10_000) { app.onAllNodesWithText("Keep after turning").fetchSemanticsNodes().isNotEmpty() }
        notes().performScrollTo().assertTextContains("Keep after turning")
        field("Every").performScrollTo().assertTextContains("5")
        app.onNodeWithText("Pruned").performScrollTo().assertIsSelected()

        // Save and read it back from the app's own database
        tap("All plants", scroll = true)
        tap("Add interval", scroll = true)
        waitFor("Every 5 weeks · All plants (0)")
        turn()
        waitFor("Every 5 weeks · All plants (0)")
    }

    @Test
    fun loggingFromTodaySavesQueuesAndStaysDoneUntilItIsUndone() {
        val application = app.activity.application as StiklingApplication
        val space = MainSpaces.collection
        val store = runBlocking { application.records.open() }
        fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
        val old = "2020-01-01T10:00:00Z"
        runBlocking {
            store.saveLocal(
                listOf(
                    "plants" to """{"id":"${id(1)}","nickname":"Fern","createdAt":"$old"}""",
                    "plants" to """{"id":"${id(2)}","nickname":"Fig","createdAt":"$old"}""",
                    "careIntervals" to """{"id":"${id(60)}","kind":"Pruned","every":2,"unit":"Weeks",""" +
                        """"scope":"Everywhere","startsOn":"2020-01-01","createdAt":"$old"}""",
                ).map { (kind, json) -> RawRecord.read(space, kind, json) },
            )
        }
        fun logs() = runBlocking { store.list(space, RecordKinds.careLogs.name) }
        fun live() = logs().count { it.data["deletedAt"].let { at -> at == null || at is JsonNull } }
        turn()

        tap("Done for all", scroll = false)
        waitFor("Done for 2 plants")
        // The reload that saving starts must leave the card done, and so must turning the phone
        turn()
        waitFor("Done for 2 plants")
        assertEquals(2, live())
        val queued = runBlocking { store.pending(space, setOf(RecordKinds.careLogs.name), 10, null) }
        assertEquals(2, queued.size)

        tap("Undo")
        app.waitUntil(10_000) { live() == 0 }
        waitFor("Done for all")
    }
}
