package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.UserSettings
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodaySections
import app.stikling.today.TodayRecords.day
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

/** The notes coming back on Today. Today is 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayComingBackScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val answered = mutableListOf<String>()
    private val opened = mutableListOf<String>()

    private fun note(
        number: Int, text: String, subjectType: SubjectType = SubjectType.Propagation,
    ) = TimelineEntry(
        id = id(number), subjectType = subjectType, subjectId = id(1), kind = TimelineKind.Note, text = text,
        occurredAt = Instant.parse("2025-12-17T12:00:00Z"), comesBackOn = day(0), createdBy = id(3),
    )

    private fun data(settings: UserSettings = UserSettings()) = TodayData(
        propagations = listOf(Propagation(id(1), nickname = "Basil")),
        comingBack = listOf(note(2, "Repot in spring.")),
        settings = settings,
    )

    private fun show(
        data: TodayData, role: CollectionRole = CollectionRole.Editor, person: String? = null, justAnswered: Boolean = false,
    ) {
        val resources = app.activity.resources
        val language = resources.getString(R.string.today_language)
        val sections = TodaySections.forDay(data, today, TimeZone.UTC, TodayRecords.now, language)
        val ui = TodayUiBuilder(resources, language)
            .build(data, sections, role = role, personId = person, zone = TimeZone.UTC) as TodayUi.Ready
        val actions = object : TodayComingBackActions {
            override val state = TodayComingBackState(answered = justAnswered)
            override fun answer(note: ComingBackUi, again: Boolean) {
                answered += "${note.id} $again ${note.comesBackOn}"
            }
            override fun open(page: String) {
                opened += page
            }
        }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = null, comingBack = actions) } }
        }
        app.waitForIdle()
    }

    private fun scrollTo(text: String) = app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))

    @Test
    fun aNoteIsShownWithItsPlantAndDayAndCanBeAnswered() {
        show(data())

        scrollTo("Done")
        app.onNodeWithText("Repot in spring.").assertExists()
        app.onNodeWithText("Written 17 Dec 2025").assertExists()
        app.onNodeWithText("Done").performClick()
        scrollTo("Again next year")
        app.onNodeWithText("Again next year").performClick()
        scrollTo("Basil")
        app.onNodeWithText("Basil").performClick()

        assertEquals(listOf("${id(2)} false ${day(0)}", "${id(2)} true ${day(0)}"), answered)
        assertEquals(listOf("propagation:${id(1)}"), opened)
    }

    @Test
    fun aScreenReaderHearsWhoseNoteAButtonIsForAndMovesOnAfterAnAnswer() {
        show(data(), justAnswered = true)
        scrollTo("Repot in spring.")
        app.mainClock.advanceTimeBy(500)

        app.onNode(hasText("Repot in spring.") and hasText("Written 17 Dec 2025")).assertIsFocused()
        app.onNodeWithContentDescription("Done, Basil, Repot in spring., Written 17 Dec 2025").assertExists()
        app.onNodeWithContentDescription("Again next year, Basil, Repot in spring., Written 17 Dec 2025").assertExists()
    }

    @Test
    fun twoNotesOnOnePlantFromTheSameDayHaveTheirOwnButtonNames() {
        show(data().copy(
            plants = listOf(Plant(id = id(1), nickname = "Basil")),
            propagations = emptyList(),
            comingBack = listOf(
                note(2, "Smells of summer", SubjectType.Plant),
                note(3, "New leaf", SubjectType.Plant),
            ),
        ))

        scrollTo("Smells of summer")
        app.onNodeWithContentDescription("Done, Basil, Smells of summer, Written 17 Dec 2025").assertExists()
        app.onNodeWithContentDescription("Again next year, Basil, Smells of summer, Written 17 Dec 2025").assertExists()
        scrollTo("New leaf")
        app.onNodeWithContentDescription("Done, Basil, New leaf, Written 17 Dec 2025").assertExists()
        app.onNodeWithContentDescription("Again next year, Basil, New leaf, Written 17 Dec 2025").assertExists()
    }

    @Test
    fun aLongNoteOverTwoLinesIsFoldedAndCutForTheButtons() {
        show(data().copy(comingBack = listOf(note(2,
            "A long note with enough words to pass sixty characters\nand a second line that should not be read in full",
        ))))
        scrollTo("Done")

        val spoken = "A long note with enough words to pass sixty characters and a…"
        app.onNodeWithContentDescription("Done, Basil, $spoken, Written 17 Dec 2025").assertExists()
        app.onNodeWithContentDescription("Again next year, Basil, $spoken, Written 17 Dec 2025").assertExists()
    }

    @Test
    fun aCutDoesNotSplitAnEmoji() {
        val text = "12345678901234567890123456789012345678901234567890123456789\uD83D\uDE00 after"
        show(data().copy(comingBack = listOf(note(2, text))))
        scrollTo("Done")

        val spoken = "12345678901234567890123456789012345678901234567890123456789…"
        app.onNodeWithContentDescription("Done, Basil, $spoken, Written 17 Dec 2025").assertExists()
    }

    @Test
    fun aViewerReadsTheNoteAndAHelperAnswersOnlyTheirOwn() {
        show(data(), CollectionRole.Viewer, id(3))
        scrollTo("Repot in spring.")
        app.onNodeWithText("Done").assertDoesNotExist()

        show(data(), CollectionRole.Helper, id(4))
        scrollTo("Repot in spring.")
        app.onNodeWithText("Done").assertDoesNotExist()

        show(data(), CollectionRole.Helper, id(3))
        scrollTo("Done")
        app.onNodeWithText("Done").assertExists()
    }

    @Test
    fun anEasyDayLeavesTheNotesOut() {
        show(data(UserSettings(easyDay = today)))

        app.onNodeWithText("Notes coming back").assertDoesNotExist()
        app.onNodeWithText("Repot in spring.").assertDoesNotExist()
    }
}
