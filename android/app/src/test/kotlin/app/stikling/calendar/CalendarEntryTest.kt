package app.stikling.calendar

import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.*
import app.stikling.core.calendar.CalendarApi
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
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

/** Cached synthetic viewer. Regular sync is offline at its fake auth boundary, and calendar HTTP is entirely in-memory. */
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
    private val http = HttpClient(MockEngine { req ->
        if (!online) throw IOException()
        when (req.method) {
            HttpMethod.Get -> respond("""{"on":$on}""")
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
    override fun calendarApi(login: Login): CalendarApi =
        HttpSyncServer(http, AccountConfig.API_BASE) { "synthetic" }.calendar

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val db = records.open()
            db.saveDirectory(CollectionDirectory(person.id, listOf(Membership(collection, "Example", CollectionRole.Viewer))))
            db.saveSyncState(person, SyncState(2, ""))
            db.saveLocal(listOf(RawRecord.read(person, "settings",
                """{"id":"$SETTINGS_ID","calendarLeaveOut":["future"],"futureValue":5}""")))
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
        val button = hasText(text(id)) and isEnabled()
        ui.waitUntil(20_000) { ui.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(button).performScrollTo().performClick()
    }
    private fun waitFor(id: Int) {
        ui.waitUntil(20_000) { ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun settings() {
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
        val google = shadowOf(ui.activity).nextStartedActivity.data!!
        assertEquals("calendar.google.com", google.host)
        assertEquals(first.replaceFirst("https://", "webcal://"), google.getQueryParameter("cid"))
        tap(R.string.calendar_other_apps)
        waitFor(R.string.calendar_other_guide)
        tap(R.string.calendar_copy_and_open)
        val other = shadowOf(ui.activity).nextStartedActivity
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
