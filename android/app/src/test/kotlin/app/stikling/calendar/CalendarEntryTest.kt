package app.stikling.calendar

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.content.ClipboardManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.*
import app.stikling.ActiveRecords
import app.stikling.testStatus
import app.stikling.core.calendar.CalendarAddress
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HttpSyncServer
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.core.sync.latestSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A synthetic viewer; collection sync stays offline unless the delayed-PUT case enables it. */
internal class CalendarTestApp : StiklingApplication() {
    val person = RecordSpace(RecordOwner.Person, "10000000-0000-4000-8000-000000000001")
    val collection = "10000000-0000-4000-8000-000000000002"
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person.id, collection)),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )
    val creates = AtomicInteger()
    val deletes = AtomicInteger()
    val puts = AtomicInteger()
    @Volatile var on = false
    @Volatile var online = true
    @Volatile var acceptDays = true
    val statusChecks = AtomicInteger()
    val addressChecks = AtomicInteger()
    @Volatile var allowSettingsSync = false
    val settingsPutStarted = CompletableDeferred<Unit>()
    val acceptSettingsPut = CompletableDeferred<Unit>()
    @Volatile var webSettings = """{"id":"$SETTINGS_ID","calendarLeaveOut":["future"],"futureValue":5,"updatedAt":"2026-03-01T10:00:00Z"}"""
    private val http = HttpClient(MockEngine { req ->
        if (!online) throw IOException()
        val path = req.url.encodedPath
        if (path == "/me") return@MockEngine if (!allowSettingsSync) respond("", HttpStatusCode.ServiceUnavailable)
            else respond("""{"personId":"${person.id}","collections":[{"id":"$collection","name":"Example","role":"viewer"}]}""")
        if (path == "/collections/$collection/records") return@MockEngine if (req.method == HttpMethod.Get)
            respond("""{"records":[],"next":1,"more":false}""") else respond("""{"newer":[],"refused":[]}""")
        if (path == "/collections/$collection/photos/stored") return@MockEngine respond("""{"photos":[]}""")
        if (path == "/collections/$collection/files/stored") return@MockEngine respond("""{"files":[]}""")
        if (path == "/me/settings") {
            if (req.method == HttpMethod.Put) {
                val value = req.body.toByteArray().decodeToString()
                if (allowSettingsSync) {
                    settingsPutStarted.complete(Unit)
                    acceptSettingsPut.await()
                }
                webSettings = value
            }
            return@MockEngine respond(webSettings)
        }
        when (req.method) {
            HttpMethod.Get -> { statusChecks.incrementAndGet(); respond("""{"on":$on}""") }
            HttpMethod.Post -> {
                val n = creates.incrementAndGet()
                on = true
                respond("""{"token":"${n.toString().padStart(43, 'x')}"}""")
            }
            HttpMethod.Delete -> { deletes.incrementAndGet(); on = false; respond("", HttpStatusCode.NoContent) }
            HttpMethod.Put -> { puts.incrementAndGet(); respond("", if (acceptDays) HttpStatusCode.NoContent else HttpStatusCode.NotFound) }
            else -> error("Unexpected calendar action")
        }
    })
    override fun syncApi(login: Login) = HttpSyncServer(http, AccountConfig.API_BASE) { "synthetic" }
    override suspend fun checkCalendarAddress(address: CalendarAddress): Boolean {
        if (!online) throw IOException()
        addressChecks.incrementAndGet()
        return on && address.https.endsWith("/" + creates.get().toString().padStart(43, 'x') + ".ics")
    }

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val db = records.open()
            db.saveDirectory(CollectionDirectory(person.id, listOf(Membership(collection, "Example", CollectionRole.Viewer))))
            db.saveSyncState(person, SyncState(1, ""))
            db.saveFromServer(listOf(ServerCopy(RawRecord.read(person, "settings", webSettings), null)))
        }
        super.onCreate()
    }
    override fun onTerminate() { super.onTerminate(); http.close() }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = CalendarTestApp::class, sdk = [35])
class CalendarEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as CalendarTestApp
    private fun text(id: Int) = app.getString(id)
    private fun tap(id: Int) {
        val named = hasText(text(id)) and hasClickAction() and isEnabled()
        val button = if (id == R.string.settings) named else named and hasAnyAncestor(hasTestTag("calendar-settings"))
        ui.waitUntil(20_000) { ui.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(button).performScrollTo().performClick()
    }
    private fun waitFor(id: Int) {
        val label = text(id)
        ui.waitUntil(label, 20_000) {
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }
    private fun nextIntent(): Intent {
        var found: Intent? = null
        ui.waitUntil(20_000) {
            found = shadowOf(ui.activity).nextStartedActivity
            found != null
        }
        return checkNotNull(found)
    }
    private fun settings() {
        ui.waitUntil(20_000) { app.sync.state.value.localLoaded && app.sync.state.value.calendarRecords?.personId == app.person.id }
        ui.onNodeWithText(text(R.string.more)).performClick()
        tap(R.string.settings)
        waitFor(R.string.calendar_section_title)
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2.0f)
    fun moreSettingsViewerCreatesChoosesCopiesAndReplacesOnlyAfterConfirmation() {
        settings()
        tap(R.string.calendar_get_link)
        waitFor(R.string.calendar_part_photos)
        tap(R.string.calendar_part_photos)
        ui.waitUntil(20_000) {
            runBlocking { SettingsReader(app.records.open().latestSettings(app.person, TimeZone.UTC)?.data).calendarLeaveOut } ==
                setOf("photos", "future")
        }
        tap(R.string.calendar_copy)
        waitFor(R.string.calendar_copied)
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        val first = clip.getItemAt(0).text.toString()
        assertTrue(first.endsWith("1.ics"))
        tap(R.string.calendar_add_to_google)
        val google = nextIntent().data!!
        assertEquals("calendar.google.com", google.host)
        assertEquals(first.replaceFirst("https://", "webcal://"), google.getQueryParameter("cid"))
        tap(R.string.calendar_other_apps)
        waitFor(R.string.calendar_other_guide)
        tap(R.string.calendar_copy_and_open)
        val other = nextIntent()
        assertNull(other.data)
        assertTrue(other.selector!!.hasCategory(android.content.Intent.CATEGORY_APP_CALENDAR))
        tap(R.string.calendar_new_link)
        tap(R.string.cancel)
        assertEquals(1, app.creates.get())
        tap(R.string.calendar_new_link)
        tap(R.string.calendar_new_link)
        ui.waitUntil(20_000) { app.creates.get() == 2 }
        tap(R.string.calendar_turn_off)
        tap(R.string.calendar_turn_off)
        waitFor(R.string.calendar_get_link)
        assertEquals(1, app.deletes.get())
        assertNull(CalendarDevice(app.noBackupFilesDir).link(app.person.id))
    }

    @Test fun getLinkRechecksBeforePostingAndAsksWhenTheWebHasTurnedItOn() {
        settings()
        waitFor(R.string.calendar_get_link)
        val reads = app.statusChecks.get()
        app.on = true
        tap(R.string.calendar_get_link)
        waitFor(R.string.calendar_confirm_new_link)
        assertTrue(app.statusChecks.get() > reads)
        assertEquals(0, app.creates.get())
        tap(R.string.cancel)
        waitFor(R.string.calendar_no_link_hint)
        assertEquals(0, app.creates.get())
        tap(R.string.calendar_new_link)
        waitFor(R.string.calendar_confirm_new_link)
        tap(R.string.calendar_new_link)
        waitFor(R.string.calendar_copy)
        assertEquals(1, app.creates.get())
    }

    @Test fun clipboardRetiresOnlyTheMatchingLinkOnRotationOffAndActualSignOut() {
        val manager = app.getSystemService(ClipboardManager::class.java)
        fun copy() {
            tap(R.string.calendar_copy); waitFor(R.string.calendar_copied)
            assertNotNull(manager.primaryClip)
        }
        fun confirm(action: Int, question: Int) { tap(action); waitFor(question); tap(action) }
        fun unrelated() = manager.setPrimaryClip(ClipData.newPlainText("Example", "My list"))
        fun assertUnrelated() = assertEquals("My list", manager.primaryClip?.getItemAt(0)?.text?.toString())
        settings(); tap(R.string.calendar_get_link); copy()
        confirm(R.string.calendar_new_link, R.string.calendar_confirm_new_link); waitFor(R.string.calendar_copy)
        assertNull(manager.primaryClip)
        copy(); unrelated()
        confirm(R.string.calendar_new_link, R.string.calendar_confirm_new_link); waitFor(R.string.calendar_copy)
        assertUnrelated()
        copy(); confirm(R.string.calendar_turn_off, R.string.calendar_confirm_turn_off); waitFor(R.string.calendar_get_link)
        assertNull(manager.primaryClip)
        tap(R.string.calendar_get_link); copy(); unrelated()
        confirm(R.string.calendar_turn_off, R.string.calendar_confirm_turn_off); waitFor(R.string.calendar_get_link)
        assertUnrelated()
        tap(R.string.calendar_get_link); copy()
        runBlocking { app.account.signOut() }
        assertNull(manager.primaryClip)
        assertNull(CalendarDevice(app.noBackupFilesDir).link(app.person.id))
    }

    @Test fun missingPersonForAHelperOrViewerNeverConstructsCalendarActionsOrTouchesTheClipboard() {
        settings()
        tap(R.string.calendar_get_link); tap(R.string.calendar_copy); waitFor(R.string.calendar_copied)
        val initial = app.sync.state.value
        val checks = app.statusChecks.get()
        val manager = app.getSystemService(ClipboardManager::class.java)
        manager.setPrimaryClip(ClipData.newPlainText("Example", "Keep this"))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            ui.runOnIdle {
                app.testStatus().value = initial.copy(active = ActiveRecords(Login(null), role = role),
                    calendarAccount = null, localLoaded = true, running = false)
            }
            waitFor(R.string.calendar_unreachable)
            ui.onNodeWithText(text(R.string.appearance)).assertExists()
            ui.onAllNodesWithText(text(R.string.calendar_copy)).assertCountEquals(0)
            ui.onAllNodesWithText(text(R.string.calendar_get_link)).assertCountEquals(0)
        }
        assertEquals(checks, app.statusChecks.get())
        assertEquals("Keep this", manager.primaryClip?.getItemAt(0)?.text?.toString())
        runBlocking { app.account.signOut() }
        assertEquals("Keep this", manager.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test fun newerPendingPhoneThemeNeverOverwritesAnEarlierWebOffOrReleasesItsStillValidLink() {
        settings(); tap(R.string.calendar_get_link); waitFor(R.string.calendar_copy)
        val device = CalendarDevice(app.noBackupFilesDir)
        val issued = checkNotNull(device.link(app.person.id))
        val db = runBlocking { app.records.open() }
        // GET /me/calendar stays on; HEAD would still return 200. Only the personal response says off.
        val web = """{"id":"$SETTINGS_ID","calendarFeed":false,"calendarLeaveOut":["soil"],"futureValue":{"web":7},"updatedAt":"2030-04-20T10:01:00Z"}"""
        app.webSettings = web
        val local = RawRecord.read(app.person, "settings",
            """{"id":"$SETTINGS_ID","calendarFeed":true,"theme":"Dark","calendarLeaveOut":["future"],"futureValue":{"old":5},"updatedAt":"2030-04-20T10:02:00Z"}""")
        runBlocking { db.saveLocal(listOf(local)) }
        fun queued() = runBlocking { db.pending(app.person, setOf("settings"), 1, null).single() }
        val mark = queued().mark
        assertTrue(runBlocking { app.checkCalendarAddress(issued) })
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Example", "My list"))
        tap(R.string.calendar_copy) // stale control; goes through AppSync's real GET /me/settings
        waitFor(R.string.calendar_held_hint)
        assertEquals("My list", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        ui.onAllNodesWithText(text(R.string.calendar_copy)).assertCountEquals(0)
        assertNull(device.link(app.person.id))
        tap(R.string.calendar_part_photos)
        waitFor(R.string.calendar_settings_conflict)
        assertEquals(local.json, runBlocking { db.latestSettings(app.person, TimeZone.UTC) }?.json)
        assertEquals(local.json, queued().record?.json); assertEquals(mark, queued().mark)
        assertEquals(web, app.webSettings)
        assertEquals(1, app.creates.get()); assertEquals(0, app.deletes.get())
    }

    @Test fun stillOpenSettingsShowTheSameIssuedLinkByThemselvesAfterDelayedReactivationSync() {
        val db = runBlocking { app.records.open() }
        val off = """{"id":"$SETTINGS_ID","calendarFeed":false,"updatedAt":"2026-03-02T10:00:00Z"}"""
        app.webSettings = off
        runBlocking {
            val old = db.latestSettings(app.person, TimeZone.UTC)
            db.saveFromServer(listOf(ServerCopy(RawRecord.read(app.person, "settings", off), storedUpdatedAt(old))))
        }
        settings(); waitFor(R.string.calendar_get_link)
        val screen = ui.activity
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Example", "My list"))
        tap(R.string.calendar_get_link)
        waitFor(R.string.calendar_held_hint)
        val privateFile = CalendarDevice(app.noBackupFilesDir)
        val issued = checkNotNull(privateFile.candidate(app.person.id)).https
        assertNull(privateFile.link(app.person.id))
        ui.onAllNodesWithText(text(R.string.calendar_copy)).assertCountEquals(0)
        ui.onAllNodesWithText(text(R.string.calendar_new_link)).assertCountEquals(0)
        ui.onAllNodesWithText(text(R.string.calendar_no_link_hint)).assertCountEquals(0)
        tap(R.string.calendar_try_again); waitFor(R.string.calendar_held_hint)
        assertEquals(1, app.creates.get()); assertEquals(0, app.deletes.get())
        assertEquals("My list", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        val heads = app.addressChecks.get()
        // Now allow real AppSync -> SyncEngine -> PUT. Holding the handler keeps the server and
        // phone independent: the pending local true is not evidence that the server accepted it.
        app.allowSettingsSync = true
        try {
            app.sync.refresh()
            ui.waitUntil(20_000) { app.settingsPutStarted.isCompleted }
            assertEquals(off, app.webSettings)
            assertEquals(true, runBlocking { SettingsReader(db.latestSettings(app.person, TimeZone.UTC)?.data).flag("calendarFeed") })
            ui.onAllNodesWithText(text(R.string.calendar_copy)).assertCountEquals(0)
        } finally { app.acceptSettingsPut.complete(Unit) }
        ui.waitUntil(20_000) {
            app.webSettings != off && runBlocking { db.pending(app.person, setOf("settings"), 1, null).isEmpty() }
        }
        assertEquals(true, SettingsReader(RawRecord.read(app.person, "settings", app.webSettings).data).flag("calendarFeed"))
        waitFor(R.string.calendar_copy) // by itself, once the sync has sent the setting
        assertTrue(app.addressChecks.get() > heads)
        tap(R.string.calendar_copy); waitFor(R.string.calendar_copied)
        assertEquals(issued, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertSame(screen, ui.activity) // no navigation or recreation to recover it
        assertEquals(1, app.creates.get()); assertEquals(0, app.deletes.get())
    }

    @Test fun offlineRetryOtherDeviceAndTurningOffElsewhereDoNotInventOrRevealALink() {
        app.online = false
        settings()
        waitFor(R.string.calendar_unreachable)
        app.online = true
        app.on = true
        tap(R.string.calendar_try_again)
        waitFor(R.string.calendar_no_link_hint)
        ui.onAllNodesWithText(text(R.string.calendar_copy)).assertCountEquals(0)
        tap(R.string.calendar_new_link)
        tap(R.string.calendar_new_link)
        waitFor(R.string.calendar_link_hint)
        app.on = false
        ui.activityRule.scenario.recreate()
        waitFor(R.string.calendar_get_link)
        assertNull(CalendarDevice(app.noBackupFilesDir).link(app.person.id))
    }
}
