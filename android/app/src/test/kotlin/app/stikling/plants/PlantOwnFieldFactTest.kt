package app.stikling.plants

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.fields.FieldKind
import app.stikling.core.plants.PlantFieldValue
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantOwnFieldFactTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp", fontScale = 2f)
    fun thePlantItselfShowsTheFieldsInAboutWithoutOpeningAnything() {
        runBlocking {
            app.sync.active()
            val records = app.records.open()
            records.put("ownFields", """{"id":"${id(10)}","name":"Kilde","kind":"Text","isLink":true}""",
                """{"id":"${id(11)}","name":"Note","kind":"Text"}""",
                """{"id":"${id(12)}","name":"Vægt","kind":"Number"}""",
                """{"id":"${id(13)}","name":"Farver","kind":"Choice"}""")
            records.put("plants", """{"id":"${id(1)}","nickname":"Testbregne","ownFields":{"${id(10)}":"https://www.example.test/","54ca3e21-ec7e-418c-bace-ddbf775fd1df":"missing definition","${id(11)}":"https://plain.test","${id(12)}":"7.1250","${id(13)}":"Grøn\nHvid"}}""")
        }
        Restart(ui).show(app, listOf("plant:${id(1)}"))
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Testbregne").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        ui.onNodeWithText(ui.activity.getString(R.string.plant_page_about)).performClick()
        ui.onNodeWithText("example.test").assertHasClickAction()
        ui.onNodeWithText("https://plain.test").assertHasNoClickAction()
        ui.onNodeWithText("7,1250").assertHasNoClickAction()
        ui.onNodeWithText("Grøn, Hvid").assertHasNoClickAction()
        ui.onNodeWithText("missing definition").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rGB-w320dp-h720dp", fontScale = 2f)
    fun onlyATapOnTheShortAddressPassesTheFullAddressToTheOpener() {
        val opened = mutableListOf<String>()
        val label = "example.test/ferns/watering-log/measurements-from-a-rainy-morning?q=1"
        val address = "https://www.$label"
        val link = PlantFieldValue("Website", FieldKind.Text, address, true)
        val plain = PlantFieldValue("Note", FieldKind.Text, "https://plain.test", false)
        val invalid = PlantFieldValue("Old link", FieldKind.Text, "file:///plant", true)
        val malformed = PlantFieldValue("Incomplete", FieldKind.Text, "https:///no-host", true)
        val empty = PlantFieldValue("Empty", FieldKind.Text, " ", true)
        Restart(ui).show {
            Column {
                for (field in listOf(link, plain, invalid, malformed, empty))
                    PlantOwnFieldFact(field, field.stored) { opened += it }
            }
        }
        ui.onNodeWithText("https://plain.test").assertHasNoClickAction()
        ui.onNodeWithText("file:///plant").assertHasNoClickAction()
        ui.onNodeWithText("https:///no-host").assertHasNoClickAction()
        ui.onNodeWithText("Empty").assertDoesNotExist()
        ui.runOnIdle { assertEquals(emptyList<String>(), opened) }
        val row = ui.onNodeWithText(label)
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assertHeightIsAtLeast(48.dp)
        assertEquals(ui.activity.getString(R.string.plant_field_open_link), row.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertTrue(text.lineCount > 1)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        row.performClick()
        ui.runOnIdle { assertEquals(listOf(address), opened) }
    }
}
