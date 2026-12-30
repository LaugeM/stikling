package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.account.AccountSection
import app.stikling.account.AccountState
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.Weekday
import app.stikling.round.RoundActions
import app.stikling.round.RoundCardUi
import app.stikling.round.RoundScreen
import app.stikling.round.RoundTile
import app.stikling.round.RoundUi
import app.stikling.today.TodayScreen
import app.stikling.today.ready
import app.stikling.today.careData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a screen reader is told, and that large text on a narrow phone cuts nothing off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibilityTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun show(content: @Composable () -> Unit) {
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { Surface { content() } } } }
    }

    private object NoActions : RoundActions {
        override fun reading(value: Int) {}
        override fun water() {}
        override fun lookedOver() {}
        override fun skip() {}
        override fun back() {}
        override fun leaveOutHand(on: Boolean) {}
        override fun goThroughSkipped() {}
    }

    private fun going(key: String, status: String? = null, reading: Int? = null) = RoundUi.Going(
        title = "Due for water", position = "1 of 2", step = 0, total = 2, canGoBack = false, heading = null,
        card = RoundCardUi(
            key = key, name = "Fern $key", italicName = false, species = "Nephrolepis", isPropagation = false,
            lines = listOf("watered 9 days ago"), dormant = false, dormantLabel = null, showReadings = true,
            reading = reading, waterLabel = "Watered", watered = false, lookedOver = false,
            description = "Fern $key, Nephrolepis, watered 9 days ago",
        ),
        busy = false, status = status, leaveOutHand = null,
    )

    private val saidAloud = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    fun theRoundCardIsReadAsOneSentence() {
        show { RoundScreen(going("a"), NoActions, onClose = {}) }

        app.onNodeWithContentDescription("Fern a, Nephrolepis, watered 9 days ago").assertIsDisplayed()
        // The sentence says it all, so its texts are not read a second time
        for (text in listOf("Fern a", "Nephrolepis", "watered 9 days ago"))
            app.onNodeWithText(text).assertDoesNotExist()
        app.onNodeWithContentDescription("Back to Today").assert(hasText("Today"))
    }

    @Test
    fun theReadingChipsSayWhatTheyAreAndWhichIsPickedAndAreBigEnough() {
        show { RoundScreen(going("a", reading = 4), NoActions, onClose = {}) }

        app.onNodeWithContentDescription("Meter reading 4").assertIsSelected()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        app.onNodeWithContentDescription("Meter reading 5").assertIsNotSelected()
    }

    @Test
    fun focusMovesToTheCardAnAnswerBringsUpButNotToTheFirst() {
        val state = mutableStateOf<RoundUi>(going("a"))
        show {
            val shown by state
            RoundScreen(shown, NoActions, onClose = {})
        }
        app.mainClock.advanceTimeBy(1_000)
        app.onNodeWithContentDescription("Fern a, Nephrolepis, watered 9 days ago").assertIsNotFocused()

        state.value = going("b")
        awaitFocus(hasContentDescription("Fern b, Nephrolepis, watered 9 days ago"))

        state.value = RoundUi.Done("All done", listOf(RoundTile(0, "Skipped")), null, null, null, false, null)
        awaitFocus(hasText("All done"))
    }

    // Focus comes a moment after the card, on a clock that only a wait moves.
    private fun awaitFocus(node: SemanticsMatcher) {
        app.waitUntil(5_000) { app.onAllNodes(node and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aSaveThatFailsIsReadOut() {
        val state = mutableStateOf(going("a"))
        show {
            val shown by state
            RoundScreen(shown, NoActions, onClose = {})
        }
        app.onNodeWithText("Couldn't save that: no room").assertDoesNotExist()

        state.value = going("a", status = "Couldn't save that: no room")

        app.onNodeWithText("Couldn't save that: no room").assert(saidAloud)
    }

    @Test
    @Config(fontScale = 2.0f)
    fun theDoneTilesStackSoTheirWordsStayWhole() {
        val tiles = listOf(RoundTile(3, "Watered"), RoundTile(2, "Looked over"), RoundTile(1, "Skipped"))
        show { RoundScreen(RoundUi.Done("All done", tiles, null, null, null, false, null), NoActions, onClose = {}) }

        val lefts = tiles.map { app.onNodeWithText(it.label).fetchSemanticsNode().boundsInRoot.left }
        assertEquals(1, lefts.distinct().size)
        for (tile in tiles) {
            assertEquals(tile.label, 1, app.onNodeWithText(tile.label, useUnmergedTree = true).layout().lineCount)
        }
    }

    @Test
    @Config(fontScale = 2.0f)
    fun aLongNameOnTodayWrapsInsteadOfBeingCutOff() {
        val data = careData(2).let { care ->
            care.copy(
                plants = listOf(
                    care.plants[0],
                    care.plants[1].copy(nickname = "The big fern by the kitchen window that never dries out"),
                ),
            )
        }
        show { TodayScreen(data.ready(), onStartRound = null) }

        fun height(name: String) =
            app.onNodeWithContentDescription("$name, Fertilise", substring = true).fetchSemanticsNode().size.height
        assertTrue(height("The big fern by the kitchen window that never dries out") > height("Fern 1"))
    }

    @Test
    @Config(fontScale = 2.0f)
    fun everyTabNameStaysOnOneLineAtLargeText() {
        for (label in listOf("Plants", "Propagate", "More")) {
            val layout = app.onNodeWithText(label, useUnmergedTree = true).layout()
            assertEquals(label, 1, layout.lineCount)
            assertFalse(label, layout.hasVisualOverflow)
        }
        app.onNodeWithText("Propagate").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()
    }

    private fun tabsStayWhole(vararg labels: String) {
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        // The chosen tab's name is bolder, and so wider, than the others
        for (chosen in labels) {
            app.onNode(tab and hasText(chosen)).performClick()
            for (label in labels) {
                val layout = app.onNode(hasText(label) and hasAnyAncestor(tab), useUnmergedTree = true).layout()
                assertEquals(label, 1, layout.lineCount)
                assertFalse("$label with $chosen open", layout.hasVisualOverflow)
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rGB-w320dp-h720dp", fontScale = 2.0f)
    fun everyTabNameIsWholeOnTheNarrowestPhoneAtLargeText() = tabsStayWhole("Propagate", "More")

    @Test
    @Config(qualifiers = "da-rDK-w320dp-h720dp", fontScale = 2.0f)
    fun everyDanishTabNameIsWholeOnTheNarrowestPhoneAtLargeText() = tabsStayWhole("Stiklinger", "Mere")

    @Test
    fun aSignInUnderWayIsSaid() {
        show { AccountSection(AccountState.SignedOut(), busy = true, error = false, onSignIn = {}, onSignOut = {}) }

        app.onNodeWithText("Signing in…").assert(saidAloud)
    }

    @Test
    fun aSyncThatFailsIsReadOutWithItsReason() {
        show { SyncSection(SyncStatus(failed = true, unreachable = true)) {} }

        app.onNodeWithText("The Stikling server can't be reached", substring = true).assert(saidAloud)
    }

    @Test
    fun savingABackupIsReadOut() {
        app.openSettings()
        // The row is only there once the records have been opened in the background
        app.waitUntil(10_000) { app.onAllNodesWithText("Backup").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Backup").performClick()
        app.onNodeWithText("Make a backup").performClick()

        app.waitUntil(10_000) { app.onAllNodesWithText("Saving the backup…").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Saving the backup…").assert(saidAloud)
    }

    @Test
    fun theDaysAndThePickedTimeAreSaid() {
        show {
            SettingsPage {
                NotificationSettings(
                    NotificationSettingsUi(
                        on = true, days = NotifyDays.Picked, weekdays = setOf(Weekday.entries[0]),
                    ),
                    allowed = true, onTurnOn = {}, onTurnOff = {}, onTime = {}, onDays = {},
                    onWeekday = { _, _ -> }, onAllowedChanged = {},
                )
            }
        }
        app.onNodeWithContentDescription("Monday").assertIsSelected().assertHeightIsAtLeast(48.dp)
        app.onNodeWithContentDescription("Tuesday").assertIsNotSelected()

        app.onNodeWithText("08:00").performClick()
        app.onNode(hasText("00:15") and hasAnyAncestor(isPopup())).assertIsNotSelected()
    }

    @Test
    fun greenButtonTextInADialogHasEnoughContrast() {
        for (dark in listOf(false, true)) {
            var text = Color.Unspecified
            var back = Color.Unspecified
            app.activityRule.scenario.onActivity {
                it.setContent {
                    StiklingTheme(dark = dark) {
                        text = MaterialTheme.colorScheme.primary
                        back = MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                }
            }
            app.waitForIdle()
            val (light, shade) = listOf(text.luminance(), back.luminance()).sortedDescending()
            assertTrue("dark=$dark", (light + 0.05f) / (shade + 0.05f) >= 4.5f)
        }
    }
}
