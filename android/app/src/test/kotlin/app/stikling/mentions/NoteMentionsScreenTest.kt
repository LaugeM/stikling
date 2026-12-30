package app.stikling.mentions

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.storage.*
import app.stikling.core.today.Mentions
import app.stikling.core.timeline.MentionTarget
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Both actual note sheets, SQLite, inline links, and the card on the destination page. No account or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w400dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteMentionsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun raw(kind: String, n: Int, fields: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    private fun seed(vararg extra: RawRecord) = runBlocking {
        app.records.open().saveLocal(listOf(
            raw("plants", 1, """"nickname":"Window fern""""),
            raw("plants", 2, """"nickname":"Hoya red""""),
            raw("propagations", 3, """"nickname":"Baby mint","startedOn":"2026-03-01","initialCount":1"""),
        ) + extra)
        app.collectionView.value = CollectionView(revision = 1)
    }
    private fun notes() = runBlocking { app.records.open().list(space, "timeline") }
    private fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction() and isEnabled()
        waitFor(button)
        // The buttons under the page and in a menu don't scroll.
        runCatching { ui.onNode(button).performScrollTo() }
        ui.onNode(button).performClick()
    }
    private fun name(query: String, expected: String) {
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput(query)
        tap(expected)
    }
    private fun scroll(text: String) {
        val list = hasScrollToIndexAction()
        waitFor(list)
        // The growing and mention cards read their own records after the profile's list is ready.
        ui.waitUntil(15_000) { runCatching { ui.onNode(list).performScrollToNode(hasText(text)) }.isSuccess }
    }
    @After fun close() = runBlocking { app.records.close() }

    @Test fun twoPickedPlantsInACuttingNoteOpenTheRightPageAndLinkBackToTheCutting() {
        seed(raw("floweringMarks", 40, """"plantId":"${id(1)}","stage":"InFlower","on":"${java.time.LocalDate.now()}""""))
        ui.onNodeWithText("Propagate").performClick()
        tap("Baby mint")
        tap("Note")
        name("Beside @ho", "Hoya red")
        name("and @win", "Window fern")
        // Two taps delivered before recomposition must still produce only this single row.
        ui.onNode(hasText("Add note") and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick) { save ->
            save(); save()
        }
        val words = "Beside @Hoya red and @Window fern"
        ui.waitUntil(15_000) { notes().any { it.data.webField("text")?.jsonPrimitive?.content == words } }
        assertEquals(listOf(id(2), id(1)), Mentions.stored(notes().single().data).map { MentionTarget.read(it)?.id })
        scroll(words)
        // Tap the second link, *not* the note as a whole; the first plant is a different destination.
        val paragraph = ui.onNodeWithText(words, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.waitUntil(15_000) {
            layouts.clear()
            paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            layouts.single().layoutInput.text.getLinkAnnotations(0, words.length).size == 2
        }
        val point = layouts.single().getBoundingBox(words.indexOf("@Window") + 2).center
        paragraph.performTouchInput { click(point) }
        waitFor(hasText("Window fern"))
        // These links travel through the same PlantLinks. Opening one and backing out must not drop the other.
        val calendar = app.getString(R.string.growing_see_calendar)
        scroll(calendar)
        tap(calendar)
        waitFor(hasText(app.getString(R.string.week_flowering_flowering_in_flower_now)))
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        scroll("Mentioned in")
        scroll(words)
        tap(words)
        waitFor(hasText("Baby mint"))
        scroll(words)
        ui.onNodeWithText(words).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun aLongDanishPickerNameWrapsAndCanBeSavedFromThePlantPage() {
        val longName = "Åkanden fra det store sydvendte vindue ved køkkenbordet"
        seed(raw("plants", 7, """"nickname":"$longName""""))
        Restart(ui).show(app, listOf("plant:${id(1)}"))
        val note = app.getString(R.string.plant_page_note)
        tap(note)
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Sammen med @åk")
        val choice = hasText(longName) and hasClickAction()
        waitFor(choice)
        ui.onNode(choice).performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(longName, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue(text.lineCount > 1)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        tap(longName)
        tap(app.getString(R.string.plant_page_note_save))
        ui.waitUntil(15_000) { notes().size == 1 }
        val row = notes().single().data
        assertEquals("Sammen med @$longName", row.webField("text")?.jsonPrimitive?.content)
        assertEquals(id(7), Mentions.stored(row).single().let(MentionTarget::read)?.id)
    }

    @Test fun aPlantCorrectionKeepsUnknownLinksAcrossATurnAndRestartAndCanAddACutting() {
        val before = "@Absent and @Removed"
        val absent = """{"Kind":"Plant","Name":"Absent","ID":"${id(8)}","future":[4]}"""
        val removed = """{"kind":"Plant","name":"Removed","id":"${id(9)}"}"""
        seed(raw("plants", 9, """"deletedAt":"2026-03-02T00:00:00Z""""),
            raw("timeline", 4, """"kind":"Note","subjectType":"Plant","subjectId":"${id(1)}","text":"$before",
                "occurredAt":"2026-03-01T10:00:00Z","mentions":[$absent,$removed],"future":27"""))
        val restart = Restart(ui)
        restart.show(app, listOf("plant:${id(1)}"))
        scroll(before)
        val more = hasContentDescription("Note. More about this entry")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(more)
        ui.onNode(more).performClick()
        tap("Correct entry")
        name(" plus @baby", "Baby mint")
        restart.turn()
        restart.now()
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).assertTextContains("$before plus @Baby mint", substring = true)
        tap("Save")
        ui.waitUntil(15_000) { notes().single().data.webField("text")?.jsonPrimitive?.content == "$before plus @Baby mint" }
        val data = notes().single().data
        val kept = Mentions.stored(data)
        assertEquals(listOf(id(8),id(9),id(3)), kept.map { MentionTarget.read(it)?.id })
        assertEquals("[4]", kept[0]["future"].toString())
        assertEquals("27",data["future"].toString())
        val words = "$before plus @Baby mint"
        scroll(words)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.waitUntil(15_000) {
            layouts.clear()
            ui.onNodeWithText(words, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            layouts.single().layoutInput.text.getLinkAnnotations(0, words.length).isNotEmpty()
        }
        val one = layouts.single().layoutInput.text.getLinkAnnotations(0, words.length).single()
        assertEquals("@Baby mint", words.substring(one.start, one.end))
    }
}
