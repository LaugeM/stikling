package app.stikling.photos

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** After photos are added, the receipt leads straight to the plant or propagation that got them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddPhotosReceiptTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    private fun put(kind: String, json: String) = runBlocking { app.records.open().put(kind, json) }

    private fun gallery(name: String) = Uri.parse("content://gallery.test/$name").also {
        shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
    }

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun scrollTo(text: String) = ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    private fun openAddPhotos() {
        waitFor("More")
        ui.onNodeWithText("More").performClick()
        waitFor("Add photos")
        ui.onNodeWithText("Add photos").performScrollTo().performClick()
    }

    private fun label(res: Int, vararg with: Any) = app.getString(res, *with)

    private fun addOne() = app.resources.getQuantityString(R.plurals.photos_add, 1, 1)

    @Test
    fun theReceiptOfPhotosAddedToAPlantOpensThatPlant() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        runBlocking { app.photos.add(listOf(gallery("leaf")), null)!!.join() }
        openAddPhotos()
        waitFor("Fern")
        scrollTo("Fern")
        ui.onNodeWithText("Fern").performClick()
        ui.onNodeWithText(addOne()).performClick()
        waitFor(label(R.string.photos_all_sorted))
        // The name the photos went to is offered as the way on
        val open = ui.onNodeWithText(label(R.string.photos_open_subject, "Fern"))
        open.performScrollTo().assertExists()
        open.performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription(label(R.string.plant_form_edit)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun theReceiptNamesThePropagationThatGotThePhotos() {
        put("propagations", """{"id":"${id(2)}","nickname":"Jar"}""")
        runBlocking { app.photos.add(listOf(gallery("cutting")), null)!!.join() }
        openAddPhotos()
        waitFor("Jar")
        scrollTo("Jar")
        ui.onNodeWithText("Jar").performClick()
        ui.onNodeWithText(addOne()).performClick()
        waitFor(label(R.string.photos_all_sorted))
        val open = ui.onNodeWithText(label(R.string.photos_open_subject, "Jar"))
        open.performScrollTo().assertExists()
        open.performClick()
        ui.waitUntil("Shows the propagation's page", 10_000) {
            ui.onAllNodesWithContentDescription(label(R.string.batch_form_edit)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
