package app.stikling.core.care

import app.stikling.core.storage.webField
import app.stikling.core.today.TodayData
import kotlinx.serialization.json.*
import kotlin.test.*

class SitterPicksTest {
    private val id = "315e0000-0000-4000-8000-000000000001"
    private val key = SitterSubjectId(SubjectType.Plant, id)
    private val row = buildJsonObject {
        put("id", id); put("waterBy", "Bottom"); put("WaterBy", "Top"); put("futureValue", 7)
    }
    private val data = SitterData(SitterChoices(), null, TodayData(), mapOf(key to row), emptySet())

    @Test fun secondTapBackToTheOriginalOutlivesTheFirstWrite() {
        val opening = SitterSource(null, "Labels")
        val first = SitterPicks().choose("layout", opening, "Visits")
        val last = first.choose("layout", SitterSource("elsewhere", "Chart"), "Labels")
            .choose("places", SitterSource(null, "true"), "false")
        assertEquals(opening, last.items.first().before)
        val written = SitterSource("our first row", "Visits")
        val after = last.saved(first.items.single(), written)
        assertEquals(SitterPick("layout", written, "Labels"), after.items.first())
        assertEquals("places", after.items.last().field)
        assertEquals(listOf("places"), after.saved(after.items.first(), SitterSource("last row", "Labels")).items.map { it.field })
    }

    @Test fun clearingAMethodIsNotTheSameAsNoPendingChoiceAndItsReceiptRemovesIt() {
        val field = "water:$id"
        val source = assertNotNull(data.sourceFor(field))
        assertEquals("Top", source.value)
        val pending = SitterPicks().choose(field, source, null)
        val paper = data.showingChoices(pending.items.associate { it.field to it.value })
        assertEquals(JsonNull, paper.extra.getValue(key).webField("waterBy"))
        assertEquals(7, paper.extra.getValue(key).getValue("futureValue").jsonPrimitive.int)
        assertEquals("Top", data.extra.getValue(key).webField("waterBy")!!.jsonPrimitive.content)
        assertTrue(pending.saved(pending.items.single(), SitterSource("cleared", null)).items.isEmpty())
    }

    @Test fun newChoicesOverlayFreshUnrelatedFieldsWithoutBecomingStoredEdits() {
        val freshlyRead = data.copy(choices = SitterChoices(visits = null, generalNote = "Synthetic note"))
        val paper = freshlyRead.showingChoices(mapOf("places" to "false", "notes" to "false",
            "include:$id" to "false"))
        assertTrue(paper.choices.hidePlaces)
        assertTrue(paper.choices.hideNotes)
        assertEquals(listOf(id), paper.choices.leftOff)
        assertNull(paper.choices.visits)
        assertEquals("Synthetic note", paper.choices.generalNote)
        assertFalse(freshlyRead.choices.hidePlaces)
        assertFalse(freshlyRead.choices.hideNotes)
        assertTrue(freshlyRead.choices.leftOff.isEmpty())
    }
}
