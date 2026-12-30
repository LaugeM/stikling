package app.stikling.swap

import android.content.ClipboardManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as StiklingApplication
    @After fun close() = runBlocking { application.records.close() }

    @Test fun sharingAgainResetsConsentAndCopiesOnlyThePreview() {
        val view = CollectionView()
        application.collectionView.value = view
        val plant = "00000000-0000-4000-8000-000000000022"
        val promise = "00000000-0000-4000-8000-000000000023"
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(view.space, "plants", """{"id":"$plant","genus":"Aloe","spare":"UpForSwap"}"""),
                RawRecord.read(view.space, "promises", """{"id":"$promise","of":"Plant","subjectId":"$plant","to":"Private","state":"Reserved","price":23}"""),
            ))
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { SwapScreen(view, R.string.more, {}, {}, null) } }
        }
        fun tap(label: String) {
            val button = hasText(label) and hasClickAction()
            app.waitUntil(15000) { app.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
            app.onNode(button).performScrollTo().performClick()
        }
        fun copied() = application.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0).text.toString()
        tap("Share")
        tap("Text")
        tap(application.getString(R.string.offer_swapsharedetails))
        tap("Copy")
        Assert.assertTrue(copied().contains("Private (23)"))
        tap("Available for swap")
        tap("Share")
        tap("Text")
        tap("Copy")
        Assert.assertFalse(copied().contains("Private"))
        Assert.assertFalse(copied().contains("Aloe"))
        app.onNodeWithText(copied()).assertExists()
    }
}
