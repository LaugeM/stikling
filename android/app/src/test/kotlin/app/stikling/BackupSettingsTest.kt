package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import kotlinx.datetime.LocalDate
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
class BackupSettingsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun settingsOpensBackupAndReturns() {
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Settings").performClick()
        app.onNodeWithText("Backup").performClick()
        app.onNodeWithText("Make a backup").assertIsDisplayed()
        app.onNodeWithText("Restore a backup").assertIsDisplayed()
        app.onNodeWithText("Back").performClick()
        app.onNodeWithText("Backup").assertIsDisplayed()
    }

    @Test
    fun confirmationShowsTheDestinationDateAndCountsBeforeWriting() {
        var confirmed = 0
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    RestoreConfirmation(
                        BackupSummary(LocalDate(2026, 12, 1), 7, 2, 15, 3), "Home",
                        onConfirm = { confirmed++ }, onDismiss = {},
                    )
                }
            }
        }
        app.onNodeWithText("Restore into Home").assertIsDisplayed()
        app.onNodeWithText("2026", substring = true).assertIsDisplayed()
        app.onNodeWithText("Photos: 15", substring = true).assertIsDisplayed()
        app.onNodeWithText("Restoring adds", substring = true).assertExists()
        assertEquals(0, confirmed)
        app.onNodeWithText("Restore").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    @Config(qualifiers = "da-rDK-w900dp-h640dp-night")
    fun aWideDarkScreenShowsTheDanishRolesAndSwitchesCollections() {
        var picked = ""
        val members = listOf(
            Membership("one", "Hjemme", CollectionRole.Editor, isOwner = true),
            Membership("two", "Kontor", CollectionRole.Helper),
        )
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { CollectionSwitcher(members, "one") { id -> picked = id } } }
        }
        app.onNodeWithText("Hjemme").assertIsSelected()
        app.onNodeWithText("Ejer").assertIsDisplayed()
        app.onNodeWithText("Kan logge pleje").assertIsDisplayed()
        app.onNodeWithText("Kontor").performClick()
        assertEquals("two", picked)
    }
}
