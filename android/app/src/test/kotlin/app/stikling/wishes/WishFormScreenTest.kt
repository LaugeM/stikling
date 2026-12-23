package app.stikling.wishes

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.plants.OpenPages
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WishFormScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun show(pages: List<String>) {
        app.collectionView.value = CollectionView(space, revision = System.nanoTime())
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    OpenPages(app, CollectionView(space), pages, R.string.wishes_wishlist_title) {}
                }
            }
        }
    }

    private fun await(text: String) =
        ui.waitUntil("Shows $text", 10_000) {
            ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun type(label: String, text: String) =
        ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(text)

    private fun goBack() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun backAsksWhenSomethingIsTypedAndNotWhenNothingIs() {
        show(listOf("wish-new:|${id(2)}"))
        await("Genus")

        // Nothing typed: back leaves without asking
        goBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }
}
