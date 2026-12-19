package app.stikling.today

import android.os.Looper
import app.stikling.StiklingApplication
import app.stikling.account.AccountState
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun onlyAConfirmedSignOutShowsTheBackupReminder() {
        runBlocking { app.records.open().put("plants", TodayRecords.monstera()) }
        val account = MutableStateFlow<AccountState>(AccountState.Loading)
        val viewModel = TodayViewModel(app, clock, account)
        assertNull((viewModel.load() as TodayUi.Ready).backup)

        fun backupAfter(state: AccountState): String? {
            account.value = state
            shadowOf(Looper.getMainLooper()).idle()
            return (viewModel.state.value as TodayUi.Ready).backup
        }

        assertNotNull(backupAfter(AccountState.SignedOut))
        assertNull(backupAfter(AccountState.SignedIn(null, null)))
        assertNotNull(backupAfter(AccountState.SignedOut))
    }

    @Test
    fun aRecordThatCannotBeReadFailsTheLoad() {
        runBlocking { app.records.open().put("plants", """{"id":"${TodayRecords.id(1)}","medium":"Nothing"}""") }

        val ui = TodayViewModel(app, clock).load()

        assertTrue(ui is TodayUi.Failed)
    }
}
