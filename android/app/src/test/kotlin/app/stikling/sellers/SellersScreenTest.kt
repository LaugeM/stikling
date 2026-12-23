package app.stikling.sellers

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SellersScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun seller(n: Int, name: String, more: String = "") =
        RawRecord.read(space, "sellers",
            """{"id":"${id(n)}","name":"$name","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun plant(n: Int, seller: Int, source: String, more: String = "") =
        RawRecord.read(space, "plants",
            """{"id":"${id(n)}","nickname":"P$n","source":"$source","sellerId":"${id(seller)}","origin":"Purchased","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun save(vararg records: RawRecord) = runBlocking { application.records.open().saveLocal(records.toList()) }

    private fun rows(kind: String): List<JsonObject> = runBlocking { application.records.open().list(space, kind) }.map { it.data }
        .filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun seen(text: String) = app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = app.waitUntil(10_000) { seen(text) }

    /** Shows the sellers screen with the given records, through the app's own navigation. */
    private fun show(vararg records: RawRecord) {
        save(*records)
        val view = CollectionView(space, revision = System.nanoTime())
        application.collectionView.value = view
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { SellersScreen(view, onBack = {}) } }
        }
    }

    @Test
    fun theListShowsRowsWithCounts() {
        show(seller(1, "Plant shop"), seller(2, "Garden centre"),
            plant(11, 1, "Plant shop"), plant(12, 1, "Plant shop"))
        waitFor("Sellers")
        waitFor("Plant shop")
        waitFor("Garden centre")
        app.onNodeWithText("Shop · 2 plants", substring = true).assertIsDisplayed()
        app.onNodeWithText("nothing from it yet", substring = true).assertIsDisplayed()
    }

    @Test
    fun theListShowsBothSellersWithTheSameName() {
        show(seller(1, "Plant shop"), seller(2, "Plant shop"))
        waitFor("Sellers")
        assertEquals(2, app.onAllNodesWithText("Plant shop").fetchSemanticsNodes().size)
    }

    @Test
    fun theEmptyListSaysSo() {
        show()
        waitFor("No sellers yet.")
        app.onNodeWithText("No sellers yet.").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-w412dp-h907dp")
    fun theDanishListShowsDanishTexts() {
        show(seller(1, "Plante shop"), plant(11, 1, "Plante shop"))
        waitFor("Sælgere")
        app.onNodeWithText("Plante shop").assertIsDisplayed()
        app.onNodeWithText("Butik", substring = true).assertIsDisplayed()
    }
}
