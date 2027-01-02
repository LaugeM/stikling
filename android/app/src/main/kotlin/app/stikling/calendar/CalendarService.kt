package app.stikling.calendar

import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.calendar.CalendarAddress
import app.stikling.core.calendar.CalendarApi
import app.stikling.core.calendar.CalendarFeed
import app.stikling.core.calendar.CalendarMutation
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodayNotice
import app.stikling.core.today.WriteContext
import java.security.MessageDigest
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** A private link has no generated toString, serializer or saved-instance-state representation. */
internal class CalendarPage(val on: Boolean, val link: CalendarAddress?, val leftOut: Set<String>, val pending: Boolean = false)

internal interface CalendarActions {
    suspend fun load(): CalendarPage
    suspend fun make(): CalendarPage
    suspend fun off(): CalendarPage
    suspend fun setShown(key: String, shown: Boolean): CalendarPage
}

/** One queue for all settings actions and post-sync uploads on this device. */
internal class CalendarService(
    private val open: suspend () -> RecordStore,
    private val remote: (Login) -> CalendarApi,
    private val device: CalendarDevice,
    private val activeNow: () -> ActiveRecords?,
    private val verified: (ActiveRecords) -> Boolean,
    private val ifPerson: (ActiveRecords, () -> Unit) -> Unit,
    private val ifCollection: (ActiveRecords, () -> Unit) -> Unit,
    private val recheck: suspend (ActiveRecords) -> Unit,
    private val changed: (ActiveRecords) -> Unit,
    private val deviceLanguage: () -> String,
    private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val gate = Mutex()

    /** A link and its local half belong to a person/login generation, not to the collection displayed at POST. */
    private fun personNow(active: ActiveRecords) = activeNow()?.takeIf {
        active.login != null && it.login === active.login && it.personId == active.personId
    } ?: throw CancellationException()

    private fun guarded(active: ActiveRecords, collection: Boolean = false, write: () -> Unit) {
        var ran = false
        (if (collection) ifCollection else ifPerson)(active) { write(); ran = true }
        if (!ran) throw CancellationException()
    }

    private suspend fun settings(active: ActiveRecords) =
        SettingsReader(open().latestSettings(active.person, zone())?.data)

    private suspend fun save(active: ActiveRecords, change: SettingsWrites.() -> RecordWrite) {
        personNow(active)
        val context = WriteContext(active.person, clock.now(), zone(), active.personId) { error("Settings already have an id.") }
        if (open().saveSetting(context, { recheck(active) }, change)) changed(personNow(active))
    }

    /**
     * Finish only the local half of a requested change. GET gives the server's actual state after
     * an uncertain reply or a process restart. A POST or DELETE is never replayed here.
     */
    private suspend fun settle(active: ActiveRecords, on: Boolean): Boolean {
        personNow(active)
        val person = checkNotNull(active.personId)
        val wanted = device.wanted(person)
        if (wanted == null) {
            if (!on) guarded(active) { device.clear() }
            return true
        }
        if (wanted != on) {
            // A possibly sent DELETE followed by GET/on did not prove that the *same* link survived:
            // the deletion may have succeeded and a different device enabled a new link. Do not copy
            // the previous credential back. A request that never reached dispatch still has its link
            // and no such journal. Conversely, GET/off after POST invalidates any link on this device.
            guarded(active) { if (on) device.settled(person) else device.clear() }
            return true
        }
        try {
            save(active) { setCalendarFeed(on) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false // the journal survives even when the person's first settings haven't arrived
        }
        // GET/on after POST permits preference repair, never recovery of the pre-rotation credential.
        guarded(active) { if (on) device.settled(person) else device.clear() }
        return true
    }

    fun forPerson(active: ActiveRecords): CalendarActions = object : CalendarActions {
        private val person = checkNotNull(active.personId)
        private val api get() = remote(checkNotNull(active.login))

        private suspend fun page(on: Boolean, ready: Boolean): CalendarPage {
            val left = if (ready) settings(active).calendarLeaveOut else emptySet()
            personNow(active)
            return CalendarPage(on, if (on && ready) device.link(person) else null, left, pending = !ready)
        }

        override suspend fun load() = gate.withLock {
            personNow(active)
            val on = api.isOn()
            val pending = device.wanted(person) != null
            val ready = settle(active, on)
            if (pending && ready && on) uploadQuietly(personNow(active), force = true)
            page(on, ready)
        }

        private fun mutation(on: Boolean) = CalendarMutation(
            begin = { guarded(active) { device.begin(person, on) } },
            restore = { guarded(active) { device.rejected(person) } },
        )

        override suspend fun make() = gate.withLock {
            val link = api.newLink(mutation(true))
            guarded(active) { device.replace(person, link) }
            val ready = settle(active, true)
            if (ready) uploadQuietly(personNow(active), force = true)
            page(true, ready)
        }

        override suspend fun off() = gate.withLock {
            api.turnOff(mutation(false))
            guarded(active) { device.removed(person) }
            page(false, settle(active, false))
        }

        override suspend fun setShown(key: String, shown: Boolean) = gate.withLock {
            require(key in CalendarFeed.parts)
            save(active) { setCalendarPartShown(key, shown) }
            uploadQuietly(personNow(active), force = true)
            page(true, true)
        }
    }

    /** Also sent from a device that didn't make the link; never read it to build the payload. */
    suspend fun afterSync(active: ActiveRecords) = gate.withLock {
        if (activeNow() != active || active.login == null || active.personId == null) return@withLock
        try {
            if (device.wanted(active.personId) != null && !settle(active, remote(active.login).isOn())) return@withLock
            uploadQuietly(active, force = false)
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            // A lost response changes neither the saved preference nor its pending direction.
        }
    }

    private suspend fun uploadQuietly(active: ActiveRecords, force: Boolean) {
        try {
            if (activeNow() != active || !verified(active)) return
            val login = active.login ?: return
            val collection = active.collectionId ?: return
            val person = active.personId ?: return
            val read = settings(active)
            if (read.flag("calendarFeed") != true) return
            val left = read.calendarLeaveOut
            val language = read.language ?: deviceLanguage()
            if (read.unreadable) return // never send categories the person might have excluded
            val now = clock.now()
            val localZone = zone()
            val today = now.toLocalDateTime(localZone).date
            val data = TodayLoader(open(), active.person).load(active.space, today, localZone, TodayNotice.DAYS_AHEAD)
            if (data.unreadable != 0) return // do not replace a good feed with incomplete readings
            val body = CalendarApi.body(CalendarFeed.days(data, now, localZone, language, left))
            val hash = MessageDigest.getInstance("SHA-256").digest(body.encodeToByteArray()).toHexString()
            val stamp = "$today|$collection|$hash"
            if (!force && device.stamp(person) == stamp) return
            // A collection change during the HTTP call may require resending the former collection's days.
            guarded(active, collection = true) { device.setStamp(person, null) }
            if (remote(login).putDays(collection, body)) guarded(active, collection = true) { device.setStamp(person, stamp) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No log (exceptions can quote a body). No receipt, so the next successful sync tries again.
        }
    }
}

internal fun calendarService(app: StiklingApplication, device: CalendarDevice) = CalendarService(
    open = app.records::open, remote = app::calendarApi, device = device,
    activeNow = { app.sync.state.value.calendarRecords }, verified = { app.sync.calendarReady(it) },
    ifPerson = { active, write -> app.sync.ifCalendarPerson(active, write) },
    ifCollection = { active, write -> app.sync.ifCurrent(active, write) }, recheck = { app.sync.recheckSettings(it) },
    changed = { app.sync.localWrite(it) },
    deviceLanguage = { if (app.baseContext.resources.configuration.locales[0].language == "da") "da" else "en" },
)
