package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.care.AwayStretch
import app.stikling.core.today.TodayData
import app.stikling.today.TodayRecords.day
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun show(data: TodayData) {
        val ui = data.ready()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = {}) } }
        }
    }

    @Test
    fun showAllOnlyExpandsTheGroupAboveIt() {
        show(careData(6))
        val list = app.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Show all 6"))
        app.onNodeWithContentDescription("Fern 6, Fertilise", substring = true).assertDoesNotExist()
        app.onAllNodesWithText("Show all 6").onFirst().performClick()
        val sixth = hasContentDescription("Fern 6, Fertilise · first time")
        list.performScrollToNode(sixth)
        app.onNode(sixth).assertIsDisplayed()

        list.performScrollToNode(hasText("Show all 6"))
        app.onNodeWithContentDescription("Fern 6, Rotate", substring = true).assertDoesNotExist()
        app.onNodeWithText("Show all 6").performClick()
        val coming = hasContentDescription("Fern 6, Rotate · due tomorrow · first time")
        list.performScrollToNode(coming)
        app.onNode(coming).assertIsDisplayed()
    }

    @Test
    fun theAwayBarAnnouncesTheVisits() {
        show(flowerData().copy(stretches = listOf(AwayStretch("trip", day(-2), day(5)))))
        app.onNodeWithText("Dots are the sitter's visits").assertIsDisplayed()
        app.onNodeWithContentDescription("15 December to 22 December, today is day 3 of 7, 1 visit").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w900dp-h640dp-night")
    fun aWideDarkScreenShowsTheDanishRemindersPollenAndReservations() {
        show(flowerData().copy(stretches = listOf(AwayStretch("trip", day(1), day(8)))))
        app.onNodeWithText("Ude fra og med fredag", substring = true).assertIsDisplayed()
        app.onNodeWithText("Ingen sikkerhedskopi endnu.", substring = true).assertIsDisplayed()
        val list = app.onNode(hasScrollToIndexAction())
        for (detail in listOf("Pollen fra Rose. Samlet for 3 dage siden · fryser", "Reserveret til Kim")) {
            val row = hasContentDescription(detail, substring = true)
            list.performScrollToNode(row)
            app.onNode(row).assertIsDisplayed()
        }
    }
}
