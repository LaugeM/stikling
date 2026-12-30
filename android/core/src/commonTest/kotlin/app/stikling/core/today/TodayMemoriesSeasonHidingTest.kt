package app.stikling.core.today

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.*
import app.stikling.core.sync.SyncState
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class TodayMemoriesSeasonHidingTest {
    private val a = RecordSpace(RecordOwner.Person, "00000000-0000-4000-8000-000000000001")
    private val b = RecordSpace(RecordOwner.Person, "00000000-0000-4000-8000-000000000002")
    private val receipts = mutableMapOf<RecordSpace, Int>()
    private fun reopen() = object : LocalYearChoices {
        override fun read(person: RecordSpace) = receipts[person]
        override fun keep(person: RecordSpace, year: Int) { receipts[person] = year }
    }
    private var cursor: Long? = 2L // a successful pull found no personal settings
    private var row: RawRecord? = null
    private var writes = 0
    private var rechecks = 0
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun syncState(space: RecordSpace) = cursor?.let { SyncState(it, "") }
        override suspend fun list(space: RecordSpace, kind: String) = listOfNotNull(row?.takeIf { it.key.space == space && it.key.kind == kind })
        override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? {
            assertEquals(row?.key, key)
            writes++
            return row?.editToSave(edits).also { row = it }
        }
        override suspend fun saveLocal(records: List<RawRecord>) { writes++; row = records.single() }
    }
    private fun context(person: RecordSpace, year: Int = 2027) = WriteContext(person,
        Instant.parse("${year}-01-02T12:00:00Z"), TimeZone.UTC, person.id) { error("Stable settings id") }
    private suspend fun offline(person: RecordSpace, year: Int = 2026, current: Boolean = true) =
        store.hideSeason(context(person), year, reopen()) { current }

    // Negative control: this was the entire Hide action on fa290fd5. Keep the guard, never ease it to make Hide pass.
    @Test fun aSettingsOnlyWriteStillCannotInventARecordOffline() = runTest {
        val missing = assertFailsWith<IllegalStateException> {
            store.saveSetting(context(a), { rechecks++; error("No network") }) { hideYear(2026) }
        }
        assertEquals("No network", missing.message)
        assertEquals(1, rechecks)
        cursor = null
        assertFailsWith<IllegalStateException> {
            store.saveSetting(context(a), { rechecks++; error("No network") }) { hideYear(2026) }
        }
        assertEquals(1, rechecks)
        assertEquals(0, writes)
    }

    @Test fun neverPublishAnUnsafeEmptyOrStaleChoiceAndKeepItAcrossEarlyAndFailedPulls() = runTest {
        val local = reopen()
        local.keep(a, 2026)
        var current = true
        suspend fun publish(person: RecordSpace, year: Int, online: Boolean) =
            store.publishHiddenSeason(context(person), year, local, { current }, online) {
                rechecks++; error("Connection failed")
            }
        assertNull(publish(a, 2026, false))
        assertFailsWith<IllegalStateException> { publish(a, 2026, true) }
        assertEquals(2026, local.read(a))
        cursor = null
        assertNull(publish(a, 2026, true))
        cursor = 2L
        current = false
        assertNull(publish(a, 2026, true))
        current = true
        assertNull(publish(b, 2026, true))
        assertNull(publish(a, 2025, true))
        assertEquals(1, rechecks)
        assertEquals(0, writes)
    }

    @Test fun aLaterSafeRecheckUsesTheActualNewRecordAndPreservesFieldsWithoutDuplicateWrites() = runTest {
        val local = reopen()
        local.keep(a, 2026)
        suspend fun publish() = store.publishHiddenSeason(context(a), 2026, local, { true }, true) {
            rechecks++
            row = RawRecord.read(a, "settings", """{"id":"$SETTINGS_ID","YEARHIDDENFOR":2023,"future":{"items":[2]}}""")
            cursor = 1L
        }
        assertEquals(true, publish())
        assertEquals(false, publish())
        assertEquals(1, writes)
        assertEquals(1, rechecks)
        assertEquals(JsonPrimitive(2026), row!!.data.webField("yearHiddenFor"))
        assertEquals("""{"items":[2]}""", row!!.data.getValue("future").toString())
    }

    @Test fun aRecheckCanConfirmEmptyButCannotPublishAfterTheActivePersonChanged() = runTest {
        val local = reopen()
        local.keep(a, 2026)
        var current = true
        assertFailsWith<IllegalStateException> {
            store.publishHiddenSeason(context(a), 2026, local, { current }, true) { current = false }
        }
        assertNull(row)
        assertEquals(2026, local.read(a))
        current = true
        assertEquals(true, store.publishHiddenSeason(context(a), 2026, local, { current }, true) { rechecks++ })
        assertEquals(1, writes)
        assertEquals(1, rechecks)
        assertEquals(a, row!!.key.space)
        assertEquals(JsonPrimitive(2026), row!!.data.webField("yearHiddenFor"))
    }

    @Test fun anEmptyPullAndNoFirstPullBothAllowHidingOfflineAcrossReopens() = runTest {
        for (pull in listOf(2L, null)) {
            cursor = pull
            receipts.clear()
            assertEquals(YearChoiceWrite.Device, offline(a))
            assertEquals(2026, reopen().read(a))
            assertNull(reopen().read(b))
            assertEquals(YearChoiceWrite.None, offline(a))
            assertEquals(YearChoiceWrite.None, offline(a, 2025))
            assertFailsWith<IllegalStateException> { offline(b, current = false) }
            assertNull(reopen().read(b))
            assertEquals(2027, TodayMemories.season(kotlinx.datetime.LocalDate(2027, 12, 1), reopen().read(a)))
            assertEquals(0, writes)
            assertEquals(0, rechecks)
        }
    }

    @Test fun alreadyDownloadedSettingsArePatchedWithoutRecheckOrDeviceReceipt() = runTest {
        cursor = 1L
        row = RawRecord.read(a, "settings", """{"id":"$SETTINGS_ID","YEARHIDDENFOR":2023,"future":{"items":[2]}}""")
        assertEquals(YearChoiceWrite.Settings, offline(a))
        assertEquals(JsonPrimitive(2026), row!!.data.webField("yearHiddenFor"))
        assertEquals("""{"items":[2]}""", row!!.data.getValue("future").toString())
        assertNull(reopen().read(a))
        assertEquals(YearChoiceWrite.None, offline(a))
        assertEquals(1, writes)
        assertEquals(0, rechecks)
    }
}
