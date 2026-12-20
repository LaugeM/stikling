package app.stikling.round

import android.os.Looper
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnePlantViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun OnePlantViewModel.waitFor(what: (OnePlantUi) -> Boolean): OnePlantUi {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what(state.value) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return state.value
    }

    @Test
    fun aCollectionWithNoPlantsSaysThereAreNoneToLookAtYet() {
        val viewModel = OnePlantViewModel(app, clock)
        assertEquals(OnePlantUi.Loading, viewModel.state.value)

        val empty = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty

        assertEquals("There are no plants to look at yet.", empty.message)
    }

    @Test
    fun theFlaggedPlantShowsFirstAndAnswersWriteToTheAppsStore() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Drooping","since":"${day(-3)}"}}""")
            store.put("plants", """{"id":"${id(2)}","genus":"monstera","species":"deliciosa"}""")
        }
        val viewModel = OnePlantViewModel(app, clock)

        val shown = viewModel.waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing
        assertEquals("Fern", shown.name)
        assertEquals("Drooping", shown.flag)
        assertEquals("Watered", shown.waterLabel)

        viewModel.lookedOver()
        val looked = viewModel.waitFor { it is OnePlantUi.Showing && it.lookedOver && !it.busy } as OnePlantUi.Showing
        assertEquals("Fern", looked.name)
        val entries = runBlocking { app.records.open().list(MainSpaces.collection, "timeline") }
        assertEquals(1, entries.size)

        viewModel.oneMore()
        val next = viewModel.waitFor { it is OnePlantUi.Showing && it.name != "Fern" && !it.busy } as OnePlantUi.Showing
        assertEquals("Monstera deliciosa", next.name)
        assertTrue(next.italicName)

        viewModel.oneMore()
        val all = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty
        assertEquals("That was every plant.", all.message)
    }

    @Test
    fun aHelperIsNotOfferedLookedOverButAnEditorIs() {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        val editor = ActiveRecords(Login(null), id(98), id(96), CollectionRole.Editor)
        runBlocking {
            val store = app.records.open()
            for (who in listOf(helper, editor)) {
                store.saveLocal(listOf(TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", who.space)))
            }
        }

        val forHelper = OnePlantViewModel(app, clock, helper).waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing
        val forEditor = OnePlantViewModel(app, clock, editor).waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing

        assertEquals(false, forHelper.canLookOver)
        assertEquals(true, forEditor.canLookOver)
    }

    @Test
    fun awayTimeSaysSo() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
            store.put("awayStretches", """{"id":"${id(70)}","from":"${day(-1)}","until":"${day(3)}","kind":"Away"}""")
        }
        val viewModel = OnePlantViewModel(app, clock)

        val empty = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty

        assertEquals("You're away, so there's nothing to look at.", empty.message)
    }
}
