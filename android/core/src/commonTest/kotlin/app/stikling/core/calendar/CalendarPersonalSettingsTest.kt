package app.stikling.core.calendar

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.FreshPersonalSettings
import app.stikling.core.settings.PersonalSettingsConflict
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.*
import app.stikling.core.sync.SyncState
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

class CalendarPersonalSettingsTest {
    @Test fun onlyADemonstrablySafeBaseCanQueueACalendarEdit() = runTest {
        val person = RecordSpace(RecordOwner.Person, "10000000-0000-4000-8000-000000000001")
        val context = WriteContext(person, Instant.parse("2026-04-20T12:00:00Z"), TimeZone.UTC, person.id) { error("No new ID") }
        fun row(values: String) = RawRecord.read(person, "settings", """{"id":"$SETTINGS_ID",$values}""")
        var saved = row(""""calendarFeed":true,"updatedAt":"2026-01-01T12:00:00Z"""")
        val remote = row(""""calendarFeed":false,"calendarLeaveOut":["future"],"futureValue":{"n":3},"updatedAt":"2026-04-19T12:00:00Z"""")
        var writes = 0
        val db = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
            override suspend fun syncState(space: RecordSpace) = SyncState(1, "")
            override suspend fun list(space: RecordSpace, kind: String) = listOf(saved)
            override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?) =
                if (writes == 0) emptyList() else listOf(PendingChange(saved.key, writes.toString(), saved))
            override suspend fun saveLocal(records: List<RawRecord>) { writes++; saved = records.single() }
        }
        val edits = FreshPersonalSettings()
        assertFailsWith<IllegalStateException> {
            edits.save(db, context, { error("Synthetic outage") }) { setCalendarPartShown("photos", false) }
        }
        assertEquals(0, writes)
        assertTrue(edits.save(db, context, { remote }) { setCalendarPartShown("photos", false) })
        assertEquals(false, SettingsReader(saved.data).flag("calendarFeed"))
        assertEquals(setOf("future", "photos"), SettingsReader(saved.data).calendarLeaveOut)
        assertEquals(remote.data["futureValue"], saved.data["futureValue"])
        // Same server fork, same pending result: a second tap before upload keeps the first choice.
        assertTrue(edits.save(db, context, { remote }) { setCalendarPartShown("round", false) })
        assertEquals(setOf("future", "photos", "round"), SettingsReader(saved.data).calendarLeaveOut)
        val modified = saved
        val conflicting = row(""""calendarFeed":false,"futureValue":{"n":4},"updatedAt":"2026-04-19T13:00:00Z"""")
        assertFailsWith<PersonalSettingsConflict> {
            edits.save(db, context, { conflicting }) { setCalendarPartShown("soil", false) }
        }
        assertEquals(modified.json, saved.json); assertEquals(2, writes)
        // The phone changes while GET is in flight: even an older server fork that we once knew
        // does not authorize applying a receipt to this new pending row.
        val changedDuringGet = row(""""theme":"Dark","calendarFeed":true,"updatedAt":"2026-04-20T12:01:00Z"""")
        assertFailsWith<PersonalSettingsConflict> {
            edits.save(db, context, { saved = changedDuringGet; remote }) { setCalendarFeed(false) }
        }
        assertEquals(changedDuringGet.json, saved.json); assertEquals(2, writes)
    }
}
