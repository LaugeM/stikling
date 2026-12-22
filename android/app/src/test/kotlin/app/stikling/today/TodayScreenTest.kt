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
import app.stikling.account.SignIn
import app.stikling.core.care.AwayStretch
import app.stikling.core.model.Attention
import app.stikling.core.model.Plant
import app.stikling.core.today.TodayData
import app.stikling.round.RoundRequest
import org.junit.Assert.assertEquals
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

    private fun show(data: TodayData, start: ((RoundRequest) -> Unit)? = {}) {
        val ui = data.ready()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = start) } }
        }
    }

    private fun returned() = TodayData(
        plants = listOf(Plant("p", nickname = "Fern", attention = Attention("Leaves", day(-7)))),
        stretches = listOf(AwayStretch("trip", day(-6), day(0))),
    )

    @Test
    fun welcomeBackOpensItsOwnRound() {
        var started: RoundRequest? = null
        show(returned()) { started = it }
        app.onNodeWithText("Go round these").assertIsDisplayed().performClick()
        assertEquals(RoundRequest.Back, started)
    }

    private fun showOnePlant(data: TodayData, one: (() -> Unit)?) {
        val ui = data.ready()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = null, onOnePlant = one) } }
        }
    }

    @Test
    fun justOnePlantIsOfferedAndOpens() {
        var opened = 0
        showOnePlant(careData(1)) { opened++ }
        app.onNodeWithText("One plant to look at, no list").assertIsDisplayed()
        app.onNodeWithText("Just one plant").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun justOnePlantIsNotOfferedWithoutAccessOrWhileAway() {
        showOnePlant(careData(1), null)
        app.onNodeWithText("Just one plant").assertDoesNotExist()
        assertEquals(true, careData(1).ready().onePlant)
        val away = TodayData(
            plants = listOf(Plant("p", nickname = "Fern")),
            stretches = listOf(AwayStretch("trip", day(-1), day(3))),
        )
        assertEquals(false, away.ready().onePlant)
    }

    @Test
    fun welcomeBackIsReadOnlyWithoutRoundAccess() {
        show(returned(), null)
        app.onNodeWithText("Welcome back").assertIsDisplayed()
        app.onNodeWithText("Go round these").assertDoesNotExist()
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
    fun aWideDarkScreenShowsTheDanishTripPollenAndReservations() {
        show(flowerData().copy(stretches = listOf(AwayStretch("trip", day(1), day(8)))))
        app.onNodeWithText("Ude fra og med fredag", substring = true).assertIsDisplayed()
        val list = app.onNode(hasScrollToIndexAction())
        for (detail in listOf("Pollen fra Rose. Samlet for 3 dage siden · fryser", "Reserveret til Kim")) {
            val row = hasContentDescription(detail, substring = true)
            list.performScrollToNode(row)
            app.onNode(row).assertIsDisplayed()
        }
    }

    @Test
    fun anEndedSignInIsSaidAboveTheRestOfToday() {
        val ui = careData(1).ready()
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { TodayScreen(ui, onStartRound = null, signInEnded = SignIn(busy = false, failed = true) {}) }
            }
        }
        app.onNodeWithText("You've been signed out").assertIsDisplayed()
        app.onNodeWithText("Sign-in didn't finish. Try again.").assertIsDisplayed()
        app.onNodeWithText(ui.counts).assertIsDisplayed()
    }
}
