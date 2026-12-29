package app.stikling.core.plants

import app.stikling.core.measurements.*
import app.stikling.core.today.TodayStore
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.*

class OutputStoryHuntTest {
    private val day = LocalDate(2026, 12, 4)
    private val photos = listOf(StoryPhoto("chosen", day), StoryPhoto("left-out", day))
    private val note = StoryNote("note", day, "A private note")
    private val story = PrintablePlantStory(StoryIdentity("plant","Fern",null,null,null,"Active",false,false,null),
        null, StoryOrigin("Unknown",null,null,null,null,null,null), StoryGiven(emptyList(),0,0,0,0),
        emptyList(), photos, listOf(note), null)
    private val picked = story.firstChoice().togglePhoto("left-out")

    @Test fun aLongPhotoStoryGivesTheLazyPreviewOneRowAtATimeWithoutDroppingOrRepeatingPhotos() {
        val photos = (1..602).map { StoryPhoto(it.toString(), day) }
        val long = story.copy(photos = photos)
        val paper = long.paper(long.choosePhotos(picked, true))
        assertEquals(201, paper.photoBlocks.size)
        assertTrue(paper.photoBlocks.all { it.size in 1..paper.photoColumns })
        assertEquals(2, paper.photoBlocks.last().size)
        assertEquals(photos, paper.photoBlocks.flatten())
        assertTrue(paper.copy(photos = emptyList()).photoBlocks.isEmpty())
    }

    @Test fun changingASelectionWhileAnImageLoadsNeverHandsOffTheOldNote() = runTest {
        var choice = picked
        val checked = mutableListOf<String>()
        val request = StoryPrintRequest(story.paper(choice)) { it == story.paper(choice) }
        val printed = request.prepare { photo ->
            checked += photo
            choice = choice.copy(showNotes = false)
            true
        }
        assertNull(printed, "No handoff of the previous paper after Notes was unticked")
        assertEquals(listOf("chosen"), checked)
        val again = StoryPrintRequest(story.paper(choice)) { it == story.paper(choice) }.prepare { true }
        assertTrue(assertNotNull(again).paper.notes.isEmpty())
        assertEquals(listOf("chosen"), again.paper.photos.map { it.id })
    }

    @Test fun supersededPreparationStopsBeforeFetchingTheRestOfALongStory() = runTest {
        val all = story.firstChoice()
        var live = all
        val read = mutableListOf<String>()
        val request = StoryPrintRequest(story.paper(all), { all == live }) { true }
        assertNull(request.prepare { id ->
            read += id
            live = all.copy(showPhotos = false)
            true
        })
        assertEquals(listOf("chosen"), read)
    }

    @Test fun refreshingTheDraftNeverSelectsAnotherReceivedNoteAtTheSameIndex() {
        val old = picked.copy(words = "Keep these words", showOrigin = false)
        val changed = story.copy(photos = story.photos.drop(1), notes = listOf(note.copy(text = "Not reviewed")))
        val kept = story.keepReviewedChoices(old, changed)
        assertEquals(old.words, kept.words)
        assertFalse(kept.showOrigin)
        assertTrue(kept.photos.isEmpty())
        assertTrue(kept.notes.isEmpty())
        assertEquals(old, story.keepReviewedChoices(old, story))
    }

    @Test fun aPhotoMovedOrRemovedWhilePreparingIsNotPrintedFromItsRemainingBytes() = runTest {
        var current = story
        val request = StoryPrintRequest(story.paper(picked)) { it == current.paper(picked) }
        val printed = request.prepare {
            current = current.copy(photos = current.photos.filterNot { it.id == "chosen" })
            true // The file is still local and decodable.
        }
        assertNull(printed)
        assertFalse(request.isCurrent())
    }

    @Test fun thePdfRecheckRejectsMovedDeletedAndReferencePhotosEvenWithCachedBytes() = runTest {
        val subject = "abcdef00-1234-4567-89ab-000000000101"
        val other = "abcdef00-1234-4567-89ab-000000000102"
        val photo = "abcdef00-1234-4567-89ab-000000000103"
        val stored = """{"id":"$photo","subjectId":"$subject","takenAt":"2026-12-04T12:00:00Z"}"""
        var row = stored
        suspend fun load(): PrintablePlantStory {
            val records = """{"plants":[{"id":"$subject","nickname":"Fern"}],"photos":[$row]}"""
            val store = TodayStore(Json.parseToJsonElement(records).jsonObject)
            return assertNotNull(PlantHistoryPages(store,store.space,TimeZone.UTC).story(subject,"en"))
        }
        val opened = load()
        val picked = opened.firstChoice()
        val request = StoryPrintRequest(opened.paper(picked)) { it == load().paper(picked) }
        val prepared = assertNotNull(request.prepare { true })
        assertEquals(listOf(photo), prepared.paper.photos.map { it.id })
        for (next in listOf(stored.replace(subject, other),
            stored.dropLast(1) + ""","deletedAt":"2026-12-05T10:00:00Z"}""",
            stored.dropLast(1) + ""","isReference":true}""", "")) {
            row = next
            assertFalse(request.isCurrent())
        }
        row = stored
        assertTrue(request.isCurrent())
    }

    @Test fun theTopmostOfTwoMeasurementsOnTheSameDayOpensEvenWhenTheOlderPointHasNoDiaryRow() {
        for (old in listOf("earlier", null)) {
            val chart = GrowthChart("Height", "7,5 cm", "Growth", listOf(
                GrowthChartPoint(10.0,90.0,false,"First","first"),
                GrowthChartPoint(290.0,10.0,false,"Same morning",old),
                GrowthChartPoint(290.0,10.0,true,"Same afternoon","afternoon")
            ), emptyList(),emptyList(),emptyList())
            assertEquals("afternoon", chart.entryAt(24f) { x,y -> kotlin.math.hypot(290-x,10-y).toFloat() })
        }
    }
}
