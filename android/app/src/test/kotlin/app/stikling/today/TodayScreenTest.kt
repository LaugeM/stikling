package app.stikling.today

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.settle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import app.stikling.problems.LocalOpenProblem
import app.stikling.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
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

    @Test fun theYearOpensFromTheEndOfToday() {
        var opened = false
        val state = TodayUi.Ready("Monday", "2 plants", null, null, null, emptyList(), null)
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(state, null, onYear = { opened = true }) } }
        }
        app.onNodeWithText("Your year so far").performClick()
        assertEquals(true, opened)
    }

    @Test fun recordCrossHasTheSameGapBelowItAsTheOtherFlowerRows() {
        val flowers = SectionUi("flowers", "Flowers", rows = listOf(
            RowUi("a", "One", thumb = Thumb(ThumbKind.Plant), description = "First flowering plant",
                open = "plant:a", recordCross = "breeding:crosses/new?pod=a"),
            RowUi("b", "Two", thumb = Thumb(ThumbKind.Plant), description = "Second flowering plant", open = "plant:b")))
        val state = TodayUi.Ready("Monday", "2 plants", null, null, null, listOf(flowers), null)
        var route = ""
        app.activityRule.scenario.onActivity { it.setContent {
            StiklingTheme { CompositionLocalProvider(LocalOpenProblem provides { route = it }) {
                TodayScreen(state, onStartRound = null)
            } }
        } }
        app.onNode(hasScrollToIndexAction()).performScrollToKey("flowers:a")
        val button = app.onNodeWithText(app.activity.getString(R.string.breeding_nav_record))
        val next = app.onNode(hasContentDescription("Second flowering plant"))
        val gap = next.getUnclippedBoundsInRoot().top - button.getUnclippedBoundsInRoot().bottom
        org.junit.Assert.assertTrue("Gap below Record a cross: " + gap, gap >= 9.dp)
        button.performClick()
        org.junit.Assert.assertEquals("breeding:crosses/new?pod=a", route)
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
    fun savingAnEasyDayDisablesOnlyItsOwnButton() {
        val data = careData(1)
        var ui by mutableStateOf(data.ready())
        val saving = EasyDay(null, saving = true) { error("Already saving") }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = null, onOnePlant = {}, easyDay = saving) } }
        }
        app.onNodeWithText("Easy day").assertIsNotEnabled()
        app.onNodeWithText("Just one plant").assertIsEnabled()
        app.runOnIdle { ui = data.copy(settings = data.settings.copy(easyDay = day(0))).ready() }
        app.onNodeWithText("Show everything").assertIsNotEnabled()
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

    private fun showFirstRun(
        onAddPlant: (() -> Unit)? = null,
        signIn: SignIn? = null,
        canEdit: Boolean = true,
        signInEnded: SignIn? = null,
    ) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    TodayScreen(TodayUi.FirstRun("Thursday 17 December"), onStartRound = null,
                        onAddPlant = onAddPlant, signIn = signIn, canEdit = canEdit, signInEnded = signInEnded)
                }
            }
        }
    }

    @Test
    fun firstRunSignedOutShowsBothButtonsAndEachCallsItsCallback() {
        var added = 0
        var started = 0
        showFirstRun(onAddPlant = { added++ }, signIn = SignIn(busy = false, failed = false) { started++ })
        app.onNodeWithText("Add plant").assertIsDisplayed().performClick()
        assertEquals(1, added)
        app.onNodeWithText("Sign in").assertIsDisplayed().performClick()
        assertEquals(1, started)
    }

    @Test
    fun firstRunSignedInShowsOnlyAddPlant() {
        var added = 0
        showFirstRun(onAddPlant = { added++ })
        app.onNodeWithText("Add plant").assertIsDisplayed().performClick()
        assertEquals(1, added)
        app.onNodeWithText("Sign in").assertDoesNotExist()
    }

    @Test
    fun firstRunWithoutEditAccessStatesTheEmptyCollectionAndShowsNoButton() {
        showFirstRun(onAddPlant = {}, signIn = SignIn(busy = false, failed = false) {}, canEdit = false)
        app.onNodeWithText("Nothing here yet. Nobody has added any plants.").assertIsDisplayed()
        app.onNodeWithText("Start with a plant").assertDoesNotExist()
        app.onNodeWithText("Add plant").assertDoesNotExist()
        app.onNodeWithText("Sign in").assertDoesNotExist()
    }

    @Test
    fun anEndedSignInShowsItsCardInsteadOfTheFirstRunCard() {
        showFirstRun(onAddPlant = {}, signIn = SignIn(busy = false, failed = false) {},
            signInEnded = SignIn(busy = false, failed = true) {})
        app.onNodeWithText("You've been signed out").assertIsDisplayed()
        app.onNodeWithText("Start with a plant").assertDoesNotExist()
        app.onNodeWithText("Add plant").assertDoesNotExist()
    }

    private fun showNotices(tooOld: Boolean, signIn: SignIn? = null, ui: TodayUi = careData(1).ready()) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { TodayScreen(ui, onStartRound = null, signInEnded = signIn, tooOld = tooOld) }
            }
        }
    }

    @Test
    fun aVersionTooOldToSyncIsSaidWithoutAButton() {
        showNotices(tooOld = true)
        app.onNodeWithText(
            "This version of Stikling is too old to sync. Update the app. Everything you have saved is still " +
                "on this phone, and your changes are sent after the update.",
        ).assertIsDisplayed()
        app.onNodeWithText("Sign in").assertDoesNotExist()
        showNotices(tooOld = true, ui = TodayUi.FirstRun("Thursday 17 December"))
        app.onNodeWithText("too old to sync", substring = true).assertIsDisplayed()
        app.onNodeWithText("Start with a plant").assertExists()
    }

    @Test
    fun theSignInNoticeIsTheOnlyOneWhenBothApply() {
        showNotices(tooOld = true, signIn = SignIn(busy = false, failed = false) {})
        app.onNodeWithText("You've been signed out").assertIsDisplayed()
        app.onNodeWithText("too old to sync", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
    fun theNoticeAndTheUnreadableLineAreInDanish() {
        showNotices(tooOld = true, ui = careData(1).copy(unreadable = 2).ready())
        app.onNodeWithText(
            "Denne version af Stikling er for gammel til at synkronisere. Opdater appen. Alt du har gemt " +
                "ligger stadig på telefonen, og dine ændringer bliver sendt efter opdateringen.",
        ).assertIsDisplayed()
        app.onNodeWithText(
            "2 poster kunne ikke læses og er udeladt her. En nyere version af appen kan måske læse dem. " +
                "De er stadig gemt.",
        ).assertIsDisplayed()
    }

    @Test
    fun theUnreadableLineCountsOneAndSeveral() {
        showNotices(tooOld = false, ui = careData(1).copy(unreadable = 1).ready())
        app.onNodeWithText(
            "1 record couldn't be read, so it is left out here. A newer version of the app may be able to " +
                "read it. It is still saved.",
        ).assertIsDisplayed()
        showNotices(tooOld = false, ui = careData(1).copy(unreadable = 3).ready())
        app.onNodeWithText(
            "3 records couldn't be read, so they are left out here. A newer version of the app may be able " +
                "to read them. They are still saved.",
        ).assertIsDisplayed()
        showNotices(tooOld = false)
        app.onNodeWithText("couldn't be read", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h400dp")
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val data = careData(6).ready()
        var ui by mutableStateOf<TodayUi>(data)
        val restart = Restart(app)
        restart.show { TodayScreen(ui, onStartRound = null, collection = "collection") }
        app.settle()
        val far = app.scrollFar(hasContentDescription("Fern 5, Fertilise · first time"))

        restart.stop()
        ui = TodayUi.Loading
        restart.start()
        app.settle()
        app.runOnIdle { ui = data }

        app.assertKept(far)
    }
}
