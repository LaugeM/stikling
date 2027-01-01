package app.stikling.crosses

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.awaitUiSignal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.pots.PotViewerApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Follow the ordinary More stack to one of two same-day sowings, and back. No live account or media. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LotSowingsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int) = ui.activity.getString(id)

    @After fun close() = runBlocking { app.records.close() }

    @Test fun theLocalOwnerCanDistinguishTheTwoRowsAndAnOpenDraftStillBlocksNavigation() =
        openFromMore("en", null)

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2.0f, application = PotViewerApplication::class)
    fun aDanishViewerCanOpenTheRightSowingWithoutEditActions() = openFromMore("da", CollectionRole.Viewer)

    private fun click(what: SemanticsMatcher) {
        ui.awaitNode(what)
        ui.onNode(what).performScrollTo().performClick()
    }

    private fun openFromMore(language: String, role: CollectionRole?) {
        val application = app
        ui.awaitUiSignal("Local collection is ready", 15_000) {
            application.sync.state.value.active?.let { it.role == role } == true
        }
        assertEquals(language, text(R.string.today_language))
        val space = checkNotNull(application.sync.state.value.active).space
        val lot = "ac170000-0000-4000-8000-000000000001"
        val lotName = "Trial envelope"
        fun sowing(n: Int, code: String, cultivar: String, stage: String, medium: String) = RawRecord.read(space, "propagations",
            """{"id":"ac170000-0000-4000-8000-00000000000$n","seedLotId":"$lot","nickname":"Twin",
                "genus":"Hoya","species":"bella","cultivar":"$cultivar","collectionNumber":"$code",
                "type":"Seed","stage":"$stage","medium":"$medium","startedOn":"2024-06-01","initialCount":9,"splitOffCount":2,"pottedUpCount":3}""")
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(space, "seedLots", """{"id":"$lot","source":"$lotName","amount":7.5,"amountUnit":" Grams ","amountIsAbout":true}"""),
                sowing(2, "32a", "Dawn", "Started", "Soil"), sowing(3, "32b", "Evening", "Rooted", "Perlite"),
            ))
        }

        ui.onNodeWithText(text(R.string.more)).performClick()
        click(hasText(text(R.string.breeding_nav_book)) and hasClickAction())
        click(hasText(text(R.string.r7_cross_lots_title) + " (1)") and hasClickAction())
        val stock = if (language == "da") "omkring 7,5 g" else "about 7.5 g"
        click(hasText(lotName, substring = true) and hasText(stock, substring = true) and hasClickAction())
        ui.awaitNode(hasText(stock, substring = true))

        val morning = hasText("#32a", substring = true) and hasText("Hoya bella 'Dawn'", substring = true) and
            hasText(text(R.string.r7_cross_stage_sown), substring = true) and hasClickAction()
        val evening = hasText("#32b", substring = true) and hasText("Hoya bella 'Evening'", substring = true) and
            hasText(text(R.string.r7_cross_stage_sprouted), substring = true) and hasClickAction()
        ui.awaitNode(evening)
        ui.onAllNodes(morning).assertCountEquals(1)
        ui.onAllNodes(evening).assertCountEquals(1)
        val seedButton = hasText(text(R.string.r7_cross_sow_from_lot)) and hasClickAction()
        if (role == CollectionRole.Viewer) ui.onNode(seedButton).assertDoesNotExist()
        else {
            ui.onNode(seedButton).assertIsEnabled()
            click(hasText(text(R.string.r7_cross_test_add)) and hasClickAction())
            ui.onNode(evening).assertIsNotEnabled().performSemanticsAction(SemanticsActions.OnClick)
            click(hasText(text(R.string.r7_cross_cancel)) and hasClickAction())
        }

        val row = ui.onNode(evening).performScrollTo().assertIsEnabled()
        val summary = ui.activity.getString(R.string.prop_propagation_summary,
            7, text(R.string.prop_type_seed).lowercase(), text(R.string.prop_medium_perlite))
        row.assert(hasText(summary, substring = true))
        row.assert(hasText(ui.activity.getString(R.string.prop_card_left, 4), substring = true))
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("#32b", substring = true, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.didOverflowHeight)
        assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1))
        for (i in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(i))
            assertTrue(layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
        }

        row.performClick()
        ui.awaitNode(hasText("#32b Twin"))
        ui.onNodeWithText("Hoya bella 'Evening'").assertExists()
        ui.onNodeWithText("#32a Twin").assertDoesNotExist()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.awaitNode(evening)
        ui.onNodeWithText(lotName).assertExists()
        click(morning)
        ui.awaitNode(hasText("#32a Twin"))
        ui.onNodeWithText("Hoya bella 'Dawn'").assertExists()
        ui.onNodeWithText("#32b Twin").assertDoesNotExist()
    }
}
