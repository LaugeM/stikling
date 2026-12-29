package app.stikling.identify

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdentifySheetTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeStore() = runBlocking { (ui.activity.application as StiklingApplication).records.close() }

    @Test
    fun onlyATapPicksANameAndKeepingThePhotoIsSeparate() {
        val matches = listOf(
            Suggestion("Aloe", "vera", 0.5, listOf("Aloe")),
            Suggestion("Aloe", "ferox", 0.15),
            Suggestion("Aloe", "arborescens", 0.14),
        )
        var picked: Suggestion? = null
        var keep by mutableStateOf(false)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    Column {
                        IdentificationResults(Answer(matches), true, keep, { keep = it }, true) { picked = it }
                    }
                }
            }
        }
        for (label in listOf("Good match", "Possible", "Long shot")) ui.onNodeWithText(label).assertExists()
        ui.onNodeWithText("Keep this photo on the plant").assertIsOff().performClick()
        ui.runOnIdle {
            assertTrue(keep)
            assertNull(picked)
        }
        ui.onNodeWithText("Aloe ferox").performClick()
        ui.runOnIdle { assertEquals(matches[1], picked) }
    }

    @Test
    fun aSignedOutFormExplainsBeforeAnyPhotoIsChosen() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { IdentifyButton(app.stikling.today.TodayRecords.id(1), SubjectType.Plant, draft = true) {} }
            }
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Find the name from a photo").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Find the name from a photo").performClick()
        ui.onNodeWithText("Sign in to find a plant’s name from a photo.").assertExists()
        ui.onNodeWithText("Take a photo").assertDoesNotExist()
        ui.onNodeWithText("Choose from gallery").assertDoesNotExist()
    }
}
