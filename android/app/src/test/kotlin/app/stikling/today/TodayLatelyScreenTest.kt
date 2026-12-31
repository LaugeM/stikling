package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApp
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodaySections
import app.stikling.problems.LocalOpenProblem
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.today
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Lately list and the line about photos waiting on Today. Today is 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayLatelyScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val opened = mutableListOf<String>()
    private var addPhotosOpened = 0

    private fun entry(
        number: Int, subject: Int, text: String?, occurredAt: String, kind: TimelineKind = TimelineKind.Note,
        subjectType: SubjectType = SubjectType.Plant,
    ) = TimelineEntry(
        id = id(number), subjectId = id(subject), subjectType = subjectType, kind = kind, text = text,
        occurredAt = Instant.parse(occurredAt),
    )

    private fun show(
        data: TodayData, role: CollectionRole = CollectionRole.Editor, waitingPhotos: Int = 0,
    ) {
        val resources = app.activity.resources
        val language = resources.getString(R.string.today_language)
        val sections = TodaySections.forDay(data, today, TimeZone.UTC, TodayRecords.now, language)
        val ui = TodayUiBuilder(resources, language)
            .build(data, sections, role = role, zone = TimeZone.UTC) as TodayUi.Ready
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalOpenProblem provides { page -> opened += page }) {
                        TodayScreen(ui, onStartRound = null, onAddPhotos = { addPhotosOpened++ }, waitingPhotos = waitingPhotos)
                    }
                }
            }
        }
        app.waitForIdle()
    }

    private fun scrollTo(matcher: SemanticsMatcher) =
        app.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)

    @Test
    fun aLatelyRowReadsAsOneSentenceAndOpensThePlant() {
        show(TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern")),
            entries = listOf(entry(10, 1, "Repotted into a bigger pot", "2026-12-17T09:00:00Z")),
        ))
        val description = "Fern, Repotted into a bigger pot, today"
        scrollTo(hasContentDescription(description))
        app.onNodeWithContentDescription(description).performClick()
        assertEquals(listOf("plant:${id(1)}"), opened)
    }

    @Test
    fun aLatelyRowOnAPropagationOpensThePropagation() {
        show(TodayData(
            propagations = listOf(Propagation(id(3), nickname = "Jar")),
            entries = listOf(entry(11, 3, "Rooted", "2026-12-16T09:00:00Z", subjectType = SubjectType.Propagation)),
        ))
        val description = "Jar, Rooted, yesterday"
        scrollTo(hasContentDescription(description))
        app.onNodeWithContentDescription(description).performClick()
        assertEquals(listOf("propagation:${id(3)}"), opened)
    }

    @Test
    fun theEmptyTextStandsWhenNothingWasWritten() {
        show(TodayData(plants = listOf(Plant(id(1), nickname = "Fern"))))
        scrollTo(hasText("Nothing written down in the last 30 days. Notes and photos you add to a plant or propagation show up here."))
        app.onNodeWithText("LATELY").assertExists()
    }

    @Test
    fun theWaitingLineShowsTheCountAndOpensAddPhotos() {
        show(TodayData(plants = listOf(Plant(id(1), nickname = "Fern"))), waitingPhotos = 2)
        app.onNodeWithText("2 photos to sort").assertExists()
        app.onNodeWithText("Sort").performClick()
        assertEquals(1, addPhotosOpened)
    }

    @Test
    fun theWaitingLineIsNotShownWithNoneWaiting() {
        show(TodayData(plants = listOf(Plant(id(1), nickname = "Fern"))))
        app.onNodeWithText("2 photos to sort").assertDoesNotExist()
        app.onNodeWithText("Sort").assertDoesNotExist()
    }

    @Test
    fun aRoleChangeHidesSortBeforeTheBoardReloads() {
        val owner = ActiveRecords(Login(null), id(80), id(81), CollectionRole.Helper)
        val live = mutableStateOf(owner)
        val resources = app.activity.resources
        val data = TodayData(plants = listOf(Plant(id(1), nickname = "Fern")))
        val sections = TodaySections.forDay(data, today, TimeZone.UTC, TodayRecords.now, "en")
        val previous = TodayUiBuilder(resources, "en").build(data, sections, role = CollectionRole.Helper)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    StiklingApp((activity.application as StiklingApplication).account, previous,
                        SyncStatus(signedIn = true, localLoaded = true, active = live.value), {}, CollectionView(owner.space),
                        plants = { _, _ -> }, onStartRound = {}, systemColours = false, systemColoursAvailable = false,
                        onSystemColoursChanged = {}, onAddPhotos = { addPhotosOpened++ }, waitingPhotos = 1)
                }
            }
        }
        scrollTo(hasText("Sort"))
        app.onNodeWithText("Sort").performClick()
        assertEquals(1, addPhotosOpened)
        app.runOnIdle { live.value = owner.copy(role = CollectionRole.Viewer) }
        app.onNodeWithText("Sort").assertDoesNotExist()
        app.onNodeWithText("1 photo to sort").assertDoesNotExist()
    }

    @Test
    fun theWaitingLineIsNotShownForAViewer() {
        show(TodayData(plants = listOf(Plant(id(1), nickname = "Fern"))), role = CollectionRole.Viewer, waitingPhotos = 2)
        app.onNodeWithText("2 photos to sort").assertDoesNotExist()
    }
}
