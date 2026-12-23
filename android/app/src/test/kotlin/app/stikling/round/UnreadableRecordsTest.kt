package app.stikling.round

import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.reminders.DailyReminder
import app.stikling.core.reminders.DailyReminders
import app.stikling.core.storage.MainSpaces
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a newer version may have written: a plant, a care log and the settings with values unknown here. */
class UnreadableRecordsTest {
    private val space = MainSpaces.collection
    private val zone = TimeZone.UTC
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private val failures = mutableListOf<Exception>()

    private val room = """{"id":"${id(50)}","name":"Kitchen"}"""
    private val fern = """{"id":"${id(1)}","nickname":"Fern","placeId":"${id(50)}"}"""
    private val unknownPlant = """{"id":"${id(2)}","nickname":"New","medium":"Future","placeId":"${id(50)}"}"""

    private suspend fun settings(json: String) =
        store.saveLocal(listOf(TodayRecords.record("settings", json, MainSpaces.person)))

    private fun log(number: Int, plant: Int) =
        """{"id":"${id(number)}","plantId":"${id(plant)}","occurredOn":"${day(-1)}","kind":"Future"}"""

    private suspend fun fernDue(plant: String = fern) {
        settings("""{"id":"$SETTINGS_ID","wateringReminder":true}""")
        store.put("places", room)
        store.put("plants", plant)
        store.weeklyWatering()
    }

    private suspend fun round() = RoundSession(
        store, RoundRequest.Room(id(50)), clock, { zone }, "en", newId = { id(9000 + ++made) }, failed = { failures += it },
    ).also { it.load() }

    private suspend fun onePlant() = OnePlantSession(
        store, clock, { zone }, "en", newId = { id(9000 + ++made) }, failed = { failures += it },
    ).also { it.load() }

    private suspend fun written() = listOf("careLogs", "timeline", "putOffs").flatMap { store.list(space, it) }.size

    @Test
    fun theRoundAndItsAnswersWorkWithoutTheUnreadableOnes() = runBlocking {
        fernDue()
        settings("""{"id":"$SETTINGS_ID","wateringReminder":true,"notifyOn":"Future"}""")
        store.put("plants", unknownPlant)
        store.put("careLogs", log(3, plant = 2))

        val round = round()
        assertEquals(RoundPhase.Round, round.snapshot.phase)
        assertEquals(listOf("Fern"), round.snapshot.cards.map { it.name })
        round.water()

        assertTrue(round.snapshot.done)
        assertTrue(failures.isEmpty())
    }

    private suspend fun assertRefused(answer: suspend RoundSession.() -> Unit) {
        val round = round()
        val before = written()
        round.answer()
        assertEquals(before, written())
        assertEquals("SerializationException", round.snapshot.failure)
        assertFalse(round.snapshot.busy)
        assertFalse(round.snapshot.done)
    }

    @Test
    fun aWateringWithAFeedIsNotSavedWhenTheHistoryCannotBeRead() = runBlocking {
        store.put("feeds", """{"id":"${id(60)}","name":"Grow","products":[{"name":"A"}]}""")
        fernDue("""{"id":"${id(1)}","nickname":"Fern","placeId":"${id(50)}","wateringFeedId":"${id(60)}"}""")
        store.put("careLogs", log(3, plant = 1))

        assertRefused { water() }
        val one = onePlant()
        val before = written()
        one.water()
        assertEquals(before, written())
        assertFalse(one.snapshot.watered)
        assertEquals("SerializationException", one.snapshot.failure)
    }

    @Test
    fun aWateringIsNotSavedWhenThePotCannotBeRead() = runBlocking {
        store.put("pots", """{"id":"${id(70)}","selfWatering":"Future"}""")
        fernDue("""{"id":"${id(1)}","nickname":"Fern","placeId":"${id(50)}","innerPotId":"${id(70)}"}""")

        assertRefused { water() }
    }

    @Test
    fun lookedOverSetsNoWaitFromAHistoryThatCannotBeRead() = runBlocking {
        fernDue()
        store.put("careLogs", log(3, plant = 1))

        assertRefused { lookedOver() }
    }

    @Test
    fun theReminderStillOnlyAsksForACheck() = runBlocking {
        fernDue()
        settings("""{"id":"$SETTINGS_ID","wateringReminder":true,"notifyAt":"19:00:00","notifyOn":"Future"}""")
        store.put("plants", unknownPlant, """{"id":"${id(4)}","nickname":"Ivy","quarantinedSince":"2026-11-20"}""")
        store.put("careLogs", log(3, plant = 2))

        // The days can't be read, so it comes every day, at the time that can be
        val due = DailyReminders(store, MainSpaces.person, space, zone)
            .due(Instant.parse("2026-12-17T19:30:00Z"), zone, null, "en")!!

        assertTrue(due.text!!.isNotBlank())
        assertFalse(due.text!!.contains("water", ignoreCase = true))
    }

    @Test
    fun unreadableSettingsKeepWhatWasStored() = runBlocking {
        val stored = """{"id":"$SETTINGS_ID","notifyOn":"Future","notifyWeekdays":["Someday"],"later":1}"""
        settings(stored)
        val reminders = DailyReminders(store, MainSpaces.person, space, zone)
        suspend fun record() = store.list(MainSpaces.person, "settings").single()

        assertNull(reminders.settings().notifyWeekdays)
        // No days are shown, so a change of them can't keep the stored ones and is turned down
        assertTrue(runCatching { reminders.setWeekdays(listOf(Weekday.Friday), TodayRecords.now) }.isFailure)
        assertEquals(stored, record().json)

        // A single picked value only changes that value
        reminders.setTime(LocalTime(9, 0), TodayRecords.now)
        assertEquals("Future", record().data["notifyOn"].toString().trim('"'))
        assertEquals("""["Someday"]""", record().data["notifyWeekdays"].toString())
        assertEquals("1", record().data["later"].toString())

        reminders.setDays(NotifyDays.Picked, TodayRecords.now)
        assertEquals(NotifyDays.Picked, reminders.settings().notifyOn)
        assertEquals(LocalTime(9, 0), DailyReminder.time(reminders.settings()))
    }
}
