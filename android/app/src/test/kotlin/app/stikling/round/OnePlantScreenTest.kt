package app.stikling.round

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingTheme
import app.stikling.photos.PhotoFailure
import app.stikling.photos.PhotoResult
import app.stikling.plants.SaveProblem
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
class OnePlantScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val calls = mutableListOf<String>()
    private val actions = object : OnePlantActions {
        override fun addNote(note: OnePlantNote) { calls += "note ${note.text}" }
        override fun lookedOver() { calls += "lookedOver" }
        override fun water() { calls += "water" }
        override fun oneMore() { calls += "oneMore" }
    }

    private fun showing(canLookOver: Boolean) = OnePlantUi.Showing(
        key = "p", name = "Fern", italicName = false, species = null, place = "Kitchen", flag = "Drooping",
        canLookOver = canLookOver, lookedOver = false, watered = false, waterLabel = "Watered", busy = false,
        status = null, description = "Fern, Kitchen", today = LocalDate(2026, 12, 17),
    )

    private val draft = OnePlantDraft()

    private fun show(state: OnePlantUi, adding: OnePlantPhoto? = null, elsewhere: PhotoResult? = null) {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OnePlantScreen(state, actions, onClose = {}, draft = draft, adding = adding, elsewhere = elsewhere) } }
        }
    }

    @Test
    fun photosAddedToAnotherPlantAreNotShownAsAddedToThisOne() {
        show(showing(canLookOver = true), elsewhere = PhotoResult(added = 2, undated = 1))
        app.onNodeWithText("2 photos added.").assertDoesNotExist()

        show(showing(canLookOver = true), elsewhere = PhotoResult(added = 2, failure = PhotoFailure.SubjectGone))
        app.onNodeWithText("2 photos added.").assertDoesNotExist()
        app.onNodeWithText("What the photos were for is no longer here", substring = true).assertExists()
    }

    @Test
    fun anEditorCanLookOverAndWater() {
        show(showing(canLookOver = true))

        app.onNodeWithText("Looked over").assertIsDisplayed().performClick()
        app.onNodeWithText("Watered").assertIsDisplayed().performClick()

        assertEquals(listOf("lookedOver", "water"), calls)
    }

    @Test
    fun aHelperIsNotOfferedLookedOverButCanStillWater() {
        show(showing(canLookOver = false))

        app.onNodeWithContentDescription("Fern, Kitchen").assertIsDisplayed()
        app.onNodeWithText("Looked over").assertDoesNotExist()
        app.onNodeWithText("Watered").assertIsDisplayed().performClick()
        assertEquals(listOf("water"), calls)
    }

    private fun adding(busy: Boolean) = OnePlantPhoto(busy, null, { calls += "take" }, { calls += "choose" })

    @Test
    fun aHelperCanAddANoteAndAPhoto() {
        show(showing(canLookOver = false), adding(busy = false))

        app.onNodeWithText("Photo").performScrollTo().performClick()
        app.onNodeWithText("Take a photo").performClick()
        app.onNodeWithText("Photo").performClick()
        app.onNodeWithText("Choose from gallery").performClick()

        app.onNodeWithText("Note").performScrollTo().performClick()
        app.onNodeWithText("Add note").assertIsNotEnabled()
        app.onNodeWithText("What did you see?").performTextInput("New leaf")
        app.onNodeWithText("Bring it back").performScrollTo().performClick()
        app.onNodeWithText("Don't bring it back").assertExists()
        app.onNodeWithText("Add note").assertIsEnabled().performClick()

        assertEquals(listOf("take", "choose", "note New leaf"), calls)
    }

    @Test
    fun aNoteThatWasNotSavedSaysSoInTheSheetAndStillAfterItIsClosed() {
        draft.start("p")
        draft.note = draft.note!!.copy(text = "New leaf")
        show(showing(canLookOver = true).copy(noteProblem = SaveProblem.Failed))
        val said = "It couldn't be saved. What you wrote is still here, so you can try again."
        app.onNodeWithText(said).assertExists()
        app.onNodeWithText("New leaf").assertExists()

        draft.open = false
        app.waitForIdle()
        app.onNodeWithText(said).assertExists()
        app.onNodeWithText("Note").performScrollTo().performClick()
        app.onNodeWithText("New leaf").assertExists()
    }

    @Test
    fun aNoteForAnotherPlantIsNotSavedOnThisOneButIsNotLost() {
        draft.start("other")
        draft.note = draft.note!!.copy(text = "New leaf")
        show(showing(canLookOver = true))
        // It can still be read and copied, also after a note on this plant is begun
        val said = "A note you wrote about another plant wasn't saved. You can copy it from here."
        app.onNodeWithText(said).assertExists()
        app.onNodeWithText("New leaf").assertExists()
        app.onNodeWithText("Note").performScrollTo().performClick()
        app.onNodeWithText("Add note").assertIsNotEnabled()
        app.onNodeWithText("New leaf").assertExists()
        assertEquals("", draft.of("p")!!.text)
    }

    @Test
    fun aNoteForAPlantThatIsGoneIsStillThereWhenNoPlantIsLeft() {
        draft.start("gone")
        draft.note = draft.note!!.copy(text = "New leaf")
        show(OnePlantUi.Empty("That was every plant."))
        app.onNodeWithText("New leaf").assertExists()
    }

    @Test
    fun onePhotoAtATimeAndThePlantStaysUntilItIsAdded() {
        show(showing(canLookOver = true), adding(busy = true))
        app.onNodeWithText("Photo").assertIsNotEnabled()
        app.onNodeWithText("One more").assertIsNotEnabled()
        app.onNodeWithText("That's enough").assertIsEnabled()
        app.onNodeWithText("Adding photos…").assertExists()
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h300dp")
    fun thePageStaysWhereItWasWhenItStartsOver() {
        val state = mutableStateOf<OnePlantUi>(showing(canLookOver = true))
        val restart = Restart(app)
        restart.show {
            val now by state
            OnePlantScreen(now, actions, onClose = {})
        }
        app.onNodeWithText("Watered").assertIsNotDisplayed()
        app.onNodeWithText("Watered").performScrollTo().assertIsDisplayed()

        restart.stop()
        state.value = OnePlantUi.Loading
        restart.start()
        app.waitForIdle()
        state.value = showing(canLookOver = true)

        app.onNodeWithText("Watered").assertIsDisplayed()
    }
}
