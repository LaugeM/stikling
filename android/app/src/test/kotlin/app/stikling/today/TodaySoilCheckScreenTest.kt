package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.ReadRecords
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import app.stikling.today.TodayRecords.weeklyWatering
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Read local plants and care through Today's production loader; open its real disclosure. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodaySoilCheckScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val kept = ReadRecords()

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun soilCheckInCentimetresFoldsOutInTodayOrderAndRefreshesAfterWatering() = checkBoard(inches = false)

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun danishSoilCheckUsesTheChosenInchesNotTheLanguageDefault() = checkBoard(inches = true)

    private fun checkBoard(inches: Boolean) {
        val r = app.activity.resources
        val language = r.getString(R.string.today_language)
        runBlocking {
            store.saveLocal(listOf(record("settings",
                """{"id":"$SETTINGS_ID","wateringReminder":true,"lengths":"${if (inches) "Inches" else "Centimetres"}"}""", owner.person)))
            // Soak comes first by name. Top is due later and has no line here.
            val methods = listOf("Soak", "Bottom", "Soak", "Top")
            for ((i, method) in methods.withIndex()) {
                store.put("plants", """{"id":"${id(i + 1)}","nickname":"P$i","waterBy":"$method"}""")
                store.weeklyWatering(i + 1, ago = if (method == "Top") 6 else 14)
            }
        }
        fun read() = runBlocking {
            TodayUiBuilder(r, language).load(store, owner, TimeZone.UTC, TodayRecords.now, null, kept) as TodayUi.Ready
        }
        var state by mutableStateOf(read())
        val lines = listOf(
            R.string.today_soil_check_bottom, R.string.today_soil_check_soak,
            if (inches) R.string.today_soil_check_finger_inches else R.string.today_soil_check_finger,
            R.string.today_soil_check_skewer, R.string.today_soil_check_lift, R.string.today_soil_check_meter,
        ).map { r.getString(it) }
        assertEquals(lines, state.todo.single { it.key == "water" }.soilChecks)
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { TodayScreen(state, onStartRound = null, collection = owner.space.id) }
        } }
        val title = r.getString(R.string.today_soil_check_title)
        fun scrollTo(value: String) = app.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(value))
        scrollTo(title)
        app.onNodeWithText(lines.first()).assertDoesNotExist()
        app.onNodeWithText(title).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performClick()
        app.onNodeWithText(title).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        for (line in lines) {
            scrollTo(line)
            val layout = mutableListOf<TextLayoutResult>()
            app.onNodeWithText(line, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse(text.didOverflowHeight)
            assertTrue(text.lineCount > 0)
            for (i in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(i))
                assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
            }
        }
        scrollTo(title)
        app.onNodeWithText(title).performClick()
        app.onNodeWithText(lines.first()).assertDoesNotExist()
        runBlocking {
            for (i in 1..3) store.put("careLogs",
                """{"id":"${id(800 + i)}","plantId":"${id(i)}","kind":"Watered","occurredOn":"${TodayRecords.today}"}""")
        }
        val after = read()
        assertTrue(after.todo.single { it.key == "water" }.soilChecks.isEmpty())
        app.runOnIdle { state = after }
        // Top still appears under Coming up, but a completed or future row must not leave the fold behind.
        scrollTo(r.getString(R.string.today_coming_up).uppercase())
        app.onNodeWithText(title).assertDoesNotExist()
    }
}
