package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.model.SETTINGS_ID
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Start at the actual Today list, not the individual cards. Rebuild from local records after both buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayMemoriesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val clock = object : Clock { override fun now() = Instant.parse("2027-01-02T12:00:00Z") }
    private val session = MemorySession(store, owner, { owner }, clock, TimeZone.UTC, recheck = { error("Offline") }, saved = {}, local = NoDeviceYearChoice)

    private fun seed() = runBlocking {
        val plants = (1..6).map { record("plants", """{"id":"${id(it)}","nickname":"P$it","acquiredOn":"2024-12-29"}""") }
        val added = record("plants", """{"id":"${id(7)}","nickname":"New","acquiredOn":"2026"}""")
        fun photo(n: Int, date: String) = record("photos",
            """{"id":"${id(n)}","subjectId":"${id(1)}","takenAt":"${date}T12:00:00Z","description":"Photo $n","frame":{"x":0.2,"zoom":2}}""")
        val settings = record("settings", """{"id":"$SETTINGS_ID","dates":"YearFirst","future":7}""", owner.person)
        store.saveLocal(plants + listOf(added, photo(10, "2026-01-02"), photo(11, "2026-11-18")))
        store.saveLocal(listOf(settings))
    }

    private fun read() = runBlocking {
        val r = ui.activity.resources
        TodayUiBuilder(r, r.getString(R.string.today_language)).load(store, owner, TimeZone.UTC, clock.now(), null) as TodayUi.Ready
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun januaryFromTodayInEnglish() = tryJanuary()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun januaryFromTodayInDanish() = tryJanuary()

    private fun tryJanuary() {
        seed()
        val r = ui.activity.resources
        var state by mutableStateOf(read())
        var openedPlant: String? = null
        var openedYear: Int? = -1
        var offered: MemoryPair? = null
        val actions = MemoryActions(
            openPlant = { openedPlant = it },
            dismiss = { shown -> runBlocking { session.dismiss(shown) }; state = read() },
            hide = { year -> runBlocking { session.hide(year) }; state = read() },
            share = { offered = it }, thumbnail = { null }, busy = null, error = null, revision = 0,
        )
        ui.activityRule.scenario.onActivity { it.setContent {
            StiklingTheme { TodayScreen(state, null, onYear = { openedYear = it }, memoryActions = actions) }
        } }
        fun bring(label: String) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        }
        fun whole(label: String) {
            bring(label)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse(text.didOverflowHeight)
            assertTrue(text.lineCount > 0)
            for (i in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(i))
                assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
            }
        }
        fun press(label: String) { bring(label); ui.onNodeWithText(label).performClick() }
        val memory = state.lookBack!!.memory!!
        assertEquals("2026-01-02", memory.before.date)
        whole(r.getString(R.string.memory_year))
        whole(memory.before.caption)
        press(memory.name)
        assertEquals(id(1), openedPlant)
        press(r.getString(R.string.memory_before_after))
        assertEquals(listOf(id(10), id(11)), listOf(offered!!.before.id, offered!!.after.id))
        assertEquals(2.0, offered!!.before.frame.zoom, 0.0)

        whole(r.getString(R.string.memory_anniversary_other, 6))
        whole(r.getString(R.string.memory_more, 1))
        press(r.getString(R.string.memory_dismiss))
        assertTrue(read().lookBack!!.anniversaries.isEmpty())
        assertEquals(6, runBlocking { store.list(owner.space, "putOffs").size })

        whole(r.getString(R.string.memory_promo, 2026))
        press(r.getString(R.string.memory_see))
        assertEquals(2026, openedYear)
        press(r.getString(R.string.memory_hide))
        press(r.getString(R.string.memory_so_far))
        assertNull(openedYear)
        val reopened = read().lookBack!!
        assertNull(reopened.year)
        assertTrue(reopened.anniversaries.isEmpty())
        assertEquals(memory, reopened.memory)
    }

    @Test fun aStatsFieldFromAnotherVersionCannotTakeDownToday() {
        seed()
        runBlocking {
            store.saveLocal(listOf(record("plants", """{"id":"${id(7)}","acquiredOn":"2026","origin":"UnknownFutureOrigin"}""")))
        }
        val fresh = read().lookBack!!
        assertNotNull(fresh.memory)
        assertEquals(6, fresh.anniversaries.size)
        assertNull(fresh.year)
    }

    @Test fun noSeasonTileForOneCardAndNoneOfThisOnAnEasyDay() {
        seed()
        runBlocking {
            store.saveLocal(listOf(record("plants", """{"id":"${id(7)}","acquiredOn":"2019"}"""),
                record("photos", """{"id":"${id(11)}","deletedAt":"2026-11-19T12:00:00Z"}""")))
        }
        assertNull(read().lookBack!!.year)
        runBlocking {
            store.saveLocal(listOf(record("settings", """{"id":"$SETTINGS_ID","easyDay":"2027-01-02"}""", owner.person)))
        }
        assertFalse(read().showLookBack)
        assertNull(read().lookBack)
    }
}
