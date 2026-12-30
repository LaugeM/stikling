package app.stikling.plants

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.stikling.core.photos.PhotoAction
import app.stikling.core.photos.PhotoMark
import app.stikling.core.timeline.HistoryMarkupShape
import app.stikling.core.timeline.MarkPoints
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.WindowCompat
import app.stikling.MainActivity
import app.stikling.R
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
import org.robolectric.shadows.ShadowDialog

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

    @Test fun renderedArrowHasWingsAtTheFirstPointRatherThanAtTheTail() {
        val arrow = PhotoMark(id(4), HistoryMarkupShape.Arrow, MarkPoints(.25, .5, .75, .5), null, "")
        Restart(ui).show {
            Box(Modifier.size(200.dp, 96.dp).background(Color.Magenta).testTag("photo arrow")) {
                MarkLayer(listOf(arrow))
            }
        }
        val bitmap = checkNotNull(ui.onNodeWithTag("photo arrow").captureToImage().asAndroidBitmap()
            .copy(android.graphics.Bitmap.Config.ARGB_8888, false))
        val scale = bitmap.width / 200.0
        fun offShaftPixels(at: Double, direction: Int): Int {
            var count = 0
            for (dx in (5 * scale).roundToInt()..(18 * scale).roundToInt()) {
                val x = (bitmap.width * at).roundToInt() + direction * dx
                for (y in 0 until bitmap.height) {
                    if (abs(y - bitmap.height * .5) !in (3.5 * scale)..(10 * scale)) continue
                    if (bitmap.getPixel(x, y) != android.graphics.Color.MAGENTA) count++
                }
            }
            return count
        }
        assertTrue("The arrow points at its first saved handle", offShaftPixels(.25, 1) > 0)
        assertEquals("Only the shaft touches the second handle", 0, offShaftPixels(.75, -1))
    }

    @Test fun theClockCanBeReadOnTheViewersLightPage() {
        show()
        ui.waitForIdle()
        ui.runOnUiThread {
            val window = ShadowDialog.getShownDialogs().last { it.isShowing }.window!!
            assertTrue(WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars)
        }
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

    @Test fun compareStartsWithThePhotoIJustOpenedSelectedAndKeepsMyChoiceOnRotation() {
        val restart = show() // The dated photo (2) is newer than the undated photo (3).
        ui.onNodeWithText("Compare photos").performClick()
        ui.onNodeWithText("2 · ", substring = true).assertIsSelected()
        ui.onNodeWithText("1 · ", substring = true).performScrollTo().performClick()
        restart.turn()
        ui.onNodeWithText("1 · ", substring = true).assertIsSelected()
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

    @Test fun hiddenMarksStayHiddenOnTheNextPhotoUntilAMarkIsChanged() {
        val restart = show()
        fun mark(label: String) {
            // The tools are away while the next photo is read
            waitFor("Mark up photo")
            ui.onNodeWithText("Mark up photo").performScrollTo().performClick()
            ui.onNode(hasSetTextAction()).performTextReplacement(label)
            ui.onNodeWithText("Save").performScrollTo().performClick()
            waitFor("Hide marks")
        }
        mark("New root")
        ui.onNodeWithContentDescription("Next photo").performScrollTo().performClick()
        waitFor("Leaf")
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Hide marks").fetchSemanticsNodes().isEmpty() }
        mark("Second leaf")
        ui.onNodeWithText("Hide marks").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Previous photo").performScrollTo().performClick()
        waitFor("Show marks")
        ui.onNodeWithText("New root").assertDoesNotExist()
        restart.turn()
        waitFor("Show marks")
        // Saving a mark shows them again, as on the web
        mark("New shoot")
        ui.onNodeWithText("Hide marks").assertExists()
    }

    @Test fun aDrawingStillHasTheSameIdIfItsFirstSaveDidNotReturnToTheViewer() {
        val actions = mutableListOf<PhotoAction.Draw>()
        val photos = PagePhotos(app.media, space) { false }
        val picture = PlantPicture(id(2), TodayRecords.now, "Fern")
        val restart = Restart(ui)
        restart.show {
            Column {
                MarkPhoto(picture, "Fern", photos, emptyList(), true, R.string.viewer_save,
                    {}, false) { action, _ -> actions.add(action as PhotoAction.Draw) }
            }
        }
        ui.onNodeWithText("Save").performScrollTo().performClick()
        restart.now()
        ui.onNodeWithText("Save").performScrollTo().performClick()
        assertEquals(2, actions.size)
        assertEquals(actions.first().id, actions.last().id)
        assertTrue(actions.first().id.isNotBlank())
        ui.onNode(hasText("Arrow") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("Save").performScrollTo().performClick()
        assertEquals("another shape is still the same drawing", actions.first().id, actions.last().id)
        assertEquals(HistoryMarkupShape.Arrow, actions.last().shape)
    }

    @Test fun anotherShapeKeepsTheTextAndAnotherMarkWaitsUntilThisOneIsDone() {
        val photos = PagePhotos(app.media, space) { false }
        val picture = PlantPicture(id(2), TodayRecords.now, "Fern")
        val old = PhotoMark(id(9), HistoryMarkupShape.Circle, MarkPoints(.2, .2, .3, .2), "Old root", "1")
        Restart(ui).show {
            Column {
                MarkPhoto(picture, "Fern", photos, listOf(old), true, R.string.viewer_save, {}, false) { _, _ -> }
            }
        }
        val oldChip = hasText("Old root") and hasClickAction() and !hasSetTextAction()
        ui.onNode(hasSetTextAction()).performTextReplacement("New root")
        ui.onNode(hasText("Arrow") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("New root")
        ui.onNode(oldChip).assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        ui.onNode(oldChip).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Old root")
    }

    @Test fun aPhotoThatGoesWhileItIsDescribedLeavesTheWords() {
        runBlocking {
            app.sync.active()
            app.records.open().put("plants", TodayRecords.monstera())
            app.records.open().put("photos",
                """{"id":"${id(2)}","subjectId":"${id(1)}","subjectType":"Plant","updatedAt":"2026-01-01T00:00:00Z"}""")
        }
        val photos = PagePhotos(app.media, space) { false }
        val row = mutableStateOf(listOf(PlantPicture(id(2), TodayRecords.now, "Fern")))
        val text = DiaryText(app.resources, "en")
        var closed = false
        Restart(ui).show {
            PhotoViewer(row.value, id(2), "Fern", text, TodayRecords.today, photos,
                owner = RecordKey(space, "plants", id(1))) { closed = true }
        }
        waitFor("Describe photo")
        ui.onNodeWithText("Describe photo").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Third leaf")
        ui.runOnIdle { row.value = emptyList() }
        waitFor("This photo was deleted somewhere else, so the description can't be saved.")
        ui.onNodeWithText("Third leaf").assertExists()
        assertFalse(closed)
        ui.onNodeWithText("Close photo").performClick()
        ui.waitUntil(5_000) { closed }
    }

    @Test fun theSliderNumbersThePhotosFromTheLeft() {
        show() // Photo 2 is the newer one, and starts as the second.
        ui.onNodeWithText("Compare photos").performClick()
        // Choose the newer for the first half and the older for the second
        ui.onNodeWithText("1 · ", substring = true).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Next photo").performScrollTo().performClick()
        ui.onNodeWithText("2 · ", substring = true).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Previous photo").performScrollTo().performClick()
        ui.onNodeWithText("2 · ", substring = true).assertTextContains("Leaf", substring = true)
        ui.onNodeWithText("Slide between photos").performScrollTo().performClick()
        ui.onNodeWithText("1 · ", substring = true).assertTextContains("Leaf", substring = true)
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
