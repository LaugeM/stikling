package app.stikling.round

import java.util.TimeZone
import android.os.Looper
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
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
class RoundViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun RoundViewModel.waitFor(what: (RoundUi) -> Boolean): RoundUi {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what(state.value) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return state.value
    }

    @Test
    fun restoringTheLastCardKeepsBackAndDoesNotRepeatLookedOver() {
        val store = runBlocking {
            app.records.open().apply {
                wateringReminderOn()
                put("plants", """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
                weeklyWatering(plant = 1)
                weeklyWatering(plant = 2)
            }
        }
        fun records() = runBlocking {
            listOf("timeline", "putOffs", "careLogs").associateWith { kind ->
                store.list(MainSpaces.collection, kind).map { it.json }
            }
        }

        val visit = RoundVisit(MainSpaces.collection.id, RoundRequest.Due)
        val first = RoundViewModel(app, RoundRequest.Due, clock)
        visit.model = first
        assertTrue(first.waitFor { it is RoundUi.Going } is RoundUi.Going)
        first.lookedOver()
        assertTrue(first.waitFor { it is RoundUi.Going && it.canGoBack && !it.busy } is RoundUi.Going)
        val before = records()
        assertEquals(1, before.getValue("timeline").size)
        assertEquals(1, before.getValue("putOffs").size)

        val restored = checkNotNull(RoundVisit.restore(visit.save()))
        val request = checkNotNull(restored.request(ActiveRecords()))
        val next = RoundViewModel(app, request, clock, earlier = restored.saved)
        restored.model = next
        val last = next.waitFor { it is RoundUi.Going } as RoundUi.Going
        assertEquals("Ivy", last.card.name)
        assertTrue(last.canGoBack)
        next.back()
        val previous = next.waitFor { it is RoundUi.Going && !it.canGoBack && !it.busy } as RoundUi.Going
        assertEquals("Fern", previous.card.name)
        assertTrue(previous.card.lookedOver)
        assertEquals(before, records())

        next.skip()
        assertTrue(next.waitFor { it is RoundUi.Going && it.canGoBack && !it.busy } is RoundUi.Going)
        next.skip()
        assertTrue(next.waitFor { it is RoundUi.Done && !it.busy } is RoundUi.Done)
        val finished = RoundViewModel(app, request, clock, earlier = restored.save())
        assertTrue(finished.finishedBeforeRestore)
        assertEquals(before, records())
    }

    @Test
    fun aFreshRoomRoundModelRestoresTheCuttingNotThePlantThatSharesItsId() {
        val spot = id(51)
        val twin = id(7)
        runBlocking {
            app.records.open().apply {
                put("places", """{"id":"${id(50)}","name":"Room"}""", """{"id":"$spot","roomId":"${id(50)}","name":"Shelf"}""")
                put("plants", """{"id":"$twin","placeId":"$spot","nickname":"Small fern"}""")
                put("propagations", """{"id":"$twin","placeId":"$spot","nickname":"Sill cutting"}""")
            }
        }
        val request = RoundRequest.Room(spot, origin = RoomRoundOrigin.RoomPage)
        val visit = RoundVisit(MainSpaces.collection.id, request)
        val first = RoundViewModel(app, request, clock)
        visit.model = first
        fun shown(model: RoundViewModel) = model.waitFor { it is RoundUi.Going && !it.busy } as RoundUi.Going
        assertEquals("Small fern", shown(first).card.name)
        first.skip()
        assertTrue(first.waitFor { it is RoundUi.Going && it.canGoBack && !it.busy } is RoundUi.Going)
        assertEquals("Sill cutting", shown(first).card.name)
        val restored = checkNotNull(RoundVisit.restore(visit.save()))
        val next = RoundViewModel(app, checkNotNull(restored.request(ActiveRecords())), clock, earlier = restored.saved)
        assertEquals("Sill cutting", shown(next).card.name)
        assertEquals("2 of 2", shown(next).position)
        assertEquals("Room / Shelf", shown(next).backPlaceName)
    }

    @Test
    fun onlyTheSameCollectionWithLogAccessCanRestoreAnOpenVisit() {
        val owner = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        val visit = RoundVisit(owner.space.id, RoundRequest.Due)
        val restored = checkNotNull(RoundVisit.restore(visit.save()))
        assertNull(restored.request(null))
        assertNull(restored.request(ActiveRecords()))
        assertNull(restored.request(owner.copy(collectionId = id(100))))
        assertNull(restored.request(owner.copy(personId = id(101))))
        assertNull(restored.request(owner.copy(role = CollectionRole.Viewer)))
        assertEquals(RoundRequest.Due, restored.request(owner.copy(role = CollectionRole.Helper)))
        assertEquals(RoundRequest.Due, restored.request(owner))
        assertNull(RoundVisit.restore(null))
        assertNull(RoundVisit(owner.space.id, RoundRequest.Due).saved)
    }

    @Test
    fun theRoundLoadsFromTheAppsStoreAndAnswersWriteToIt() {
        runBlocking {
            val store = app.records.open()
            store.wateringReminderOn()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
            store.weeklyWatering(plant = 1)
            store.weeklyWatering(plant = 2)
        }
        val viewModel = RoundViewModel(app, RoundRequest.Due, clock)
        assertEquals(RoundUi.Loading, viewModel.state.value)

        val going = viewModel.waitFor { it is RoundUi.Going } as RoundUi.Going
        assertEquals("Fern", going.card.name)
        assertEquals("1 of 2", going.position)
        // The way to Just one plant is at the start of the round only
        assertTrue(going.onePlant)

        viewModel.water()
        val next = viewModel.waitFor { it is RoundUi.Going && it.card.name == "Ivy" && !it.busy } as RoundUi.Going
        assertEquals("2 of 2", next.position)
        assertEquals(false, next.onePlant)
        val logs = runBlocking { app.records.open().list(MainSpaces.collection, "careLogs") }.map { it.data }
        assertTrue(logs.any { it["plantId"] == JsonPrimitive(id(1)) && it["occurredOn"] == JsonPrimitive("2026-12-17") })

        viewModel.skip()
        val done = viewModel.waitFor { it is RoundUi.Done } as RoundUi.Done
        assertEquals("All done", done.title)
    }

    @Test
    fun theSwitchCarriesOverToAnotherRoundOnlyOnThisDay() {
        runBlocking {
            val store = app.records.open()
            store.wateringReminderOn()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern","needsAHand":["Heavy"]}""")
            store.weeklyWatering()
        }
        val due = RoundViewModel(app, RoundRequest.Due, clock)
        assertTrue(due.waitFor { it is RoundUi.Going } is RoundUi.Going)
        due.leaveOutHand(true)
        assertTrue(due.waitFor { it is RoundUi.Done && !it.busy } is RoundUi.Done)

        val reopened = RoundViewModel(app, RoundRequest.Due, clock)
        val hidden = reopened.waitFor { it is RoundUi.Done } as RoundUi.Done
        assertEquals(true, hidden.leaveOutHand)

        val tomorrow = object : Clock {
            override fun now() = Instant.parse("2026-12-18T12:00:00Z")
        }
        val next = RoundViewModel(app, RoundRequest.Due, tomorrow)
        val visible = next.waitFor { it is RoundUi.Going } as RoundUi.Going
        assertEquals(false, visible.leaveOutHand)
        assertEquals("Needs a hand: heavy", visible.card.lines.first())
    }

    @Test
    fun aRoomThatIsGoneShowsTheMessage() {
        val viewModel = RoundViewModel(app, RoundRequest.Room(id(99)), clock)

        val empty = viewModel.waitFor { it is RoundUi.Empty } as RoundUi.Empty

        assertEquals("This room isn't there any more.", empty.message)
    }

    @Test
    fun aRoundOpenAcrossATimeZoneChangeLogsOnTheDayTheClockNowShows() {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            runBlocking {
                val store = app.records.open()
                store.wateringReminderOn()
                store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
                store.weeklyWatering(plant = 1)
            }
            val viewModel = RoundViewModel(app, RoundRequest.Due, clock)
            viewModel.waitFor { it is RoundUi.Going }

            // Fourteen hours ahead, where it is already Friday
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            // The first tap works the round out again for the new day, and the second one is applied
            viewModel.water()
            viewModel.waitFor { it is RoundUi.Going && !it.busy }
            viewModel.water()
            viewModel.waitFor { it is RoundUi.Done && !it.busy }

            val days = runBlocking { app.records.open().list(MainSpaces.collection, "careLogs") }
                .map { (it.data["occurredOn"] as JsonPrimitive).content }
            assertTrue("2026-12-18" in days)
            assertTrue("2026-12-17" !in days)
        } finally {
            TimeZone.setDefault(before)
        }
    }
}
