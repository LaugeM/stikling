package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.SettingsReader
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncState
import app.stikling.core.today.AnniversaryWindow
import app.stikling.core.today.PutOffs
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** These tests seed real personal settings, so a device-only fallback would be unexpected. */
internal object NoDeviceYearChoice : app.stikling.core.today.LocalYearChoices {
    override fun read(person: app.stikling.core.storage.RecordSpace): Int? = null
    override fun keep(person: app.stikling.core.storage.RecordSpace, year: Int) = error("Unexpected device-only choice")
}

class MemorySessionTest {
    private val store = MemoryRecordStore()
    private val stamp = "2026-01-03T12:00:00Z"
    private val clock = object : Clock { override fun now() = Instant.parse(stamp) }
    private var saves = 0

    private fun session(owner: ActiveRecords, current: () -> ActiveRecords? = { owner }) =
        MemorySession(store, owner, current, clock, TimeZone.UTC, recheck = { error("Offline") }, saved = { saves++ }, local = NoDeviceYearChoice)

    @Test fun dismissAllVisibleWindowsOnlyOnceIncludingNamesBeyondThePreview() = runBlocking {
        val owner = ActiveRecords()
        val key = PutOffs.anniversary(id(1), 2025)
        val old = record("putOffs", """{"id":"${PutOffs.id(key)}","key":"$key","UNTIL":"2025-01-01","future":{"v":2}}""")
        fun plant(n: Int, date: String) = record("plants", """{"id":"${id(n)}","nickname":"P$n","acquiredOn":"$date"}""")
        store.saveLocal((1..8).map { plant(it, "2024-12-29") } + old)
        val offered = (1..7).map { AnniversaryWindow(id(it), LocalDate(2025, 12, 29)) }
        // A date changed after the row was shown. Number eight arrived after it was shown.
        store.saveLocal(listOf(plant(7, "2023-01-01")))
        assertTrue(session(owner).dismiss(offered + offered.first()))
        assertFalse(session(owner).dismiss(offered))
        val rows = store.list(owner.space, "putOffs")
        assertEquals(6, rows.size)
        assertEquals(1, saves)
        assertEquals((1..6).map { PutOffs.id(PutOffs.anniversary(id(it), 2025)) }.toSet(), rows.map { it.key.id }.toSet())
        rows.forEach { raw ->
            val until = raw.data.entries.last { it.key.equals("until", true) }.value
            assertEquals(JsonPrimitive("2026-01-05"), until)
        }
        assertEquals(old.data.getValue("future"), store.find(old.key)!!.data.getValue("future"))
        assertTrue(store.list(owner.space, "careLogs").isEmpty())
    }

    @Test fun viewerAndHelperMayHideTheirOwnYearOfflineButNeverTheCollectionWindows() = runBlocking {
        for ((n, role) in listOf(CollectionRole.Viewer, CollectionRole.Helper, CollectionRole.Editor).withIndex()) {
            val owner = ActiveRecords(Login(null), id(100 + n), id(90), role)
            store.saveSyncState(owner.person, SyncState(1, ""))
            val personal = record("settings", """{"id":"$SETTINGS_ID","YEARHIDDENFOR":2023,"future":{"v":2}}""", owner.person)
            store.saveLocal(listOf(personal))
            val savedBefore = saves
            assertTrue(session(owner).hide(2025))
            assertFalse(session(owner).hide(2025))
            assertFalse(session(owner).hide(2026))
            assertEquals(savedBefore + 1, saves)
            val stored = store.find(personal.key)!!.data
            assertEquals(2025, SettingsReader(stored).today().yearHiddenFor)
            assertEquals(personal.data.getValue("future"), stored.getValue("future"))
            if (!owner.canEdit) assertFails { session(owner).dismiss(listOf(AnniversaryWindow(id(1), LocalDate(2025, 12, 29)))) }
            assertTrue(store.list(owner.space, "putOffs").isEmpty())
        }
    }

    @Test fun switchingPersonOrCollectionCannotWriteIntoTheOldOne() = runBlocking {
        val owner = ActiveRecords()
        val stale = session(owner) { null }
        assertFails { stale.hide(2025) }
        assertFails { stale.dismiss(listOf(AnniversaryWindow(id(2), LocalDate(2025, 12, 29)))) }
        assertTrue(store.list(owner.person, "settings").isEmpty())
        assertTrue(store.list(owner.space, "putOffs").isEmpty())
        assertEquals(0, saves)
    }

    private suspend fun assertFails(action: suspend () -> Unit) {
        try { action(); fail("expected a stale or forbidden write to stop") }
        catch (_: IllegalStateException) { }
    }
}
