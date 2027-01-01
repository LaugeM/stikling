package app.stikling.photos

import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.plantform.PlantFormRoute
import app.stikling.plantform.PlantFormSubject
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InboxNewPagesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun waiting(): Set<String> = app.photos.state.value.waiting.orEmpty().map { it.id }.toSet()
    private fun start(text: String) {
        val uris = listOf("fern", "basil").map { name -> Uri.parse("content://gallery.test/$name").also {
            shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
        } }
        runBlocking { app.photos.add(uris, null)!!.join() }
        waitFor("More"); ui.onNodeWithText("More").performClick()
        waitFor("Add photos"); ui.onNodeWithText("Add photos").performScrollTo().performClick()
        ui.waitUntil(10_000) {
            runCatching { ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
        ui.onNodeWithText(text).assertIsEnabled().performClick()
    }
    private fun cancelRestored(formTitle: String) {
        waitFor(formTitle)
        val before = waiting(); assertEquals(2, before.size)
        ui.activityRule.scenario.recreate(); waitFor(formTitle)
        // The photos and the unsaved form are read asynchronously after the Activity is recreated.
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Genus").fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Leave"); ui.onNodeWithText("Leave").performClick()
        waitFor("Add photos"); assertEquals(before, waiting())
        runBlocking { assertEquals(0, app.records.open().list(MainSpaces.collection, "photos").size) }
    }
    private fun seedMatchingPlants() = runBlocking {
        app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","genus":"Hoya","species":"carnosa"}"""),
            record("plants", """{"id":"${id(2)}","genus":"Hoya","species":"carnosa","status":"Died","getAgain":"No"}"""),
        ))
    }
    private val hintTexts = listOf("You already have", "One like this died before", "You said you wouldn't get")
    @Test fun aNewPlantFromTheInboxShowsAllThreeMatchingNameHints() {
        seedMatchingPlants()
        start("New plant")
        waitFor("Genus")
        ui.onNode(hasSetTextAction() and hasText("Genus")).performScrollTo().performTextReplacement("Hoya")
        ui.onNode(hasSetTextAction() and hasText("Species")).performScrollTo().performTextReplacement("carnosa")
        for (hint in hintTexts) {
            ui.waitUntil(10_000) { ui.onAllNodesWithText(hint, substring = true).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(hint, substring = true).performScrollTo().assertIsDisplayed()
        }
    }
    @Test fun aFormCopyingTheMatchingPlantStillOmitsAllThreeHints() {
        seedMatchingPlants()
        waitFor("More")
        val active = checkNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    PlantFormRoute(app, PlantFormSubject(id(3), true, copyOf = id(1)), id(3),
                        active, 0, R.string.plants_back, leave = {}, saved = {})
                }
            }
        }
        waitFor("Genus")
        ui.onNode(hasSetTextAction() and hasText("Genus")).assertTextContains("Hoya")
        ui.onNode(hasSetTextAction() and hasText("Species")).assertTextContains("carnosa")
        for (hint in hintTexts) ui.onNodeWithText(hint, substring = true).assertDoesNotExist()
    }
    @Test fun aNewPlantCancelsBackToItsUndisturbedInboxAfterRotation() { start("New plant"); cancelRestored("Add plant") }
    @Test fun aNewPropagationCancelsBackToItsUndisturbedInboxAfterRotation() { start("New propagation"); cancelRestored("Start propagation") }
}
