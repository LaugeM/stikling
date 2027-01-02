package app.stikling.guides

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.guides.CareGuide
import app.stikling.core.model.GrowingMedium
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Opening the semi-hydro guide from a plant offers to follow that plant's move, as on the web. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideTrackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    private fun label(res: Int, vararg with: Any) = app.getString(res, *with)

    private fun await(text: String) = ui.waitUntil("Shows $text", 10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    /** The guide as a plant's page opens it, with what is done at its end for that plant. */
    private fun openGuide(tracked: TrackedPlant?) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    GuideLink(CareGuide.SemiHydro.id, label(R.string.care_guide_semi_hydro), "Back to Fern", GrowingMedium.Soil, tracked)
                }
            }
        }
        ui.onNodeWithText(label(R.string.care_guide_semi_hydro)).performClick()
        await("Moving a plant to semi-hydro")
    }

    @Test
    fun aPlantThatIsNotMovingIsOfferedToStartTheMove() {
        var started = 0
        openGuide(TrackedPlant("Fern", start = { started++ }))
        ui.onNodeWithText(label(R.string.guides_track_start, "Fern")).performScrollTo()
            .assert(hasClickAction()).performClick()
        // The guide closes so the plant's own sheet under it can be used
        ui.waitUntil(10_000) { started == 1 }
        assertTrue(ui.onAllNodesWithText(label(R.string.guides_track_start, "Fern")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aPlantAlreadyMovingSaysSinceWhenAndLeadsToItsPage() {
        var page = 0
        openGuide(TrackedPlant("Fern", since = LocalDate(2026, 11, 20), page = { page++ }))
        ui.onNodeWithText(label(R.string.guides_track_moving, "Fern", "20 Nov 2026")).performScrollTo()
        ui.onNodeWithText(label(R.string.guides_track_moving_link)).performScrollTo()
            .assert(hasClickAction()).performClick()
        ui.waitUntil(10_000) { page == 1 }
        assertTrue(ui.onAllNodesWithText(label(R.string.guides_track_start, "Fern")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theGuideOpenedWithNoPlantKeepsItsOwnWordsAboutWhereToStart() {
        openGuide(null)
        // The guide's own paragraph about where to start is still there, and nothing is added for a plant it hasn't
        ui.onNodeWithText("To follow a move, open the menu on the plant's page and pick \"Moving to semi-hydro\" under Pot.")
            .performScrollTo()
        assertTrue(ui.onAllNodesWithText(label(R.string.guides_track_moving_link)).fetchSemanticsNodes().isEmpty())
    }
}
