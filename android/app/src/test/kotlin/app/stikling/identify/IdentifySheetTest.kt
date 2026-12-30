package app.stikling.identify

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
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
    fun onePhotoIsReadAsPhotoOnce() {
        openWithPhotos("2026-05-03T12:00:00Z")
        ui.onNodeWithContentDescription("Photo").assertHasClickAction()
    }

    @Test
    fun severalPhotosAreToldApartByNumberAndDate() {
        openWithPhotos("2026-05-03T12:00:00Z", "2026-05-01T12:00:00Z")
        ui.onNodeWithContentDescription("Photo 1, taken on 3 May 2026").assertHasClickAction()
        ui.onNodeWithContentDescription("Photo 2, taken on 1 May 2026").assertHasClickAction()
    }

    /** The sheet of a plant with a saved photo from each of [taken], whose files aren't on the phone. */
    private fun openWithPhotos(vararg taken: String) {
        val app = ui.activity.application as StiklingApplication
        val editor = ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Editor)
        app.testStatus().value = app.testStatus().value.copy(active = editor)
        val photos = taken.mapIndexed { index, at ->
            "photos" to """{"id":"${id(100 + index)}","subjectId":"${id(1)}","subjectType":"Plant","takenAt":"$at"}"""
        }
        runBlocking {
            app.records.open().saveLocal((photos + ("plants" to """{"id":"${id(1)}","nickname":"Fern"}"""))
                .map { RawRecord.read(editor.space, it.first, it.second) })
        }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { IdentifyButton(id(1), SubjectType.Plant) {} } }
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Find the name from a photo").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Find the name from a photo").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Or use a photo you already have here").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aSignedOutFormExplainsBeforeAnyPhotoIsChosen() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { IdentifyButton(id(1), SubjectType.Plant) {} }
            }
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Find the name from a photo").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Find the name from a photo").performClick()
        ui.onNodeWithText("Sign in to find a plant’s name from a photo.").assertExists()
        ui.onNodeWithText("Take a photo").assertDoesNotExist()
        ui.onNodeWithText("Choose from gallery").assertDoesNotExist()
    }
}
