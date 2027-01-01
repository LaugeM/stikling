package app.stikling.guides

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.pressBackInSheet
import app.stikling.reachItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the actual tabs, menus and bundled content. No account, external link or service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CareGuideRoutesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun close() = runBlocking { app.records.close() }

    private fun id(n: Int) = "c6000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun record(kind: String, n: Int, fields: String) =
        RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}",$fields}""")
    private fun seed(vararg records: RawRecord) = runBlocking { app.records.open().saveLocal(records.toList()) }
    private fun tappable(text: String) = hasText(text) and hasClickAction()
    private fun tap(text: String) {
        ui.awaitNode(tappable(text))
        ui.onNode(tappable(text)).performScrollTo().performClick()
    }
    private fun more(page: String) {
        val more = ui.activity.getString(R.string.more)
        ui.awaitNode(tappable(more))
        ui.waitUntil(15_000) { app.sync.state.value.active?.canEdit == true }
        ui.onNode(tappable(more)).performClick()
        tap(page)
    }
    private fun dialogTitle(text: String) = hasText(text) and hasAnyAncestor(isDialog()) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private fun closed(title: String) = ui.waitUntil(10_000) {
        ui.onAllNodes(dialogTitle(title)).fetchSemanticsNodes().isEmpty()
    }
    private fun namedBack(label: String) {
        val back = tappable(label) and hasAnyAncestor(isDialog())
        ui.awaitNode(back)
        ui.onNode(back).performScrollTo().performClick()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h640dp")
    fun denTommeJordsideHarEtDanskLinkOgVenderTilbageTilSammeTommeSide() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            ui.activityRule.scenario.recreate()
            more("Jordblandinger")
            ui.awaitNode(hasText("Ingen blandinger endnu."))
            val label = "Sådan blander du jord"
            ui.onAllNodes(tappable(label)).assertCountEquals(1)
            ui.onNode(tappable(label)).performScrollTo().assertHeightIsAtLeast(48.dp)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertTrue(text.lineCount > 0)
            assertFalse(text.didOverflowHeight)
            for (line in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(line))
                assertTrue(text.getLineRight(line) - text.getLineLeft(line) <= text.size.width + 1)
            }
            tap(label)
            ui.awaitNode(dialogTitle(label))
            namedBack("Tilbage til Jordblandinger")
            closed(label)
            ui.onNodeWithText("Ingen blandinger endnu.").assertExists()
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun anEmptyPestListAndAnUnsavedCaseOpenTheRightGuideWithoutSaving() {
        seed(record("plants", 1, """"nickname":"Trial plant""""))
        more("Pests and problems")
        tap("How to check for pests")
        ui.awaitNode(dialogTitle("Checking for pests"))
        ui.pressBackInSheet()
        closed("Checking for pests")
        tap("Open a case")
        ui.awaitNode(tappable("About spider mites"))
        tap("Thrips")
        ui.onNode(tappable("About spider mites")).assertDoesNotExist()
        val notes = hasSetTextAction() and hasText("Notes")
        ui.onNode(notes).performScrollTo().performTextReplacement("Only a draft")
        tap("About thrips")
        ui.awaitNode(dialogTitle("Thrips"))
        namedBack("Back to Open a case")
        closed("Thrips")
        ui.onNode(notes).assertTextContains("Only a draft")
        ui.onNode(tappable("Thrips")).assertIsSelected()
        assertTrue(runBlocking { app.records.open().list(MainSpaces.collection, "pestCases").isEmpty() })
    }

    @Test fun aCuttingStartsInItsMediumAndNestedBackKeepsTheMethodAndProfile() {
        val cutting = "Bench cutting"
        val seedling = "Trial seeds"
        seed(record("propagations", 1, """"nickname":"$cutting","type":"Cutting","medium":"Sphagnum","startedOn":"2026-03-01""""),
            record("propagations", 2, """"nickname":"$seedling","type":"Seed","medium":"Sphagnum","startedOn":"2026-03-01""""))
        ui.onNodeWithText("Propagate").performClick()
        fun open(n: Int, name: String) {
            ui.reachItem(id(n), 10_000)
            ui.onNodeWithText(name).performClick()
            ui.reachItem("medium", 10_000)
        }
        open(1, cutting)
        ui.onNode(tappable("How to take a cutting")).performClick()
        ui.awaitNode(dialogTitle("Taking a cutting"))
        ui.onNode(tappable("Sphagnum moss") and hasAnyAncestor(isDialog())).assertIsSelected()
        tap("Cutting mix")
        tap("Mixing soil")
        ui.awaitNode(dialogTitle("Mixing soil"))
        ui.pressBackInSheet()
        ui.awaitNode(dialogTitle("Taking a cutting"))
        ui.onNode(tappable("Cutting mix") and hasAnyAncestor(isDialog())).assertIsSelected()
        namedBack("Back to $cutting")
        closed("Taking a cutting")
        ui.onNode(tappable("How to take a cutting")).assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        open(2, seedling)
        ui.onNodeWithText("Grows in").assertExists()
        ui.onNode(tappable("How to take a cutting")).assertDoesNotExist()
    }

    @Test fun aPlantOpensItsWickMethodAndQuarantineGuideFromAbout() {
        seed(record("pots", 8, """"name":"Trial reservoir""""),
            record("plants", 1, """"nickname":"Trial fern","medium":"Pon","outerPotId":"${id(8)}","waterInOuterPot":true,"outerPotWatering":"Wick","quarantinedSince":"2026-03-01""""))
        ui.onNodeWithText("Plants").performClick()
        ui.reachItem(id(1), 10_000)
        ui.onNodeWithText("Trial fern").performClick()
        ui.reachItem("about", 10_000)
        ui.onNode(tappable("About this plant")).performClick()
        tap("How wick watering works")
        ui.awaitNode(dialogTitle("Watering through a wick"))
        ui.onNode(tappable("Semi-hydro") and hasAnyAncestor(isDialog())).assertIsSelected()
        ui.pressBackInSheet()
        closed("Watering through a wick")
        tap("How to check for pests")
        ui.awaitNode(dialogTitle("Checking for pests"))
        namedBack("Back to Trial fern")
        closed("Checking for pests")
        ui.onNode(tappable("How wick watering works")).assertExists()
    }
}
