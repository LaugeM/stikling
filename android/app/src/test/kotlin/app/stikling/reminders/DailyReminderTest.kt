package app.stikling.reminders

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.collectionSpace
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.util.TimeZone
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DailyReminderTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val notifications = shadowOf(manager)
    private val preferences = ReminderPreferences(app)
    private val savedZone: TimeZone = TimeZone.getDefault()

    // Thursday 17 December 2026, 12:00 UTC, which is 13:00 in Copenhagen
    private var now = TodayRecords.now
    private val clock = object : Clock {
        override fun now(): Instant = now
    }
    private val controller = ReminderController(app, clock)

    @Before
    fun setUp() {
        // Signing out cancels the waiting sync job
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Copenhagen"))
        reminderClock = clock
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(savedZone)
        reminderClock = Clock.System
        runBlocking {
            if (app is BeforeSettingsPull) {
                preferences.on = false
                app.account.signOut()
            }
            app.records.close()
        }
    }

    /** Where the alarm goes for a notification due at [due], seen from the test's clock now. */
    private fun wake(due: String) = DailyReminderScheduler.wakeAt(now, Instant.parse(due))

    private fun alarmTimes(): List<Instant> = alarms.scheduledAlarms.map { Instant.fromEpochMilliseconds(it.triggerAtMs) }

    private fun shown(): List<Notification> = notifications.allNotifications

    /** Waits for what the receivers started, which ends when its work does. */
    private fun awaitReceivers() = runBlocking {
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
    }

    private fun settings() = runBlocking {
        app.records.open().find(RecordKey(MainSpaces.person, "settings", SETTINGS_ID))?.data
    }

    private fun aQuarantinedPlant() = runBlocking {
        app.records.open().put("plants", """{"id":"${TodayRecords.id(1)}","nickname":"Fern","quarantinedSince":"2026-11-20"}""")
    }

    /** Turns it on at 13:00 on the 17th, then lets the clock run to the minute after the next 08:00. */
    private fun turnOnAndWaitForTheAlarm() {
        runBlocking { controller.turnOn() }
        now = Instant.parse("2026-12-18T07:00:30Z")
    }

    @Test
    fun turningOnSetsOneAlarmAtTheNextEightLocal() {
        val time = runBlocking { controller.turnOn() }

        assertEquals(LocalTime(8, 0), time)
        assertTrue(controller.isOn)
        assertEquals(listOf(wake("2026-12-18T07:00:00Z")), alarmTimes())
        assertTrue(alarms.scheduledAlarms.single().isAllowWhileIdle)
        assertNull(settings())
    }

    @Test
    fun aTimeAlreadyPickedStaysWhenTurningOn() {
        runBlocking {
            controller.setTime(LocalTime(19, 30))
            controller.turnOn()
        }

        assertEquals("19:30:00", settings()!!["notifyAt"]!!.jsonPrimitive.content)
        assertEquals(listOf(wake("2026-12-17T18:30:00Z")), alarmTimes())
    }

    @Test
    @Config(application = BeforeSettingsPull::class)
    fun anAlarmBeforeTheFirstSettingsPullRetriesWithoutHandlingTheDay() = runBlocking {
        val cached = app.sync.state.first { it.localLoaded }
        assertEquals(collectionSpace(id(2), id(3)), cached.active?.space)
        assertFalse(cached.settingsReady)
        preferences.on = true
        now = Instant.parse("2026-12-18T07:00:30Z")

        handleReminderAlarm(app, clock)

        assertTrue(shown().isEmpty())
        assertNull(preferences.handledOn)
        assertEquals(listOf(now + RETRY_AFTER), alarmTimes())
    }

    @Test
    @Config(application = BeforeSettingsPull::class)
    fun reschedulingBeforeTheFirstSettingsPullRetriesInsteadOfUsingEight() = runBlocking {
        val cached = app.sync.state.first { it.localLoaded }
        assertEquals(id(2), cached.active?.personId)
        assertFalse(cached.settingsReady)
        preferences.on = true

        DailyReminderScheduler.reschedule(app, clock)

        assertEquals(listOf(now + RETRY_AFTER), alarmTimes())
        assertTrue(shown().isEmpty())
        assertNull(preferences.handledOn)
    }

    @Test
    fun nothingDueShowsNothingAndHandlesTheDay() {
        turnOnAndWaitForTheAlarm()

        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
        assertEquals(listOf(wake("2026-12-19T07:00:00Z")), alarmTimes())
    }

    @Test
    fun somethingDueShowsTheNotification() {
        aQuarantinedPlant()
        turnOnAndWaitForTheAlarm()

        runBlocking { handleReminderAlarm(app, clock) }

        val notification = shown().single()
        assertEquals("daily", notification.channelId)
        assertEquals("Today in Stikling", notification.extras.getString(Notification.EXTRA_TITLE))
        val text = notification.extras.getString(Notification.EXTRA_TEXT)
        assertFalse(text.isNullOrBlank())
        assertEquals(text, notification.extras.getString(Notification.EXTRA_BIG_TEXT))
        assertEquals(Notification.CATEGORY_REMINDER, notification.category)
        assertEquals("Daily notification", manager.getNotificationChannel("daily")!!.name)

        val open = shadowOf(notification.contentIntent)
        assertTrue(open.isActivity)
        assertEquals(MainActivity::class.java.name, open.savedIntent.component!!.className)
        assertTrue(open.savedIntent.getBooleanExtra(ReminderNotification.EXTRA_OPEN_TODAY, false))
        assertTrue(open.savedIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
        assertEquals(listOf(wake("2026-12-19T07:00:00Z")), alarmTimes())
    }

    @Test
    fun aSyncedDanishLanguageReachesTheAlarmWithoutOpeningSettings() {
        aQuarantinedPlant()
        turnOnAndWaitForTheAlarm()
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(TodayRecords.record("settings",
                """{"id":"$SETTINGS_ID","notifyAt":"08:00:00","language":"da"}""", MainSpaces.person)))
            handleReminderAlarm(app, clock)
        }
        val notice = shown().single()
        assertEquals("I dag i Stikling", notice.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Daglig notifikation", manager.getNotificationChannel("daily")!!.name)
    }

    @Test
    fun aPlantDueForWateringGetsACheckNotAWateringReminder() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", TodayRecords.monstera())
            with(TodayRecords) {
                store.wateringReminderOn()
                store.weeklyWatering(ago = 40)
            }
        }
        turnOnAndWaitForTheAlarm()

        runBlocking { handleReminderAlarm(app, clock) }

        val text = shown().single().extras.getString(Notification.EXTRA_TEXT)!!
        assertTrue(text, text.startsWith("Check the soil"))
        assertFalse(text, text.contains("water", ignoreCase = true))
    }

    @Test
    fun theSameDayIsNotShownTwice() {
        aQuarantinedPlant()
        turnOnAndWaitForTheAlarm()
        runBlocking { handleReminderAlarm(app, clock) }
        manager.cancelAll()

        now += 10.minutes
        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
    }

    @Test
    fun aDayThatIsNotPickedShowsNothingButIsHandled() {
        aQuarantinedPlant()
        runBlocking {
            controller.setDays(NotifyDays.Picked)
            controller.setWeekdays(listOf(Weekday.Monday))
        }
        turnOnAndWaitForTheAlarm()

        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
        assertEquals(listOf(wake("2026-12-19T07:00:00Z")), alarmTimes())
    }

    @Test
    fun nothingHappensWhenTheNotificationIsOff() {
        aQuarantinedPlant()
        now = Instant.parse("2026-12-18T07:00:30Z")

        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
        assertNull(preferences.handledOn)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun anAlarmThatFiresWithNoNotificationsAllowedStillHandlesTheDay() {
        aQuarantinedPlant()
        notifications.setNotificationsEnabled(false)
        turnOnAndWaitForTheAlarm()

        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
    }

    @Test
    fun theReceiverDoesTheSameWork() {
        aQuarantinedPlant()
        turnOnAndWaitForTheAlarm()

        ReminderReceiver().onReceive(app, Intent(app, ReminderReceiver::class.java))
        awaitReceivers()

        assertEquals(1, shown().size)
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
        assertEquals(listOf(wake("2026-12-19T07:00:00Z")), alarmTimes())
    }

    @Test
    fun aRestartSetsTheAlarmWhenOn() {
        runBlocking { controller.turnOn() }
        // A restart clears the alarms
        DailyReminderScheduler.cancel(app)
        assertTrue(alarms.scheduledAlarms.isEmpty())

        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitReceivers()

        assertEquals(listOf(wake("2026-12-18T07:00:00Z")), alarmTimes())
    }

    @Test
    fun aRestartSetsNothingWhenOff() {
        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitReceivers()

        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun theManifestSendsTheSystemBroadcastsToTheReceiver() {
        for (action in listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )) {
            val receivers = app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0)
            assertEquals(action, listOf(RescheduleReceiver::class.java.name), receivers.map { it.activityInfo.name })
            assertFalse(receivers.single().activityInfo.exported)
        }
        val alarm = app.packageManager.queryBroadcastReceivers(Intent(app, ReminderReceiver::class.java), 0)
        assertFalse(alarm.single().activityInfo.exported)
    }

    @Test
    fun aTimeZoneChangeMovesTheAlarm() {
        runBlocking { controller.turnOn() }
        assertEquals(listOf(wake("2026-12-18T07:00:00Z")), alarmTimes())

        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_TIMEZONE_CHANGED))
        awaitReceivers()

        assertEquals(listOf(wake("2026-12-18T08:00:00Z")), alarmTimes())
    }

    @Test
    fun aChangedTimeMovesTheAlarm() {
        runBlocking {
            controller.turnOn()
            controller.setTime(LocalTime(6, 45))
        }

        assertEquals(listOf(wake("2026-12-18T05:45:00Z")), alarmTimes())
    }

    @Test
    fun turningItOnAgainJustAfterMidnightDoesNotShowYesterdays() {
        aQuarantinedPlant()
        runBlocking { controller.setTime(LocalTime(23, 45)) }
        preferences.handledOn = LocalDate(2026, 12, 14)
        // Ten past midnight on the 18th in Copenhagen
        now = Instant.parse("2026-12-17T23:10:00Z")

        runBlocking {
            controller.turnOn()
            handleReminderAlarm(app, clock)
        }

        assertTrue(shown().isEmpty())
        assertEquals(listOf(wake("2026-12-18T22:45:00Z")), alarmTimes())
    }

    @Test
    fun aLateTimePickedJustAfterMidnightDoesNotShowYesterdays() {
        aQuarantinedPlant()
        runBlocking { controller.turnOn() }
        preferences.handledOn = LocalDate(2026, 12, 14)
        now = Instant.parse("2026-12-17T23:10:00Z")

        runBlocking {
            controller.setTime(LocalTime(23, 45))
            handleReminderAlarm(app, clock)
        }

        assertTrue(shown().isEmpty())
        assertEquals(listOf(wake("2026-12-18T22:45:00Z")), alarmTimes())
    }

    /** Changes the time in the stored settings alone, as a sync from another device does. */
    private fun timeFromAnotherDevice(at: String) = runBlocking {
        dailyReminders(app, ActiveRecords()).setTime(LocalTime(23, 45), Instant.parse(at))
    }

    @Test
    fun aLateTimeFromAnotherDeviceJustAfterMidnightDoesNotShowYesterdays() {
        aQuarantinedPlant()
        runBlocking { controller.turnOn() }
        preferences.handledOn = LocalDate(2026, 12, 14)
        timeFromAnotherDevice("2026-12-17T23:05:00Z")
        now = Instant.parse("2026-12-17T23:10:00Z")

        runBlocking { handleReminderAlarm(app, clock) }

        assertTrue(shown().isEmpty())
        assertEquals(listOf(wake("2026-12-18T22:45:00Z")), alarmTimes())
    }

    @Test
    fun aLateTimeFromAnotherDeviceInTheEveningIsShownAfterMidnight() {
        aQuarantinedPlant()
        runBlocking { controller.turnOn() }
        preferences.handledOn = LocalDate(2026, 12, 16)
        timeFromAnotherDevice("2026-12-17T19:00:00Z")
        now = Instant.parse("2026-12-17T23:10:00Z")

        runBlocking { handleReminderAlarm(app, clock) }

        assertEquals(1, shown().size)
        assertEquals(LocalDate(2026, 12, 17), preferences.handledOn)
    }

    @Test
    fun theFirstLateEveningIsShownWhenTheAlarmComesAfterMidnight() {
        aQuarantinedPlant()
        runBlocking {
            controller.setTime(LocalTime(23, 45))
            controller.turnOn()
        }
        now = Instant.parse("2026-12-17T23:10:00Z")

        runBlocking { handleReminderAlarm(app, clock) }

        assertEquals(1, shown().size)
        assertEquals(LocalDate(2026, 12, 17), preferences.handledOn)
    }

    @Test
    fun turningOffCancelsTheAlarmAndKeepsTheHandledDay() {
        turnOnAndWaitForTheAlarm()
        runBlocking { handleReminderAlarm(app, clock) }
        assertEquals(1, alarms.scheduledAlarms.size)

        runBlocking { controller.turnOff() }

        assertFalse(controller.isOn)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertEquals(LocalDate(2026, 12, 18), preferences.handledOn)
        assertNull(settings())
    }

    @Test
    fun aTimeFarOffIsReachedInStepsSoTheLastAlarmIsClose() {
        val due = Instant.parse("2026-12-19T07:00:00Z")
        var at = due - 24.hours
        var steps = 0
        while (true) {
            val wake = DailyReminderScheduler.wakeAt(at, due)
            if (wake == due) break
            assertTrue(wake > at)
            // Even at the end of Android's window, which is 3/4 of the wait up to an hour, it is still 15 minutes early
            val wait = wake - at
            val latest = wake + minOf(wait * 3 / 4, 60.minutes)
            assertTrue("$latest", latest <= due - 15.minutes)
            at = latest
            steps++
        }
        assertTrue(due - at <= 20.minutes)
        assertTrue("$steps", steps in 1..8)
        // On time, when it is already close
        assertEquals(due, DailyReminderScheduler.wakeAt(due - 20.minutes, due))
        assertEquals(due, DailyReminderScheduler.wakeAt(due + 5.minutes, due))
    }
}

/** A cold start after the directory arrived but the first settings request failed. */
internal class BeforeSettingsPull : StiklingApplication() {
    private val person = id(2)
    private val home = id(3)
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", Long.MAX_VALUE, "refresh", null, null, person)),
        FakeAuthServer(),
    )

    override fun onCreate() {
        runBlocking {
            val store = records.open()
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "Home", CollectionRole.Editor))))
            val plant = TodayRecords.record(
                "plants", """{"id":"${id(1)}","nickname":"Fern","quarantinedSince":"2026-11-20"}""",
                collectionSpace(person, home),
            )
            store.saveLocal(listOf(plant))
        }
        super.onCreate()
    }
}
