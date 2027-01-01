package app.stikling.photos

import android.net.Uri
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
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
class InboxDiscardArrivalScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After fun closeRecords() = runBlocking { app.records.close() }

    private fun receive(name: String) {
        val uri = Uri.parse("content://gallery.test/$name")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg(width = if (name == "first") 80 else 100)) }
        runBlocking { requireNotNull(app.photos.add(listOf(uri), null)).join() }
    }

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun discard() {
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Discard"))
        ui.onNodeWithText("Discard").performClick()
    }

    @Test fun anIncomingPhotoCannotBeDiscardedByTheOldConfirmation() {
        receive("first")
        waitFor("More")
        ui.onNodeWithText("More").performClick()
        waitFor("Add photos")
        ui.onNodeWithText("Add photos").performScrollTo().performClick()
        val one = app.resources.getQuantityString(R.plurals.photos_discard_confirm, 1, 1)
        val two = app.resources.getQuantityString(R.plurals.photos_discard_confirm, 2, 2)
        discard()
        waitFor(one)
        receive("second")
        val both = app.photos.state.value.waiting.orEmpty().map { it.id }.toSet()
        assertEquals(2, both.size)
        // The list has recomposed. The old accept button must now be an initial request again.
        ui.waitUntil(10_000) { ui.onAllNodesWithText(one).fetchSemanticsNodes().isEmpty() }
        discard()
        waitFor(two)
        assertEquals(both, app.photos.state.value.waiting.orEmpty().map { it.id }.toSet())
        discard()
        ui.waitUntil(10_000) { app.photos.state.value.waiting?.isEmpty() == true }
    }
}
