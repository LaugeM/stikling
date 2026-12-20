package app.stikling.today

import android.os.Looper
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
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
class TodayViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun TodayViewModel.load(): TodayUi {
        refresh()
        val deadline = System.currentTimeMillis() + 20_000
        while (state.value == TodayUi.Loading && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return state.value
    }

    @Test
    fun aLoadReadsTheAppsStore() {
        runBlocking { app.records.open().put("plants", TodayRecords.monstera()) }
        val viewModel = TodayViewModel(app, clock)
        assertEquals(TodayUi.Loading, viewModel.state.value)

        val ui = viewModel.load() as TodayUi.Ready

        assertEquals("Thursday 17 December", ui.date)
        assertEquals("1 plant · 0 propagations going", ui.counts)
    }

    @Test
    fun reminderUsesOnlyThisCollectionsLastCompleteBackupDay() {
        runBlocking { app.records.open().put("plants", TodayRecords.monstera()) }
        val space = MainSpaces.collection
        fun reminder() = (TodayViewModel(app, clock).load() as TodayUi.Ready).backup
        app.backupDays.save(space.copy(id = "other"), TodayRecords.day(0))
        assertEquals("No backup yet. Your plants live on this device only.", reminder())
        app.backupDays.save(space, TodayRecords.day(-29))
        assertEquals(null, reminder())
        app.backupDays.save(space, TodayRecords.day(-30))
        assertTrue(reminder()!!.contains("30 days"))
    }

    @Test
    fun aRecordThatCannotBeReadFailsTheLoad() {
        runBlocking { app.records.open().put("plants", """{"id":"${TodayRecords.id(1)}","medium":"Nothing"}""") }

        val ui = TodayViewModel(app, clock).load()

        assertTrue(ui is TodayUi.Failed)
    }
}
