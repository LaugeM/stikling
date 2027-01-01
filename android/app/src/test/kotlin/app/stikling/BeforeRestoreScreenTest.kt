package app.stikling

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BeforeRestoreScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun backupOpensTheExistingImportAndBackReturnsToBackup() {
        app.openSettings()
        val backup = app.activity.getString(R.string.backup_title)
        app.waitUntil(10_000) { app.onAllNodesWithText(backup).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(backup).performScrollTo().performClick()
        val importText = app.activity.getString(R.string.r22_backup_import)
        app.onNodeWithText(importText).performScrollTo().performClick()
        app.waitUntil(10_000) { app.onAllNodesWithText(backup).fetchSemanticsNodes().isNotEmpty() }
        val cuttings = app.activity.getString(R.string.r22_import_cuttings)
        val plants = app.activity.getString(R.string.r22_import_plants)
        app.waitUntil(10_000) { app.onAllNodesWithText(cuttings).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Fern row")
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        app.onNode(hasText(cuttings) and radio).performScrollTo().performClick()
        app.waitUntil(10_000) { app.onAllNodesWithText(cuttings).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText(cuttings) and radio).assertIsSelected()
        app.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Cutting row")
        app.activityRule.scenario.recreate()
        app.waitUntil(10_000) { app.onAllNodesWithText("Cutting row").fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText(plants) and radio).performScrollTo().performClick()
        app.waitUntil(10_000) { app.onAllNodesWithText("Fern row").fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasSetTextAction()).assertTextContains("Fern row")
        // This is the import form's actual destination-labelled Back, not a tab switch.
        app.onNodeWithText(backup).performScrollTo().performClick()
        app.onNodeWithText(importText).performScrollTo().assertIsDisplayed()
    }

    private fun click(label: String) {
        val enabled = hasText(label) and hasClickAction() and isEnabled()
        app.waitUntil(15_000) { app.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(enabled).performScrollTo().performClick()
    }

    private fun pasteAndAdd(row: String, kind: String, add: String) {
        app.waitUntil(15_000) { app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(row)
        click("Use these cells")
        click("Next: check 1 $kind")
        click(add)
    }

    @Test fun samePlantTabReceiptActuallyOpensThePlantList() {
        app.onNodeWithText("Plants").performClick()
        click("Import plants")
        pasteAndAdd("Name\nSynthetic plant", "plant", "Add 1 plant")
        click("Go to Plants")
        app.waitForIdle()
        app.onNodeWithText("Go to Plants").assertDoesNotExist()
        app.waitUntil(15_000) { app.onAllNodesWithText("Synthetic plant").fetchSemanticsNodes().isNotEmpty() }
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
        app.onNodeWithText("Your collection").assertDoesNotExist()
    }

    @Test fun backupMixedImportGoesToPropagationsWithoutInventingACollectionReturn() {
        app.openSettings()
        click("Backup")
        click("Import plants")
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        app.waitUntil(15_000) { app.onAllNodes(hasText("Propagations") and radio).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasText("Propagations") and radio).performScrollTo().performClick()
        pasteAndAdd("Name;Parent\nSynthetic cutting;Synthetic parent", "propagation", "Add 1 propagation")
        click("Go to propagations")
        app.waitForIdle()
        app.onNodeWithText("Go to propagations").assertDoesNotExist()
        app.waitUntil(15_000) { app.onAllNodesWithText("Synthetic cutting").fetchSemanticsNodes().isNotEmpty() }
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
        app.onNodeWithText("Your collection").assertDoesNotExist()
        app.onNodeWithText("Go to propagations").assertDoesNotExist()
    }
}
