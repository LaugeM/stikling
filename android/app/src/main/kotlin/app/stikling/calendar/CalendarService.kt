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
import app.stikling.core.settings.FreshPersonalSettings
import app.stikling.core.storage.RawRecord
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
internal class CalendarPage(
    val on: Boolean, val link: CalendarAddress?, val leftOut: Set<String>, val pending: Boolean,
    val addressVersion: Long, val askReplace: Boolean, val heldHere: Boolean,
)

internal interface CalendarActions {
    suspend fun load(): CalendarPage
    suspend fun make(replace: Boolean = false): CalendarPage
    fun useIfCurrent(link: CalendarAddress, use: () -> Unit): Boolean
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
    private val recheck: suspend (ActiveRecords) -> RawRecord?,
    private val changed: (ActiveRecords) -> Unit,
    private val deviceLanguage: () -> String,
    private val checkAddress: suspend (CalendarAddress) -> Boolean,
    private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val gate = Mutex()
    val addressVersion get() = device.version
    private var editLogin: Login? = null
    private var edits = FreshPersonalSettings()

    @Synchronized private fun editsFor(login: Login): FreshPersonalSettings {
        if (editLogin !== login) { editLogin = login; edits = FreshPersonalSettings() }
        return edits
    }

    @Synchronized fun forgetSession() { editLogin = null; edits = FreshPersonalSettings() }

    /** A link and its local half belong to a person/login generation, not to the collection displayed at POST. */
    private fun personNow(active: ActiveRecords) = activeNow()?.takeIf {
        active.personId != null && active.login != null && it.login === active.login && it.personId == active.personId
    } ?: throw CancellationException()

    private fun guarded(active: ActiveRecords, collection: Boolean = false, write: () -> Unit) {
        var ran = false
        (if (collection) ifCollection else ifPerson)(active) { write(); ran = true }
        if (!ran) throw CancellationException()
    }

    private suspend fun settings(active: ActiveRecords) =
        SettingsReader(open().latestSettings(active.person, zone())?.data)

    private suspend fun save(active: ActiveRecords, change: SettingsWrites.() -> RecordWrite): Boolean {
        personNow(active)
        val context = WriteContext(active.person, clock.now(), zone(), active.personId) { error("Settings already have an id.") }
        val saved = editsFor(checkNotNull(active.login)).save(open(), context, { recheck(active) }) {
            personNow(active) // inside the pull lock, after the network round trip
            change()
        }
        if (saved) changed(personNow(active))
        return saved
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
            guarded(active) {
                when {
                    // A lost POST can still be in flight when the first GET reports off. Keep the
                    // intent across restarts but never offer the old link or replay the POST.
                    wanted && device.link(person) == null -> device.forgetAddress(person)
                    on -> device.settled(person) // a later GET/on cannot identify the pre-DELETE link
                    else -> device.clear() // confirmed local POST, followed by a remote turn-off
                }
            }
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
        private val person get() = personNow(active).personId ?: throw CancellationException()
        private val api get() = remote(checkNotNull(active.login))

        private suspend fun page(on: Boolean, ready: Boolean, ask: Boolean = false): CalendarPage {
            personNow(active)
            var link = if (on && ready) device.candidate(person) else null
            var heldHere = false
            val remote = if (ready && on) recheck(active) else null
            val local = if (ready && on) open().latestSettings(active.person, zone()) else null
            val read = SettingsReader(editsFor(checkNotNull(active.login)).forDisplay(local, remote)?.data)
            if (link != null) {
                val server = SettingsReader(remote?.data)
                val cached = SettingsReader(local?.data)
                val remoteFlag = server.flag("calendarFeed")
                val localFlag = cached.flag("calendarFeed")
                if (cached.unreadable || server.unreadable) throw IllegalStateException("Unreadable calendar preference.")
                when {
                    // A stale local true never overrides an explicit server false. Quarantine, not
                    // deletion: the new credential might still be waiting for our first true to sync.
                    remoteFlag == false || localFlag == false -> {
                        guarded(active) { device.holdAddress(person) }
                        heldHere = true
                        link = null
                    }
                    !checkAddress(link) -> { guarded(active) { device.forgetAddress(person) }; link = null }
                    else -> guarded(active) { device.releaseAddress(person) }
                }
            }
            personNow(active)
            return CalendarPage(on, link, read.calendarLeaveOut, pending = !ready,
                addressVersion = device.version.value, askReplace = ask && !heldHere, heldHere = heldHere)
        }

        override fun useIfCurrent(link: CalendarAddress, use: () -> Unit): Boolean {
            var used = false
            // Serialize the last, non-suspending hand-off with sign-out and private-file changes.
            ifPerson(active) {
                if (device.link(person)?.https == link.https) { use(); used = true }
            }
            return used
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

        override suspend fun make(replace: Boolean) = gate.withLock {
            personNow(active)
            if (!replace && api.isOn()) {
                // It was off when Settings opened; only an explicit second tap can rotate it.
                return@withLock page(true, settle(active, true), ask = true)
            }
            val link = api.newLink(mutation(true))
            guarded(active) { device.replace(person, link) }
            val ready = settle(active, true)
            if (ready) uploadQuietly(personNow(active), force = true)
            page(true, ready)
        }

        override suspend fun off() = gate.withLock {
            personNow(active)
            api.turnOff(mutation(false))
            guarded(active) { device.removed(person) }
            page(false, settle(active, false))
        }

        override suspend fun setShown(key: String, shown: Boolean) = gate.withLock {
            require(key in CalendarFeed.parts)
            if (save(active) { setCalendarPartShown(key, shown) }) uploadQuietly(personNow(active), force = true)
            val on = api.isOn()
            page(on, settle(active, on))
        }
    }

    /** Also sent from a device that didn't make the link; never read it to build the payload. */
    suspend fun afterSync(active: ActiveRecords) = gate.withLock {
        if (activeNow() != active || active.login == null || active.personId == null) return@withLock
        try {
            if (device.wanted(active.personId) != null) {
                val on = remote(active.login).isOn()
                if (!settle(active, on) || !on) return@withLock
            }
            uploadQuietly(active, force = false)
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            // A lost response changes neither the saved preference nor its pending direction.
        }
    }

    private suspend fun uploadQuietly(active: ActiveRecords, force: Boolean) {
        try {
            if (activeNow() != active) return
            val login = active.login ?: return
            val person = active.personId ?: return
            val read = settings(active)
            val enabled = read.flag("calendarFeed")
            if (enabled != true) {
                if (enabled == false) guarded(active) { device.holdAddress(person) }
                return
            }
            // The personal off flag also applies when there is no verified collection to upload.
            if (!verified(active)) return
            val collection = active.collectionId ?: return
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
            else guarded(active) { device.forgetAddress(person) } // authenticated 404: the feed did not exist
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No log (exceptions can quote a body). No receipt, so the next successful sync tries again.
        }
    }
}

internal fun calendarService(app: StiklingApplication, device: CalendarDevice) = CalendarService(
    open = app.records::open, remote = { app.syncApi(it).calendar }, device = device,
    activeNow = { app.sync.state.value.calendarRecords }, verified = { app.sync.calendarReady(it) },
    ifPerson = { active, write -> app.sync.ifCalendarPerson(active, write) },
    ifCollection = { active, write -> app.sync.ifCurrent(active, write) }, recheck = { app.sync.readCalendarSettings(it) },
    changed = { app.sync.localWrite(it) }, checkAddress = app::checkCalendarAddress,
    deviceLanguage = { if (app.baseContext.resources.configuration.locales[0].language == "da") "da" else "en" },
)
