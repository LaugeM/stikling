package app.stikling.widget

import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.glance.appwidget.compose
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.reminders.BeforeSettingsPull
import app.stikling.reminders.ReminderNotification
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.monstera
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayWidgetTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After
    fun close() = runBlocking { app.records.close() }

    private suspend fun read() = widgetState(app, TodayRecords.now, TimeZone.UTC)

    @Test
    fun signedOutShowsOnlyLocalCountsAndNoRoundWithoutAHistory() = runBlocking {
        app.records.open().put("plants", monstera())
        assertEquals(WidgetState("Thursday 17 December", "1 plant · 0 propagations going", null), read())
    }

    @Test
    @Config(application = NoMembership::class)
    fun signedInWithoutAnActiveCollectionHidesSignedOutRecords() = runBlocking {
        app.records.open().put("plants", monstera())
        assertEquals(WidgetState("Stikling", null, "Open Stikling"), read())
        assertTrue(app.sync.state.value.signedIn)
        assertFalse(app.sync.state.value.running)
    }

    @Test
    @Config(application = BeforeSettingsPull::class, qualifiers = "da-night")
    fun aCachedCollectionWaitsForSettings() = runBlocking {
        assertEquals(WidgetState("Stikling", null, "Åbn Stikling"), read())
        assertFalse(app.sync.state.value.settingsReady)
        assertTrue(app.sync.state.value.active != null)
    }

    private suspend fun duePlant() {
        val active = app.sync.active()
        val store = app.records.open()
        val settings = record("settings", """{"id":"$SETTINGS_ID","wateringReminder":true}""", active.person)
        store.saveLocal(listOf(settings))
        store.saveLocal(listOf(record("plants", monstera(), active.space)) + (0..4).map {
            val on = day(-20 - it * 7)
            record(
                "careLogs",
                """{"id":"${id(10 + it)}","plantId":"${id(1)}","occurredOn":"$on","kind":"Watered"}""",
                active.space,
            )
        })
    }

    @Test
    @Config(application = Editor::class)
    fun editorCanStartTheDueRoundFromToday() = runBlocking {
        duePlant()
        assertEquals(WidgetState("Thursday 17 December", "1 plant · 0 propagations going", "Start watering round"), read())
    }

    @Test
    @Config(application = Helper::class)
    fun helperSeesCountsWithoutTheDueRound() = runBlocking {
        duePlant()
        assertEquals(WidgetState("Thursday 17 December", "1 plant · 0 propagations going", null), read())
    }

    @Test
    @Config(qualifiers = "da")
    fun aSignedOutRoundDisappearsWhileAway() = runBlocking {
        duePlant()
        assertEquals(WidgetState("torsdag den 17. december", "1 plante · 0 stiklinger i gang", "Start vandingsrunden"), read())
        app.records.open().put("awayStretches", """{"id":"${id(2)}","from":"${day(-2)}","until":"${day(5)}","kind":"Away"}""")
        assertNull(read().button)
    }

    @Test
    @Config(application = NoMembership::class)
    fun theWidgetAndButtonOpenToday() = runBlocking {
        val views = withTimeout(10_000) { TodayWidget().compose(app, size = DpSize(250.dp, 130.dp)) }
        val root = views.apply(app, FrameLayout(app))
        val descriptions = root.allViews.map { it.contentDescription }.toList()
        assertTrue("Today. Stikling" in descriptions)
        assertTrue("Open Stikling" in descriptions)
        val targets = root.allViews.filter { it.hasOnClickListeners() }.toList()
        assertEquals(2, targets.size)
        for (target in targets) {
            assertTrue(target.performClick())
            val intent = shadowOf(app).nextStartedActivity
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertTrue(intent.getBooleanExtra(ReminderNotification.EXTRA_OPEN_TODAY, false))
        }
    }
}

internal class Editor : WidgetAccount(CollectionRole.Editor)
internal class Helper : WidgetAccount(CollectionRole.Helper)
internal class NoMembership : WidgetAccount(null)

internal abstract class WidgetAccount(private val role: CollectionRole?) : StiklingApplication() {
    private val person = id(2)
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", Long.MAX_VALUE, "refresh", null, null, person)),
        FakeAuthServer(),
    )

    override fun onCreate() {
        runBlocking {
            val store = records.open()
            val memberships = listOfNotNull(role?.let { Membership(id(3), "Home", it) })
            store.saveDirectory(CollectionDirectory(person, memberships))
            store.saveSyncState(RecordSpace(RecordOwner.Person, person), SyncState(1, "settings"))
        }
        super.onCreate()
    }
}
