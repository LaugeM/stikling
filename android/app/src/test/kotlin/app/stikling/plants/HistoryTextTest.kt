package app.stikling.plants

import app.stikling.core.care.TimelineKind
import app.stikling.core.model.TimelineEvent
import app.stikling.propagations.PropagationText
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the plant and propagation histories show in Danish, against the web's own examples. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK")
class HistoryTextTest {
    private val folder = checkNotNull(System.getenv("STIKLING_GOLDEN_VECTORS")) { "Run the tests through Gradle." }
    private val cases = Json.parseToJsonElement(File(folder, "history-text.json").readText()).jsonObject.getValue("cases").jsonArray

    @Test
    fun oldAndNewEntriesReadAsOnTheWeb() {
        val resources = RuntimeEnvironment.getApplication().resources
        val plants = DiaryText(resources, "da")
        val propagations = PropagationText(resources)
        val wrong = mutableListOf<String>()
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val text = input.getValue("text").jsonPrimitive.content
            val kind = TimelineKind.valueOf(input.getValue("kind").jsonPrimitive.content)
            val event = input.getValue("event").jsonPrimitive.contentOrNull?.let(TimelineEvent::valueOf)
            val lines = input.getValue("lines").jsonArray.map { it.jsonObject }
            val expected = case.getValue("expected").jsonObject.getValue("da").jsonPrimitive.content
            for ((where, shown) in listOf(
                "plant" to plants.lines(text, lines, kind, event),
                "propagation" to propagations.lines(text, lines, kind, event),
            )) {
                if (shown != expected) wrong += "${case.getValue("name").jsonPrimitive.content} ($where): $shown, not $expected"
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    @Config(qualifiers = "en-rGB")
    fun inEnglishTheSavedTextStandsUnlessLengthsAreInInches() {
        val resources = RuntimeEnvironment.getApplication().resources
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val text = input.getValue("text").jsonPrimitive.content
            val kind = TimelineKind.valueOf(input.getValue("kind").jsonPrimitive.content)
            val event = input.getValue("event").jsonPrimitive.contentOrNull?.let(TimelineEvent::valueOf)
            val lines = input.getValue("lines").jsonArray.map { it.jsonObject }
            val expected = case.getValue("expected").jsonObject.getValue("en").jsonPrimitive.content
            assertEquals(expected, DiaryText(resources, "en").lines(text, lines, kind, event))
        }

        val corm = Json.parseToJsonElement(
            """{"key":"CormSize","args":[{"text":null,"enum":null,"enums":null,"number":12.5,"day":null}]}""",
        ).jsonObject
        val inches = DiaryText(resources, "en", inches = true)
        assertEquals("Corm size: 0.49 in", inches.lines("Corm size: 12.5 mm", listOf(corm), TimelineKind.Change))
        // Without its lines there is only the saved text, which keeps the lengths it was written with
        assertEquals("Corm size: 12.5 mm", inches.lines("Corm size: 12.5 mm", emptyList(), TimelineKind.Change))
    }
}
