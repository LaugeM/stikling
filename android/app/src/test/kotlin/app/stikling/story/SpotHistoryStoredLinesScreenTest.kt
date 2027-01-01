package app.stikling.story

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.awaitUiSignal
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpotHistoryStoredLinesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "c2070000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun noon(day: Int) = LocalDate.of(2026, 3, day).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()

    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        ui.awaitNode(button)
        ui.onNode(button).performScrollTo().performClick()
    }

    @After fun close() = runBlocking { app.records.close() }

    @Test
    fun fromRoomsAPastResidentStillOpensWithTheRightDatesAndBackPath() {
        val application = app
        val space = MainSpaces.collection
        ui.awaitUiSignal("Signed-out collection is open", 15_000) { application.sync.state.value.active?.space == space }
        fun row(kind: String, n: Int, fields: String) = RawRecord.read(space, kind,
            """{"id":"${id(n)}","createdAt":"2026-03-01T12:00:00Z",$fields}""")
        runBlocking {
            application.records.open().saveLocal(listOf(
                row("places", 1, """"name":"Reading room""""),
                row("places", 2, """"name":"Kitchen""""),
                row("plants", 3, """"nickname":"Amber fern","placeId":"${id(2)}""""),
                row("timeline", 4, """
                    "subjectType":"Plant","subjectId":"${id(3)}","kind":"Change","occurredAt":"${noon(3)}",
                    "lines":[null,{"key":"PlacedIn","args":[{"text":"Reading room"}]}]"""),
                row("timeline", 5, """
                    "subjectType":"Plant","subjectId":"${id(3)}","kind":"Change","occurredAt":"${noon(7)}",
                    "lines":[{"key":"MovedFromTo","args":[{"text":"Reading room"},{"text":"Kitchen"}]},null]"""),
            ))
        }

        ui.onNodeWithText("More").performClick()
        tap("Rooms")
        tap("Reading room")
        val roomMenu = hasContentDescription("More about Reading room")
        ui.awaitNode(roomMenu)
        ui.onNode(roomMenu).performClick()
        tap("What has lived here")
        ui.awaitNode(hasText("What has lived in Reading room"))
        ui.onNodeWithText("Moved on").assertExists()
        ui.onNodeWithText("3 Mar 2026 to 7 Mar 2026", substring = true).assertTextContains("4 days", substring = true)
        tap("Amber fern")
        ui.awaitNode(hasContentDescription("More about this plant"))
        ui.awaitNode(hasText("Amber fern"))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.awaitNode(hasText("What has lived in Reading room"))
        tap("Reading room")
        ui.awaitNode(roomMenu)
    }
}
