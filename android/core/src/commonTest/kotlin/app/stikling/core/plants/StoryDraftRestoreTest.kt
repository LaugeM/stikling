package app.stikling.core.plants

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class StoryDraftRestoreTest {
    private val plant = "abcdef00-1234-4567-89ab-000000000001"
    private val history = "abcdef00-1234-4567-89ab-000000000002"
    private val diary = "abcdef00-1234-4567-89ab-000000000003"
    private val day = "2026-12-04"

    private suspend fun read(vararg notes: Pair<String,String>): PrintablePlantStory {
        val records = buildJsonObject {
            putJsonArray("plants") {
                addJsonObject { put("id",plant); put("nickname","Fern"); put("notes","Never print the about section") }
            }
            putJsonArray("receivedHistories") {
                addJsonObject {
                    put("id",history); put("subjectId",plant)
                    putJsonArray("items") {
                        notes.forEach { (date,text) ->
                            addJsonObject { put("kind","Note"); put("day",date); put("text",text) }
                        }
                    }
                }
            }
            putJsonArray("timeline") {
                addJsonObject {
                    put("id",diary); put("subjectId",plant); put("kind","Note"); put("text","Own diary")
                    put("occurredAt","2026-12-06T12:00:00Z")
                }
            }
        }
        val store = TodayStore(records)
        return assertNotNull(PlantHistoryPages(store,store.space,TimeZone.UTC).story(plant,"en"))
    }

    @Test fun aRestoredPrintNeverInheritsAnotherReceivedNotesTickAndKeepsTheOtherApprovals() = runTest {
        val a = day to "Only this old note"
        val b = day to "Left out by the owner"
        val c = day to "Keep the shifted note"
        val before = read(a,b,c)
        val picked = before.firstChoice().copy(words="For your window",showAbout=false)
            .toggleNote(before.notes.single { it.text == b.second }.pickId)
        val saved = Json.encodeToString(before.saveChoice(picked))
        for (after in listOf(read(b,c),read(b,c,a))) {
            val restored = after.restoreChoice(Json.decodeFromString<SavedStoryChoice>(saved))
            val paper = after.paper(restored)
            val expected = after.notes.map { it.text }.filter { it != b.second }
            assertEquals(expected, paper.notes.map { it.text })
            assertFalse(restored.notes.contains(after.notes.single { it.text == b.second }.pickId))
            assertEquals("For your window", paper.words)
            assertNull(paper.about)
            val request = StoryPrintRequest(paper) { it == after.paper(restored) }
            assertEquals(expected, assertNotNull(request.prepare { true }).paper.notes.map { it.text })
            assertTrue(request.isCurrent())
        }
    }

    @Test fun changedTextOrDateAtTheSamePositionNeedsANewChoice() = runTest {
        val picked = day to "Chosen"
        val before = read(picked)
        val saved = before.saveChoice(before.firstChoice())
        for (after in listOf(read(day to "Replacement"),read("2026-12-05" to picked.second))) {
            assertEquals(listOf("Own diary"),after.paper(after.restoreChoice(saved)).notes.map { it.text })
        }
    }

    @Test fun anAmbiguousDuplicateOrAnOldPositionOnlyReceiptCannotSelectASurvivingNote() = runTest {
        val same = day to "Identical"
        val story = read(same, same)
        val second = story.notes.filter { it.text == same.second }.last()
        val picked = story.firstChoice().copy(words = "Keep this", showAbout = false).toggleNote(second.pickId)
        val saved = story.saveChoice(picked)
        assertEquals(picked, story.restoreChoice(saved))
        val after = read(same)
        assertEquals(listOf("Own diary"), after.paper(after.restoreChoice(saved)).notes.map { it.text })
        val legacy = saved.copy(noteKeys = picked.notes)
        val safe = after.restoreChoice(legacy)
        assertTrue(safe.notes.isEmpty())
        assertFalse(safe.showAbout)
        assertEquals("Keep this", safe.words)
    }

    @Test fun longNoteTextNeverTravelsInTheSavedScreenState() = runTest {
        val text = "Private words ".repeat(6000)
        val story = read(day to text)
        val saved = Json.encodeToString(story.saveChoice(story.firstChoice()))
        assertFalse(saved.contains("Private words"))
        assertTrue(saved.length < 1000)
        val restored = story.restoreChoice(Json.decodeFromString<SavedStoryChoice>(saved))
        assertEquals(story.firstChoice(), restored)
    }
}
