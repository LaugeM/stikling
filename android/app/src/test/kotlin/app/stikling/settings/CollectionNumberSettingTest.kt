package app.stikling.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.*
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

/** The real Settings row, local SQLite, preview, fresh confirmation and Android saved state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionNumberSettingTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val plant = RawRecord.read(space, "plants",
        """{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Garden mint","future":"keep"}""")
    private val batch = RawRecord.read(space, "propagations",
        """{"id":"abcdef00-1234-4567-89ab-000000000002","nickname":"Mint cutting","parentPlantId":"${plant.key.id}"}""")
    private fun seed() {
        ui.waitUntil(10_000) { app.sync.state.value.active?.canEdit == true }
        runBlocking { app.records.open().saveLocal(listOf(plant, batch)) }
    }
    private fun value(row: RawRecord) = runBlocking { app.records.open().find(row.key)!!.data }
    private fun text(id: Int) = app.getString(id)
    private fun waitFor(label: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    private fun openRow() = ui.onNodeWithText(text(R.string.numbering_title)).performScrollTo().performClick()
    private fun action(id: Int) {
        val label = text(id)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        ui.onNodeWithText(label).performClick()
    }

    @After fun finish() { app.sync.hidden(); runBlocking { app.records.close() } }

    @Test fun moreSettingsPreviewsCancelsAndThenCommitsBothKinds() {
        seed()
        ui.openSettings()
        openRow()
        waitFor("Garden mint")
        waitFor("Numbers 1 plant, 1, and gives 1 going cutting a letter.")
        assertNull(value(plant).webField("collectionNumber"))
        action(R.string.cancel)
        assertNull(value(batch).webField("collectionNumber"))
        openRow()
        waitFor("Garden mint")
        // A change which leaves the preview rows looking identical still needs a fresh confirmation.
        val changed = RawRecord.read(space, "plants", plant.json.replace("keep", "changed elsewhere"))
        runBlocking { app.records.open().saveLocal(listOf(changed)) }
        action(R.string.numbering_confirm)
        waitFor(text(R.string.numbering_changed))
        assertNull(value(batch).webField("collectionNumber"))
        action(R.string.numbering_confirm)
        waitFor("Numbered 1 plant and gave 1 cutting a letter.")
        assertEquals(JsonPrimitive("1"), value(plant).webField("collectionNumber"))
        assertEquals(JsonPrimitive("1a"), value(batch).webField("collectionNumber"))
        assertEquals(JsonPrimitive("changed elsewhere"), value(plant)["future"])
        openRow()
        waitFor(text(R.string.numbering_empty))
        ui.onNodeWithText(text(R.string.numbering_confirm)).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp")
    fun aRestoredDanishPreviewAtDoubleTextSizeAnnouncesANewPlanAndWaitsForAnotherTap() {
        seed()
        val restart = Restart(ui)
        restart.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                CollectionNumberSetting(ActiveRecords())
            }
        }
        // A standalone row does not need to be scrolled into view.
        ui.onNodeWithText("Samlingsnumre").performClick()
        waitFor("Garden mint")
        waitFor("Giver 1 plante nummer 1, og 1 stikling i gang får et bogstav.")
        restart.turn()
        waitFor("Garden mint")
        restart.stop()
        val extra = RawRecord.read(space, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000003","collectionNumber":"20"}""")
        runBlocking { app.records.open().saveLocal(listOf(extra)) }
        restart.start()
        waitFor(text(R.string.numbering_changed))
        assertNull(value(plant).webField("collectionNumber"))
        val label = text(R.string.numbering_confirm)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        assertTrue(layout.single().let { result -> !result.didOverflowHeight && result.lineCount > 0 &&
            (0 until result.lineCount).all { !result.isLineEllipsized(it) && result.getLineRight(it) - result.getLineLeft(it) <= result.size.width + 1 } })
        action(R.string.numbering_confirm)
        waitFor("1 plante har fået et nummer og 1 stikling et bogstav.")
        assertEquals(JsonPrimitive("21a"), value(batch).webField("collectionNumber"))
    }
}
