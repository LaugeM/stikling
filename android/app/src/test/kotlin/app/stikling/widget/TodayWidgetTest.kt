package app.stikling.widget

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.collectionSpace
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.reminders.BeforeSettingsPull
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.monstera
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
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
    fun closeTheStore() = runBlocking { app.records.close() }

    private suspend fun read(daysLater: Int = 0): WidgetState {
        val states = mutableListOf<WidgetState>()
        updateTodayWidgets(app, TodayRecords.now + daysLater.days, TimeZone.UTC) { states.add(it) }
        return states.single()
    }

    @Test
    fun anEmptyCollectionShowsTodaysFirstStepAndTheDateChangesTomorrow() = runBlocking {
        assertEquals(WidgetState("Thursday 17 December", "Start with a plant", "Open Stikling"), read())
        assertEquals("Friday 18 December", read(1).heading)
    }

    @Test
    fun aRecordThatCannotBeReadLeavesTheCountsOfTheRest() = runBlocking {
        val store = app.records.open()
        store.put("plants", monstera(), """{"id":"${id(2)}","medium":"Nothing"}""")
        assertEquals(WidgetState("Thursday 17 December", "1 plant · 0 propagations going", null), read())
    }

    @Test
    fun onlyUnreadableRecordsAreNotShownAsAnEmptyCollection() = runBlocking {
        app.records.open().put("plants", """{"id":"${id(2)}","medium":"Nothing"}""")
        assertEquals(WidgetState("Stikling", null, "Open Stikling"), read())
    }

    @Test
    @Config(application = NoMembership::class)
    fun aSignInWithoutACollectionHidesLocalPlants() = runBlocking {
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

    private suspend fun duePlant(space: RecordSpace) {
        val store = app.records.open()
        val person = app.sync.active().person
        store.saveLocal(listOf(record("settings", """{"id":"$SETTINGS_ID","wateringReminder":true}""", person)))
        store.saveLocal(listOf(record("plants", monstera(), space)) + (0..4).map {
            val on = day(-20 - it * 7)
            record(
                "careLogs",
                """{"id":"${id(10 + it)}","plantId":"${id(1)}","occurredOn":"$on","kind":"Watered"}""",
                space,
            )
        })
    }

    @Test
    @Config(application = WidgetCollections::class)
    fun switchingCollectionsClearsEveryCopyBeforeShowingTheHelpersCounts() = runBlocking {
        val original = app.sync.active()
        duePlant(original.space)
        val shared = collectionSpace(id(2), id(4))
        duePlant(shared)
        app.records.open().saveLocal(listOf(record("plants", monstera(2), shared)))
        val old = read()
        assertEquals("Check 1 plant", old.action)
        val manager = AppWidgetManager.getInstance(app)
        val launcher = shadowOf(manager)
        val ids = intArrayOf(11, 12)
        for (number in ids) {
            launcher.addBoundWidget(number, AppWidgetProviderInfo().apply {
                provider = ComponentName(app, TodayWidgetReceiver::class.java)
            })
        }
        manager.updateAppWidget(ids, old.views(app))
        app.sync.choose(original, id(4))
        app.sync.ifCurrent(original) { error("A late read cannot publish the first collection.") }
        for (number in ids) {
            val card = launcher.getViewFor(number)
            assertEquals("Today. Stikling. Open Stikling", card.contentDescription)
            assertEquals(View.GONE, card.findViewById<TextView>(R.id.widget_counts).visibility)
        }
        assertEquals(WidgetState("Thursday 17 December", "2 plants · 0 propagations going", null), read())
    }

    @Test
    @Config(application = WidgetCollections::class)
    fun signingOutShowsOnlyPlantsSavedWithoutAnAccount() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val previous = app.sync.active()
        duePlant(previous.space)
        app.records.open().put("plants", monstera(2), monstera(3))
        assertEquals("Check 1 plant", read().action)
        app.account.signOut()
        app.sync.ifCurrent(previous) { error("A late read cannot publish the signed-out collection.") }
        assertEquals(WidgetState("Thursday 17 December", "2 plants · 0 propagations going", null), read())
    }

    @Test
    @Config(qualifiers = "da")
    fun theSoilCheckFollowsTheRoundAndDisappearsWhileAway() = runBlocking {
        val store = app.records.open()
        store.put("plants", monstera(), monstera(2))
        store.wateringReminderOn()
        store.weeklyWatering()
        store.weeklyWatering(2)
        assertEquals(WidgetState("torsdag den 17. december", "2 planter · 0 stiklinger i gang", "Tjek 2 planter"), read())
        store.put("awayStretches", """{"id":"${id(3)}","from":"${day(-2)}","until":"${day(5)}","kind":"Away"}""")
        assertNull(read().action)
    }

    @Test
    fun theWidgetSetsOneAlarmForLocalMidnightAndCancelsItWhenRemoved() = runBlocking {
        val manager = AppWidgetManager.getInstance(app)
        shadowOf(manager).addBoundWidget(11, AppWidgetProviderInfo().apply {
            provider = ComponentName(app, TodayWidgetReceiver::class.java)
        })
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val receiver = TodayWidgetReceiver()
        val now = ZonedDateTime.now()
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        repeat(2) {
            receiver.onUpdate(app, manager, intArrayOf(11))
            reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        }
        assertEquals(midnight.toInstant().toEpochMilli(), alarms.scheduledAlarms.single().triggerAtMs)
        assertTrue(shadowOf(manager).getViewFor(11).contentDescription.contains("Start with a plant"))
        receiver.onDisabled(app)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun theWholeCardOpensToday() = runBlocking {
        val card = read().views(app).apply(app, FrameLayout(app))
        assertEquals("Today. Thursday 17 December. Start with a plant. Open Stikling", card.contentDescription)
        assertTrue(card.performClick())
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(ReminderNotification.EXTRA_OPEN_TODAY, false))
    }
}

internal class NoMembership : WidgetCollections(emptyList())

internal open class WidgetCollections(
    private val memberships: List<Membership> = listOf(
        Membership(id(3), "Home", CollectionRole.Editor, isOwner = true),
        Membership(id(4), "Shared", CollectionRole.Helper),
    ),
) : StiklingApplication() {
    private val person = id(2)
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", Long.MAX_VALUE, "refresh", null, null, person)),
        FakeAuthServer(),
    )

    override fun onCreate() {
        runBlocking {
            val store = records.open()
            store.saveDirectory(CollectionDirectory(person, memberships))
            store.saveSyncState(RecordSpace(RecordOwner.Person, person), SyncState(1, "settings"))
        }
        super.onCreate()
    }
}
