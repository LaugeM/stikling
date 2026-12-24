package app.stikling.orders

import android.os.Looper
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.today.TodayRecords
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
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
class OrdersViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun OrdersViewModel.awaitData() {
        val deadline = System.currentTimeMillis() + 20_000
        while (data == null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(data != null)
    }

    private fun OrdersViewModel.awaitToday(day: LocalDate) {
        val deadline = System.currentTimeMillis() + 20_000
        while (today != day && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(day, today)
    }

    @Test
    fun aZoneChangeIsReadOnTheNextRefresh() {
        val previous = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            val model = OrdersViewModel(app, ActiveRecords(), "en", clock)
            model.refresh()
            model.awaitData()
            assertEquals(LocalDate(2026, 12, 17), model.today)

            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT+14:00"))
            model.refresh()
            model.awaitToday(LocalDate(2026, 12, 18))
        } finally {
            java.util.TimeZone.setDefault(previous)
        }
    }

    @Test
    fun aReadForANewOrderTakesTheDayItIsNow() {
        var now = TodayRecords.now
        val model = OrdersViewModel(app, ActiveRecords(), "en", object : Clock { override fun now() = now }, { TimeZone.UTC })
        model.refresh()
        model.awaitData()
        assertEquals(LocalDate(2026, 12, 17), model.today)

        now += 1.days
        runBlocking { model.latest() }

        assertEquals(LocalDate(2026, 12, 18), model.today)
    }
}
