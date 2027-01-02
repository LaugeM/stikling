package app.stikling.problems

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.problems.ProblemRecords.collection
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An entry in a problem's lead-up opens that entry in the diary of the plant's page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LeadUpEntryScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val moved = "Moved house to the sunny room"

    @Before
    fun seed() = runBlocking {
        val store = app.records.open()
        store.collection()
        // A move five days before the problem started, so it is in the lead-up and in the diary of the plant
        store.put(
            "timeline",
            """{"id":"${id(910)}","subjectType":"Plant","subjectId":"${ProblemRecords.fern}","kind":"Change","event":"MovedHouse","text":"$moved","occurredAt":"${day(-5)}T12:00:00Z"}""",
        )
        // Newer notes, so the entry is far enough down the diary that it is drawn only after the jump
        store.put("timeline", *(1..12).map { back ->
            """{"id":"${id(920 + back)}","subjectType":"Plant","subjectId":"${ProblemRecords.fern}","kind":"Note","text":"Note $back","occurredAt":"${day(-back)}T12:00:00Z"}"""
        }.toTypedArray())
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(text: String) = ui.waitUntil("Shows $text", 20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openProblem() {
        // The plant's page opens only while the collection on screen is the open one
        ui.waitUntil(20_000) { app.sync.state.value.active?.space == MainSpaces.collection }
        app.collectionView.value = CollectionView(revision = 1)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val forms = rememberUnsavedForms()
                    UnsavedFormsDialog(forms)
                    CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Problems) {
                        ProblemsRoute("problem:${ProblemRecords.yellow}", ActiveRecords(), CollectionView(revision = 1)) {}
                    }
                }
            }
        }
    }

    @Test
    fun aLeadUpEntryOpensThatEntryInTheDiaryOfThePlant() {
        openProblem()
        await("In the 30 days before")
        ui.onNode(hasText(moved) and hasClickAction()).performScrollTo().performClick()

        // The plant's page is drawn, and the jump brought the entry into view even though other notes are newer
        ui.waitUntil("Leaves the problem", 20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(hasText("In the 30 days before")).fetchSemanticsNodes().isEmpty()
        }
        ui.waitUntil("Scrolls to the entry", 20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching { ui.onNode(hasText(moved)).assertIsDisplayed(); true }.getOrDefault(false)
        }
    }
}
