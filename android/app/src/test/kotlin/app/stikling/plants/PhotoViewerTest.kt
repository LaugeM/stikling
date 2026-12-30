package app.stikling.plants

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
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
class PhotoViewerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val photo = RecordKey(space, "photos", id(2))
    private fun stored() = runBlocking { app.records.open().find(photo)!! }
    @After fun close() = runBlocking { app.records.close() }

    private fun waitFor(label: String) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun show(): Restart {
        runBlocking {
            app.sync.active()
            val store = app.records.open()
            store.put("plants", TodayRecords.monstera())
            store.put("photos", *listOf(2, 3).map {
                """{"id":"${id(it)}","subjectId":"${id(1)}","subjectType":"Plant","updatedAt":"2026-01-01T00:00:00Z"}"""
            }.toTypedArray())
        }
        val photos = PagePhotos(app.media, space) { false }
        val row = listOf(PlantPicture(id(2), TodayRecords.now, "Fern"), PlantPicture(id(3), null, "Leaf"))
        val text = DiaryText(app.resources, "en")
        val restart = Restart(ui)
        restart.show {
            PhotoViewer(row, id(2), "Fern", text, TodayRecords.today, photos,
                owner = RecordKey(space, "plants", id(1))) {}
        }
        waitFor("Describe photo")
        return restart
    }

    @Test fun compareAndSlideDoNotChangeThePhoto() {
        runBlocking {
            val large = TestPhotos.png(7000, 4200)
            for (n in 2..3) app.media.putFetchedPhoto(space, id(n), PhotoSize.Full, large)
        }
        show()
        val before = stored()
        ui.onNodeWithText("Compare photos").performClick()
        ui.onNodeWithText("Slide between photos").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Slide between photos").assertExists()
        ui.onNodeWithText("Show both photos").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Close photo").performClick()
        ui.onNodeWithText("Compare photos").assertExists()
        assertEquals(before, stored())
    }

    @Test fun aLabelledMarkCanBeHiddenWithoutChangingTheOriginal() {
        val image = TestPhotos.jpeg()
        runBlocking { app.media.putFetchedPhoto(space, id(2), PhotoSize.Full, image) }
        show()
        val before = stored()
        ui.onNodeWithText("Mark up photo").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("New root")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Hide marks")
        waitFor("New root")
        ui.onNodeWithText("Hide marks").performScrollTo().performClick()
        ui.onNodeWithText("New root").assertDoesNotExist()
        ui.onNodeWithText("Show marks").performScrollTo().performClick()
        waitFor("New root")
        assertEquals(before, stored())
        assertArrayEquals(image, runBlocking { app.media.photo(space, id(2), PhotoSize.Full) })
    }

    @Test fun aDraftSurvivesRotationAndAsksBeforeReplacingANewerCaption() {
        val restart = show()
        ui.onNodeWithText("Describe photo").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("New leaf")
        restart.turn()
        waitFor("New leaf")
        runBlocking {
            app.records.open().put("photos",
                """{"id":"${id(2)}","subjectId":"${id(1)}","description":"Later","future":42,"updatedAt":"2026-01-02T00:00:00Z"}""")
        }
        ui.onNodeWithText("Save").performClick()
        waitFor("Save over changes")
        assertEquals(JsonPrimitive("Later"), stored().data["description"])
        ui.onNodeWithText("Save over changes").performScrollTo().performClick()
        waitFor("Compare photos")
        assertEquals(JsonPrimitive("New leaf"), stored().data["description"])
        assertEquals(JsonPrimitive(42), stored().data["future"])
    }
}
