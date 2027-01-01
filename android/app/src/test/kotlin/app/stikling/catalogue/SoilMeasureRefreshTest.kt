package app.stikling.catalogue

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w360dp-h640dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SoilMeasureRefreshTest : GardenUiHarness() {
    private val id = "ebe832b4-7f6d-4969-8869-000000000001"
    private val twin = "ebe832b4-7f6d-4969-8869-000000000002"
    private fun text(id: Int) = rule.activity.getString(id)
    private fun click(label: String) = rule.onNode(hasClickAction() and hasText(label)).performScrollTo().performClick()

    private fun recipe(key: String, ingredients: String, gone: Boolean = false) = RawRecord.read(space, "soilMixes", """
        {"id":"$key","name":"Prøvejord","unit":"Parts","ingredients":$ingredients,
        "createdAt":"2026-03-10T12:00:00Z","updatedAt":"2026-03-16T12:00:00Z",
        "deletedAt":${if (gone) "\"2026-03-16T12:00:00Z\"" else "null"}}
    """.trimIndent())

    private fun store(vararg rows: RawRecord) = runBlocking { app.records.open().saveLocal(rows.toList()) }

    /** Replace the local test fixture and publish the revision notification the open screen consumes. */
    private fun publish(vararg rows: RawRecord) {
        store(*rows)
        rule.runOnUiThread { app.collectionView.value = CollectionView(space, app.collectionView.value.revision + 1) }
    }

    private fun assertReadable(label: String) {
        val node = rule.onNodeWithText(label, useUnmergedTree = true)
        node.performScrollTo().assertIsDisplayed()
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val layout = results.single()
        assertTrue(label, !layout.didOverflowHeight && layout.lineCount > 0)
        for (i in 0 until layout.lineCount) {
            assertTrue(label, !layout.isLineEllipsized(i) && layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
        }
    }

    @Test
    fun fromMoreTheOpenCalculatorChangesRecipeButKeepsTheTypedVolumeAndNeverPicksANamesake() {
        val first = recipe(id, """[{"name":"Bark","amount":1}]""")
        waitFor(text(R.string.more))
        rule.waitUntil(15_000) { app.sync.state.value.active?.space == space && app.sync.state.value.active?.canEdit == true }
        publish(first)
        rule.onNodeWithText(text(R.string.more)).performClick()
        waitFor(text(R.string.more_all_supplies))
        click(text(R.string.soil_mixes_mixes_title))
        waitFor(text(R.string.soil_mixes_mixes_measure_out))
        click(text(R.string.soil_mixes_mixes_measure_out))
        val volume = hasSetTextAction() and hasText(text(R.string.soil_mixes_batch_volume))
        rule.waitUntil(15_000) { rule.onAllNodes(volume).fetchSemanticsNodes().isNotEmpty() }
        click(text(R.string.supplies_stock_unit_short_millilitres))
        rule.onNode(volume).performScrollTo().performTextReplacement("1500,5")
        waitFor("Bark · 1,5 L")

        val updated = recipe(id, """[{"name":"\u0085","amount":7},{"name":" Bark ","amount":1},{"name":"Pimpsten","amount":2}]""")
        val other = recipe(twin, """[{"name":"Sand","amount":1}]""")
        // Raw storage accepts this future payload; the soil reader correctly rejects its non-numeric amount.
        publish(recipe(id, """[{"name":"Bark","amount":[]}]"""))
        val failed = hasText(text(R.string.problems_app_read_failed))
        val retry = hasText(text(R.string.plants_retry)) and hasClickAction()
        val sheet = hasAnyAncestor(isDialog())
        rule.waitUntil(15_000) { rule.onAllNodes(failed and sheet).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Bark · 1,5 L").assertDoesNotExist()
        rule.onNode(hasText(text(R.string.cancel)) and sheet and hasClickAction()).performScrollTo().performClick()
        waitFor(text(R.string.plant_form_leave_yes))
        rule.onNodeWithText(text(R.string.plant_form_leave_yes)).performClick()
        rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.onNode(retry).assertExists()
        click(text(R.string.soil_mixes_mixes_measure_out))
        rule.waitUntil(15_000) { rule.onAllNodes(failed and sheet).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Bark · 1,5 L").assertDoesNotExist()

        // No revision notification: Retry must actually reread, not merely clear the warning.
        store(updated, other)
        rule.onNode(retry and sheet).performScrollTo().performClick()
        waitFor("Pimpsten · 1 L")
        assertReadable("Bark · 500 ml")
        assertReadable("Pimpsten · 1 L")
        rule.onNodeWithText("Bark · 1,5 L").assertDoesNotExist()
        rule.onNodeWithText("Sand · 1,5 L").assertDoesNotExist()
        rule.onNode(volume).assertTextContains("1500,5")

        val removed = recipe(id, "[]", gone = true)
        publish(removed)
        waitFor(text(R.string.garden_measure_gone))
        rule.onNodeWithText("Pimpsten · 1 L").assertDoesNotExist()
        rule.onNodeWithText("Sand · 1,5 L").assertDoesNotExist()
        click(text(R.string.garden_measure_choose_another))
        click(text(R.string.soil_mixes_mixes_measure_out))
        waitFor("Sand · 1,5 L")

        runBlocking {
            val store = app.records.open()
            assertEquals(setOf(removed, other), store.list(space, "soilMixes").toSet())
            for (kind in listOf("soilBatches", "batchMixings", "supplyEntries")) assertTrue(store.list(space, kind).isEmpty())
        }
    }
}
