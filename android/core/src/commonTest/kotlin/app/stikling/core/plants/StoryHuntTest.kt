package app.stikling.core.plants

import app.stikling.core.measurements.*
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class StoryHuntTest {
    private val plant = "abcdef00-1234-4567-89ab-000000000001"
    private val other = "abcdef00-1234-4567-89ab-000000000002"
    private val history = "abcdef00-1234-4567-89ab-000000000003"
    private val note = "abcdef00-1234-4567-89ab-000000000004"

    private suspend fun story(records: String): PrintablePlantStory {
        val store = TodayStore(Json.parseToJsonElement(records).jsonObject)
        return assertNotNull(PlantHistoryPages(store, store.space, TimeZone.UTC).story(plant, "da"))
    }

    @Test fun aDeletedParentIsNotOpenedButACuttingPhotoStillBelongsBeforeThePotUpDay() = runTest {
        val records = """{
            "plants":[{"id":"$plant","parentPlantId":"$other","fromPropagationId":"$history",
                       "origin":"Unknown","createdAt":"2025-01-03T08:30:00Z"},
                      {"id":"$other","nickname":"Deleted parent","deletedAt":"2025-02-01T10:00:00Z"}],
            "propagations":[{"id":"$history","type":"Cutting"}],
            "photos":[{"id":"$note","subjectId":"$history","subjectType":"Propagation","takenAt":"2025-01-03T23:59:00Z"},
                      {"id":"$other","subjectId":"$history","takenAt":"2025-01-04T00:00:00Z"},
                      {"id":"$plant","subjectId":"$other","takenAt":"2025-01-03T00:00:00Z"},
                      {"id":"$history","subjectId":"$plant","deletedAt":"2025-02-03T10:00:00Z"}]}"""
        val printed = story(records).let { it.paper(it.firstChoice()) }
        assertEquals(listOf(note), printed.photos.map { it.id })
        assertNull(printed.origin?.acquired)
        assertNull(printed.origin?.parent)
        val store = TodayStore(Json.parseToJsonElement(records).jsonObject)
        val family = assertNotNull(PlantHistoryPages(store, store.space, TimeZone.UTC).family(plant, "da"))
        assertTrue(family.ancestors.isEmpty())
        assertNull(family.focus.generation)
    }

    @Test fun heightAndLeafEditsUseBothDecimalSignsAndRejectBadInputInsteadOfClearing() {
        for (da in listOf(false, true)) {
            val height = MeasureField(MeasureKind.Height, null, null, true)
            val leaves = MeasureField(MeasureKind.Leaves, null, null, false)
            val held = listOf(EntryMeasure(note, MeasureKind.Height, null, null, true, JsonPrimitive(12.5)),
                EntryMeasure(note, MeasureKind.Leaves, null, null, false, JsonPrimitive(8)))
            fun read(field: MeasureField, text: String) = MeasurementForm.read(emptyList(), held,
                MeasurementForm.type(field, text, held, MeasureDraft(), false, da))
            assertEquals(if (da) "12,5" else "12.5", MeasurementForm.text(height, held, MeasureDraft(), false, da))
            for (typed in listOf("7,5", "7.5")) {
                assertEquals("7.5", read(height, typed).values.first { it.kind == MeasureKind.Height }.value.content)
                assertEquals(MeasureError.NotWhole, read(leaves, typed).errors[leaves.key])
            }
            assertEquals("7", read(leaves, "7,0").values.first { it.kind == MeasureKind.Leaves }.value.content.substringBefore('.'))
            for (typed in listOf("7,5,,", "-")) assertEquals(MeasureError.NotANumber, read(height, typed).errors[height.key])
            val cleared = read(height, "")
            assertTrue(cleared.errors.isEmpty())
            assertEquals(listOf(MeasureKind.Leaves), cleared.values.map { it.kind })
        }
    }

    @Test fun receivedNotesIgnoreNullListItemsLikeTheWebWithoutInventingAnAcquisitionDay() = runTest {
        val page = story("""{
            "plants":[{"id":"$plant","nickname":"Bregne","origin":"Unknown","acquiredOn":null}],
            "receivedHistories":[{"id":"$history","subjectId":"$plant","items":[null,
                {"day":"2025-01-01","kind":"Milestone"},null,
                {"day":"2025-01-02","kind":"Note","text":" Første blad "},null]}]}""")
        val printed = page.paper(page.firstChoice())
        assertNull(printed.origin)
        assertEquals(listOf("$history:1"), printed.notes.map { it.pickId })
        assertEquals(listOf("Første blad"), printed.notes.map { it.text })
    }

    @Test fun readingOnePlantsStoryDoesNotParseAnotherPlantsUnreadableTimeline() = runTest {
        val page = story("""{
            "plants":[{"id":"$plant","nickname":"Bregne","fromPropagationId":"$other"}],
            "propagations":[{"id":"$other","deletedAt":"2025-01-01T10:00:00Z"}],
            "timeline":[
              {"id":"$note","subjectId":"$plant","occurredAt":"2025-01-03T08:30:00Z","kind":"Note","text":"Synlig"},
              {"id":"$history","subjectId":"$other","occurredAt":"unknown","kind":"Note","text":"For en anden plante"}]}""")
        assertEquals(listOf("Synlig"), page.paper(page.firstChoice()).notes.map { it.text })
    }
}
