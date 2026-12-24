package app.stikling.today

import android.os.Looper
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Counts the writes begun, and can fail the saving. */
private class CountedStore(private val inner: RecordStore) : RecordStore by inner {
    val writes = AtomicInteger()
    var fails = false

    override suspend fun <T> withPullLock(block: suspend () -> T): T {
        writes.incrementAndGet()
        return inner.withPullLock(block)
    }

    override suspend fun saveLocal(records: List<RawRecord>) {
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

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

    /** Runs the main looper until [condition] holds, so a launched coroutine can finish. */
    private fun idleUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun awayStretch(kind: String = "Away") =
        """{"id":"${TodayRecords.id(2)}","from":"${TodayRecords.day(-2)}","until":"${TodayRecords.day(3)}","kind":"$kind"}"""

    private suspend fun storedUntil(): String? =
        app.records.open().find(RecordKey(MainSpaces.collection, "awayStretches", TodayRecords.id(2)))
            ?.data?.get("until")?.toString()?.trim('"')

    private fun countedStore() = CountedStore(runBlocking { app.records.open() })

    @Test
    fun imBackTwoCallsAtOnceWriteOnce() {
        runBlocking { app.records.open().put("awayStretches", awayStretch()) }
        val store = countedStore()
        // The first call can otherwise be finished before the second one is made
        val bothAsked = CompletableDeferred<Unit>()
        val viewModel = TodayViewModel(app, clock) {
            bothAsked.await()
            store
        }
        val active = runBlocking { app.sync.active() }

        viewModel.imBack(active)
        viewModel.imBack(active)
        bothAsked.complete(Unit)
        idleUntil { !viewModel.awayState.value.busy }
        // A second write would still be on its way, so the looper gets time to run it
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(1, store.writes.get())
        assertEquals(TodayRecords.day(0).toString(), runBlocking { storedUntil() })
        assertFalse(viewModel.awayState.value.failed)
    }

    @Test
    fun imBackAFailedStoreGivesFailedAndCanBeTriedAgain() {
        runBlocking { app.records.open().put("awayStretches", awayStretch()) }
        val store = countedStore().apply { fails = true }
        val viewModel = TodayViewModel(app, clock) { store }
        val active = runBlocking { app.sync.active() }

        viewModel.imBack(active)
        idleUntil { !viewModel.awayState.value.busy }

        assertTrue(viewModel.awayState.value.failed)
        assertEquals(TodayRecords.day(3).toString(), runBlocking { storedUntil() })

        // The database works again, and the same call tries again
        store.fails = false
        viewModel.imBack(active)
        idleUntil { !viewModel.awayState.value.busy }

        assertFalse(viewModel.awayState.value.failed)
        assertEquals(TodayRecords.day(0).toString(), runBlocking { storedUntil() })
    }

    @Test
    fun aFailedImBackIsForgottenWhenTheStretchChanges() {
        runBlocking {
            app.records.open().put("plants", TodayRecords.monstera())
            app.records.open().put("awayStretches", awayStretch())
        }
        val store = countedStore().apply { fails = true }
        val viewModel = TodayViewModel(app, clock) { store }
        val active = runBlocking { app.sync.active() }
        viewModel.load()
        viewModel.imBack(active)
        idleUntil { !viewModel.awayState.value.busy }
        assertTrue(viewModel.awayState.value.failed)

        // Something else changed, so the failure is still about the stretch that is shown
        val before = viewModel.state.value
        runBlocking { app.records.open().put("plants", TodayRecords.monstera(3)) }
        viewModel.refresh(active)
        idleUntil { viewModel.state.value != before }
        assertTrue(viewModel.awayState.value.failed)

        runBlocking {
            app.records.open().put(
                "awayStretches",
                awayStretch().replace(TodayRecords.day(3).toString(), TodayRecords.day(5).toString()),
            )
        }
        viewModel.refresh(active)
        idleUntil { !viewModel.awayState.value.failed }
        assertFalse(viewModel.awayState.value.failed)
    }

    @Test
    fun refreshIfNewDayReadsOnlyWhenTheDayHasMoved() {
        runBlocking { app.records.open().put("plants", TodayRecords.monstera()) }
        var now = TodayRecords.now
        val movingClock = object : Clock {
            override fun now(): Instant = now
        }
        val viewModel = TodayViewModel(app, movingClock)
        val active = runBlocking { app.sync.active() }
        val first = viewModel.load() as TodayUi.Ready
        assertEquals("Thursday 17 December", first.date)

        // The same day reads nothing again, so the state is still the very one loaded
        viewModel.refreshIfNewDay(active)
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertSame(first, viewModel.state.value)

        // Past midnight the new day is read
        now = Instant.parse("2026-12-18T12:00:00Z")
        viewModel.refreshIfNewDay(active)
        idleUntil { viewModel.state.value !== first }
        val second = viewModel.state.value as TodayUi.Ready
        assertEquals("Friday 18 December", second.date)
    }

    @Test
    fun refreshIfNewDayBeforeAnyRefreshDoesNothing() {
        val viewModel = TodayViewModel(app, clock)
        val active = runBlocking { app.sync.active() }

        viewModel.refreshIfNewDay(active)
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(TodayUi.Loading, viewModel.state.value)
    }
}
