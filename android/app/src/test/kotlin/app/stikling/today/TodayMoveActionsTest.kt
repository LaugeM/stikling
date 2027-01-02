package app.stikling.today

import android.os.Looper
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.today.UpdateTrend
import app.stikling.rooms.PlaceEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The bring-in list and the Look again rows share one state, and an answer on one leaves the other alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayMoveActionsTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val zone = TimeZone.currentSystemDefault()
    private val patio = TodayRecords.id(20)
    private val plant = TodayRecords.id(1)
    private val problem = TodayRecords.id(800)

    @After fun closeTheStore() = runBlocking { app.records.close() }

    /** A day counted from the app's own today, which is the day the model writes and answers for. */
    private fun day(offset: Int): LocalDate =
        app.todayClock.now().toLocalDateTime(zone).date.plus(offset, DateTimeUnit.DAY)

    private suspend fun seed(active: ActiveRecords, startedOn: LocalDate, lookAgainOn: LocalDate) {
        app.records.open().saveLocal(listOf(
            TodayRecords.record("places", """{"id":"$patio","name":"Patio","outdoors":true}""", active.space),
            TodayRecords.record("plants", """{"id":"$plant","nickname":"Fern","placeId":"$patio"}""", active.space),
            TodayRecords.record(
                "problems",
                """{"id":"$problem","subjectId":"$plant","startedOn":"$startedOn","lookAgainOn":"$lookAgainOn","signs":["YellowLeaves"]}""",
                active.space,
            ),
        ))
    }

    /** Runs the main looper while the write a tap started finishes off the main thread. */
    private fun until(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { delay(10) }
        }
        check(what()) { "The moves did not finish in time." }
    }

    @Test fun answeringALookAgainRowKeepsUndoAndThePlantsWaitingForTheirAnswer() {
        val active = runBlocking { app.sync.active() }
        runBlocking { seed(active, startedOn = day(-12), lookAgainOn = day(-5)) }
        val model = TodayMoveActionsModel(app, active)

        model.pick(PlaceEntry("Kitchen"))
        model.move(listOf(BringInPlant(plant, patio)))
        until { !model.state.busy }
        val receipts = model.state.receipts
        val waiting = model.state.cameIn
        assertEquals(1, receipts.size)
        assertEquals(listOf(plant), waiting)

        // The look again row is answered while that move can still be undone
        model.trend(problem, day(-5), UpdateTrend.Better)
        until { !model.state.busy }

        assertEquals(1, runBlocking { app.records.open().list(active.space, "problemUpdates").size })
        assertFalse(model.state.error)
        assertNull(model.state.message)
        assertEquals(MoveMessageWhere.Trend, model.state.messageWhere)
        // Only the answer's line changed: Undo, the plants waiting and the room picked are kept
        assertEquals(receipts, model.state.receipts)
        assertEquals(waiting, model.state.cameIn)
        assertEquals(PlaceEntry("Kitchen"), model.state.entry)
        assertTrue(model.state.keepsBringIn)
    }
}
