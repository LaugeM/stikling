package app.stikling

import android.util.Log
import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.account.PhoneCopyAnswer
import app.stikling.core.media.MediaStore
import app.stikling.core.settings.readPersonalSettings
import app.stikling.core.reminders.DailyReminders
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.countPending
import app.stikling.core.storage.signedInCollection
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.DeletedMedia
import app.stikling.core.sync.HttpSyncServer
import app.stikling.core.sync.SyncHttpException
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.RefusedUploads
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRun
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.mainCollection
import app.stikling.core.sync.sendsFiles
import app.stikling.core.sync.sendsPhotos
import app.stikling.core.sync.settingsReady
import app.stikling.core.tidy.RecentlyRemoved
import app.stikling.core.today.WriteContext
import app.stikling.pots.adoptContainers
import app.stikling.sellers.adoptSellers
import app.stikling.storage.RestoreCleanupException
import app.stikling.storage.backup.BackupZipReader
import app.stikling.storage.backup.BackupZipWriter
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal fun collectionSpace(personId: String, id: String) = signedInCollection(personId, id)

internal data class ActiveRecords(
    val login: Login? = null,
    val personId: String? = null,
    val collectionId: String? = null,
    val role: CollectionRole? = null,
) {
    val person = personId?.let { RecordSpace(RecordOwner.Person, it) } ?: MainSpaces.person
    val space = if (collectionId == null) MainSpaces.collection else collectionSpace(checkNotNull(personId), collectionId)
    val canEdit = login == null || role == CollectionRole.Editor
    // Looked over can also change a put-off, which a helper can't write.
    val canRound = canEdit
    // Just one plant: a helper may add care logs and notes, but not the history entry Looked over.
    val canLog = canRound || role == CollectionRole.Helper
}

internal class PhotoRestoreBusy : Exception()
internal class RestoreNeedsConnection(cause: Exception) : Exception(cause)
internal class RestoreAccessDenied : Exception()

internal class SettingsUnavailableException(cause: Exception) : Exception(cause)

internal data class SyncStatus(
    val signedIn: Boolean = false,
    val localLoaded: Boolean = false,
    val settingsReady: Boolean = false,
    val active: ActiveRecords? = null,
    val memberships: List<Membership> = emptyList(),
    val running: Boolean = false,
    val failed: Boolean = false,
    val unreachable: Boolean = false,
    /** The API takes no more from this version of the app. Nothing is sent before an update. */
    val tooOld: Boolean = false,
    val lastSuccess: Long? = null,
    val pending: Int? = null,
    /** Records saved before signing in that should have moved into the collection and are still here. */
    val signedOutLeft: Boolean = false,
    /** Non-null on Account while an anonymous copy waits, or can still be combined later. */
    val phoneCopy: PhoneCopy? = null,
    val phoneAnswerFailed: Boolean = false,
    val phoneCopyNeedsMembership: Boolean = false,
    /** Photos and files the server won't take. They are among the [pending] ones. */
    val refusedMedia: Int = 0,
    /** The sign-in, even before a collection has been selected. Never saved to disk. */
    val accountLogin: Login? = null,
    /** Calendar links are personal even when the account belongs to no collection. */
    val calendarAccount: ActiveRecords? = null,
) {
    val calendarRecords: ActiveRecords? get() {
        if (!signedIn) return null
        fun identified(who: ActiveRecords?) = who?.takeIf { it.login != null && it.personId != null }
        val login = active?.login
        return identified(active) ?: identified(calendarAccount)?.takeIf { login == null || it.login === login }
    }
}

/** Asks Android to run [AppSync.runJob] when there is a connection, also after the process has stopped. */
internal interface SyncJobs {
    /** Replaces a job that is already there, so one that is just ending can't swallow this one. */
    fun queue()

    fun cancel()
}

/** One sync, shared by everyone who asked for it before it began. */
private class Run {
    val end = CompletableDeferred<RunEnd>()

    /** The collections it pulled all of. Read after [end]. */
    var pulled = emptySet<RecordSpace>()

    /** A job waits for this run and tries again itself if the run fails. */
    var job = false
}

/** One call of [AppSync.runJob]. */
private class RunningJob {
    /** Something asked for a job meanwhile, so this one has to look again before it ends. */
    var again = false
}

private enum class RunEnd { Done, Failed, TooOld, SignedOut }

/**
 * One queue per sign-in. A write during a slow run always gets another turn. After /me, before
 * the first pull or push, merge signed-out records into the main collection and personal settings
 * into the person's space. Only an editor can take the collection, so for anyone else the records
 * stay, [SyncStatus.signedOutLeft] says so, and each sync looks again. Sign-out hides these spaces.
 */
internal class AppSync(
    private val scope: CoroutineScope,
    private val session: AccountSession,
    private val open: suspend () -> SignInStore,
    private val media: () -> MediaStore,
    private val api: (Login) -> HttpSyncServer,
    private val view: MutableStateFlow<CollectionView>,
    private val readLast: (String) -> Long?,
    private val saveLast: (String, Long) -> Unit,
    private val clearNotification: () -> Unit,
    private val reschedule: suspend () -> Unit,
    private val readChoice: (String) -> String? = { null },
    private val saveChoice: (String, String?) -> Unit = { _, _ -> },
    private val jobs: SyncJobs,
    private val refreshWidgets: (clear: Boolean) -> Unit,
    private val forget: (RecordSpace) -> Unit = {},
    /** How often to sync while the app is on screen, as on the web. */
    private val every: Duration = 5.minutes,
    private val freeFailed: (Exception) -> Unit = {
        Log.w("AppSync", "Old deleted photos and files weren't freed: ${it.javaClass.name}")
    },
    private val adoptFailed: (Exception) -> Unit = {
        Log.w("AppSync", "Seller or container adoption failed: ${it.javaClass.name}")
    },
    private val clearViewerCopies: () -> Unit = {},
    private val sendPageRenames: suspend (Login, String, String) -> Unit = { _, _, _ -> },
    /** The tag renames [sendPageRenames] still has to send for a collection. */
    private val pageRenames: suspend (RecordSpace) -> Set<String> = { emptySet() },
    private val sendCalendar: suspend (ActiveRecords) -> Unit = {},
    private val forgetCalendar: () -> Unit = {},
    // A reference, not permission to move. It survives sign-out, but belongs to exactly one person.
    private val readFormerMains: (String) -> Set<String> = { emptySet() },
    private val saveFormerMains: (String, Set<String>) -> Unit = { _, _ -> },
) {
    private val status = MutableStateFlow(SyncStatus())
    val state = status.asStateFlow()
    private var login: Login? = null
    private var worker: Job? = null
    private var debounce: Job? = null
    private var requests = Channel<Unit>(Channel.CONFLATED)
    private var wanted: Run? = null
    private var current: Run? = null
    /** The last run of this sign-in got through, so only pending changes call for another. */
    private var settled = false
    private var observed = false
    private var started = false
    private var timer: Job? = null
    // Each run creates a new engine. Backups and restores must exclude every run, even across sign-ins.
    private val operations = Mutex()
    // A restore takes over the writes to its collection's media, so no photo is fetched during one.
    private val fetches = Mutex()
    private var refusals = RefusedUploads()
    /** The collections [freeDeleted] has run for since the app started. */
    private val swept = mutableSetOf<RecordSpace>()
    /** The collections of an account that the last run pulled all of. */
    private val pulled = mutableSetOf<RecordSpace>()
    private var calendarSettingsVerified = false
    /** The collections adoption has run for, and nothing has come to since. */
    private val adopted = mutableSetOf<RecordSpace>()
    private var job: RunningJob? = null

    init {
        bump(null)
        scope.launch { session.observe(::changeAccount) }
    }

    /**
     * The app came to the front: sync now, and again on a timer until [hidden]. Alarm receivers only
     * need the cached directory and never call this. Before the sign-in has been read there is
     * nothing to sync, and [changeAccount] asks for the one run instead.
     */
    @Synchronized
    fun shown() {
        if (timer?.isActive == true) return
        started = true
        refresh()
        freeDeleted()
        makeSellersOpened()
        timer = scope.launch {
            while (true) {
                delay(every)
                refresh()
            }
        }
    }

    /** The app left the screen. A job holds the process while a run that has begun is finished. */
    @Synchronized
    fun hidden() {
        timer?.cancel()
        timer = null
        if (current?.job == false) queueJob()
    }

    fun refresh() {
        request(null)
    }

    /** Asks for a run that begins after this call. Null when nobody, or no longer [expected], is signed in. */
    @Synchronized
    private fun request(expected: Login?, job: Boolean = false): Run? {
        if (login == null || expected != null && login !== expected) return null
        val run = wanted ?: Run().also { wanted = it }
        if (job) run.job = true
        requests.trySend(Unit)
        return run
    }

    @Synchronized
    private fun begin(expected: Login): Run? {
        if (login !== expected) return null
        return wanted?.also {
            wanted = null
            current = it
        }
    }

    @Synchronized
    private fun end(expected: Login, run: Run, end: RunEnd) {
        if (login === expected) {
            current = null
            settled = end == RunEnd.Done
            run.pulled = pulled.toSet()
            // A run the app was too old for gets no job, since another try can't succeed.
            if (end == RunEnd.Failed && !run.job) queueJob()
        }
        run.end.complete(end)
    }

    /**
     * Queueing replaces a job that is running, and then Android can stop the process in the middle of
     * its sync. The running one takes another turn instead. If the process dies first, Android starts
     * that job again by itself, so nothing is forgotten.
     */
    @Synchronized
    private fun queueJob() {
        val running = job
        if (running != null) running.again = true else jobs.queue()
    }

    /**
     * What the background job does. It waits for the stored sign-in and then for a whole run in the
     * same queue as everything else, so Android keeps the process until a rotated token is saved.
     * False asks to be tried again later. A job never carries over to the next sign-in.
     */
    suspend fun runJob(): Boolean {
        state.first { it.localLoaded }
        val running = RunningJob()
        synchronized(this) { job = running }
        try {
            while (true) {
                val sent = sendWaiting()
                synchronized(this) {
                    // From here on a change queues a job of its own.
                    if (!sent || !running.again || job !== running) {
                        if (job === running) job = null
                        return sent
                    }
                    running.again = false
                }
            }
        } finally {
            synchronized(this) { if (job === running) job = null }
        }
    }

    private suspend fun sendWaiting(): Boolean {
        val (expected, running) = join() ?: return true
        when (running?.end?.await()) {
            RunEnd.Failed -> return false
            RunEnd.TooOld, RunEnd.SignedOut -> return true
            RunEnd.Done, null -> Unit
        }
        if (!waiting(expected)) return true
        val run = request(expected, job = true) ?: return true
        return run.end.await() != RunEnd.Failed
    }

    @Synchronized
    private fun join(): Pair<Login, Run?>? = login?.let { it to current?.apply { job = true } }

    @Synchronized
    private fun isSettled(expected: Login) = settled && login === expected

    private suspend fun waiting(expected: Login): Boolean {
        if (state.value.phoneCopy?.let { it.login === expected && !it.keptApart } == true) return false
        val active = state.value.active
        if (!isSettled(expected) || active?.login !== expected) return true
        return try {
            val store = open()
            val person = checkNotNull(active.personId)
            pendingTotal(store, person, store.directory(person)?.collections.orEmpty().filterNot { it.gone }) > 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }
    }

    @Synchronized
    private fun changeAccount(next: Login?) {
        if (observed || next == null) forgetCalendar()
        worker?.cancel()
        debounce?.cancel()
        requests.close()
        val queue = Channel<Unit>(Channel.CONFLATED)
        requests = queue
        for (run in listOfNotNull(current, wanted)) run.end.complete(RunEnd.SignedOut)
        current = null
        wanted = null
        settled = false
        login = next
        // What is on the phone for an account is only known to be whole after a run of this sign-in.
        pulled.clear()
        calendarSettingsVerified = false
        // A run of the old sign-in can still be ending, so it keeps the ones it has.
        refusals = RefusedUploads()
        job = null
        // The first call only reads the sign-in that was there, and a job for it may have started the
        // process. After that a job belongs to the sign-in that is over. The new one gets its own,
        // so its first sync is finished even if the app is left at once.
        if (observed) {
            jobs.cancel()
            if (next != null) jobs.queue()
        }
        // Sign-out can also happen before a collection has been selected.
        val switchingWithoutCollection = observed && status.value.active == null
        observed = true
        if (next != null && status.value.active == null) bump(null)
        publish(SyncStatus(
            signedIn = next != null,
            accountLogin = next,
            localLoaded = next == null,
            settingsReady = next == null,
            active = if (next == null) ActiveRecords() else null,
        ))
        if (switchingWithoutCollection) refreshWidgets(true)
        if (next != null) {
            worker = scope.launch {
                next.savedPersonId?.let { person ->
                    try {
                        val store = open()
                        val directory = store.directory(person)
                        val members = directory?.collections.orEmpty().filterNot { it.gone }
                        // One the person left is not waiting to move anywhere.
                        val main = next.savedMain.takeUnless { it in next.savedLeaving && members.none { m -> m.id == it } }
                        val sources = waitingSpaces(store, person, members, main, verified = directory != null)
                        val data = sources.filter { store.hasPhoneCopy(it, media()) }
                        val destination = copyDestination(members, main, data.isNotEmpty())
                        val copy = phoneCopy(next, person, destination, data, store).choice
                        if (copy == null || copy.keptApart) select(next, person, members, destination?.id)
                        // Also retain the cached memberships when waiting. Keep apart is a local
                        // choice and must be able to open the existing account copy even offline.
                        update(next) { it.copy(phoneCopy = copy, memberships = members) }
                        val ready = store.settingsReady(RecordSpace(RecordOwner.Person, person))
                        // Said offline too, or the plants would just seem to be gone.
                        val left = copy?.keptApart != true && sources.any { store.holdsRecords(it) }
                        update(next) { it.copy(lastSuccess = readLast(person), settingsReady = ready, signedOutLeft = left) }
                        count(next, person, members)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        update(next) { it.copy(failed = true) }
                    }
                }
                update(next) { it.copy(localLoaded = true) }
                for (request in queue) operations.withLock {
                    val run = begin(next) ?: return@withLock
                    end(next, run, sync(next))
                }
            }
            if (started) refresh()
        }
    }

    /** An alarm can start the process without opening the UI. Only wait for local storage. */
    suspend fun cachedActive(): ActiveRecords? = state.first { it.localLoaded || it.active != null }.active

    // Take both from one sign-in. A cached collection alone does not establish a reminder time.
    suspend fun cachedForReminder(): ActiveRecords? {
        val cached = state.first { it.localLoaded }
        return cached.active?.takeIf { cached.settingsReady }
    }

    suspend fun reminders(active: ActiveRecords): DailyReminders {
        check(active == cachedActive())
        val store = open()
        val zone = TimeZone.currentSystemDefault()
        return DailyReminders(store, active.person, active.space, zone) { recheckSettings(active) }
    }

    /** Calendar edits and link release need the actual response, even if a newer phone row is pending. */
    suspend fun readCalendarSettings(active: ActiveRecords) =
        api(checkNotNull(active.login)).readPersonalSettings(active.person, TimeZone.currentSystemDefault()).also {
            if (!isSignedIn(active)) throw CancellationException()
        }

    /** Before the first settings are made here: another device may have made some since the last sync. */
    suspend fun recheckSettings(active: ActiveRecords) {
        val expected = checkNotNull(active.login)
        try {
            val engine = SyncEngine(open(), api(expected), TimeZone.currentSystemDefault(), now = Clock.System::now)
            // A record that can't be read still exists, so a new one must not be made.
            checkNotNull(engine.pullSettings(active.person))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SettingsUnavailableException(e)
        }
        // Another collection doesn't matter, since the settings are the person's in all of them.
        if (!isSignedIn(active)) throw CancellationException()
    }

    @Synchronized
    fun ifCalendarPerson(active: ActiveRecords, write: () -> Unit) {
        val person = status.value.calendarRecords
        if (active.login != null && login === active.login && person?.personId == active.personId) write()
    }

    @Synchronized
    fun calendarReady(active: ActiveRecords) = active.login != null && active == status.value.active &&
        active.space in pulled && calendarSettingsVerified && status.value.settingsReady

    suspend fun active(): ActiveRecords = checkNotNull(cachedActive())

    /** Call after saving. The collection may have been closed since, but its changes are still sent. */
    @Synchronized
    fun localWrite(active: ActiveRecords) {
        if (active.login !== login) return
        status.value.active?.takeIf { it.space == active.space }?.let {
            bump(it)
            refreshWidgets(false)
        }
        val expected = login ?: return
        // At once, since the process can stop during the wait below.
        queueJob()
        debounce?.cancel()
        val person = checkNotNull(active.personId)
        debounce = scope.launch {
            delay(1_000)
            count(expected, person)
            request(expected)
        }
    }

    /** The app was updated, so what an older version couldn't send gets a job, as after a change. */
    suspend fun appUpdated() {
        state.first { it.localLoaded }
        synchronized(this) { if (login != null) queueJob() }
    }

    /** Whether the sign-in [active] was opened in is still the one, whichever collection is open now. */
    @Synchronized
    fun isSignedIn(active: ActiveRecords): Boolean = active.login === login

    @Synchronized
    fun ifCurrent(active: ActiveRecords, action: () -> Unit) {
        if (active == status.value.active) action()
    }

    @Synchronized
    fun backupSaved(active: ActiveRecords) {
        if (active == status.value.active) bump(active)
    }

    private fun bump(active: ActiveRecords?) {
        val space = active?.space ?: RecordSpace(RecordOwner.Collection, "waiting")
        view.value = CollectionView(space, view.value.revision + 1)
    }

    private fun publish(next: SyncStatus) {
        val previous = status.value.active
        status.value = next
        if (previous != next.active) {
            if (previous != null) {
                clearNotification()
                clearViewerCopies()
                refreshWidgets(true)
            }
            bump(next.active)
            if (next.active != null) scope.launch { reschedule() }
            freeDeleted()
            makeSellersOpened()
        }
    }

    // As on the web, once a start: the images of photos deleted too long ago to be put back and the
    // bytes of deleted files are freed, here for each collection that is opened. Nothing is asked of
    // the server, and the lock keeps sync, backup, restore and removal away meanwhile.
    private fun freeDeleted() {
        val active = status.value.active ?: return
        val space = active.space
        if (!started || !swept.add(space)) return
        scope.launch {
            operations.withLock {
                if (active != state.value.active) {
                    synchronized(this@AppSync) { swept.remove(space) }
                    return@withLock
                }
                try {
                    DeletedMedia(open(), media(), TimeZone.currentSystemDefault())
                        .freeDeleted(space, Clock.System.now() - RecentlyRemoved.window)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    freeFailed(e)
                }
            }
        }
    }

    private fun makeSellersOpened() {
        val active = status.value.active ?: return
        if (started) scope.launch { operations.withLock { makeSellers(active) } }
    }

    /**
     * Makes sellers and containers for legacy text in [active]'s collection, as the web does at
     * start-up, after a sync and after a restore. The caller holds [operations].
     *
     * Wait for a complete pull so we see existing sellers before inferring any from names.
     * With no account the collection is already here.
     */
    private suspend fun makeSellers(active: ActiveRecords) {
        // The role can have changed, or another collection been opened, while this waited its turn
        val due = synchronized(this) {
            active == status.value.active && active.canEdit && (active.login == null || active.space in pulled) &&
                adopted.add(active.space)
        }
        if (!due) return
        try {
            val context = WriteContext(
                active.space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId,
            ) { Uuid.random().toString() }
            open().adoptSellers(context, { isSignedIn(active) }) { localWrite(active) }
            open().adoptContainers(context, { isSignedIn(active) }) { localWrite(active) }
        } catch (e: CancellationException) {
            synchronized(this) { adopted.remove(active.space) }
            throw e
        } catch (e: Exception) {
            // Tried again after the next sync, or when the collection is opened again
            synchronized(this) { adopted.remove(active.space) }
            adoptFailed(e)
        }
    }

    @Synchronized
    private fun update(expected: Login, change: (SyncStatus) -> SyncStatus) {
        if (login !== expected) throw CancellationException()
        publish(change(status.value))
    }

    // The person's own pick wins while it is still available. Otherwise the main collection.
    private fun select(expected: Login, person: String, members: List<Membership>, main: String?) {
        update(expected) { current ->
            val available = members.filterNot { it.gone }
            val preference = readChoice(person)
            val picked = available.firstOrNull { it.id == preference }
            if (picked == null && preference != null && available.isNotEmpty()) saveChoice(person, null)
            val chosen = picked ?: mainCollection(available, main)
            current.copy(
                memberships = available,
                calendarAccount = ActiveRecords(expected, person),
                active = chosen?.let { ActiveRecords(expected, person, it.id, it.role) },
            )
        }
    }

    @Synchronized
    fun choose(active: ActiveRecords, id: String) {
        if (active != status.value.active || active.login == null) return
        val member = status.value.memberships.firstOrNull { it.id == id && !it.gone } ?: return
        saveChoice(checkNotNull(active.personId), member.id)
        publish(status.value.copy(active = active.copy(collectionId = member.id, role = member.role)))
    }

    suspend fun export(
        active: ActiveRecords, folder: File, small: Boolean = false, pages: BackupPages? = null,
        prefix: String = "stikling-backup",
    ) = operations.withLock {
        check(active == state.value.active)
        val store = open()
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val day = now.toLocalDateTime(zone).date
        val files = media()
        val images = active.login?.let { login ->
            MediaSync(store, files, api(login), zone, { active.space }, now = Clock.System::now)
        }
        val id = active.collectionId
        val caller = currentCoroutineContext()
        fun checkCurrent() {
            caller.ensureActive()
            check(active == state.value.active)
        }
        val result = BackupZipWriter(store, files).export(
            active.space, active.person, now, day, prefix = prefix, small = small, readable = pages,
            open = { checkCurrent(); File(folder, it).outputStream().buffered() },
            fetchFullPhoto = {
                checkCurrent()
                images?.fetchPhoto(checkNotNull(id), it, PhotoSize.Full)
            },
            fetchThumbnail = {
                checkCurrent()
                images?.fetchPhoto(checkNotNull(id), it, PhotoSize.Thumbnail)
            },
            fetchFile = {
                checkCurrent()
                images?.fetchFile(checkNotNull(id), it)
            },
        )
        checkCurrent()
        result to day
    }

    /** A local Put back stages its photo-upload receipt while no sync can consume that queue. */
    suspend fun <T> whilePuttingBackPhoto(active: ActiveRecords, action: suspend () -> T): T {
        // Never block navigation while a network operation holds this lock.
        if (!operations.tryLock()) throw PhotoRestoreBusy()
        try {
            check(active.canEdit && active == state.value.active)
            return action()
        } finally {
            operations.unlock()
        }
    }

    /**
     * Syncs, and says whether everything in [active]'s collection was fetched after this call. Without an
     * account it is all here already.
     */
    suspend fun pullNow(active: ActiveRecords): Boolean {
        val expected = active.login ?: return true
        val run = request(expected) ?: return false
        run.end.await()
        return active.space in run.pulled
    }

    /** Like SyncRunner.DownloadMyDataAsync: wait for a fresh attempt, including one requested
     * during another run. A sync problem does not hide the copy already held by the server. */
    suspend fun beforeAccountDownload(expected: Login) {
        val run = request(expected) ?: throw CancellationException()
        if (run.end.await() == RunEnd.SignedOut) throw CancellationException()
    }

    /** A received copy stages images and records under one receipt, like a backup restore. */
    suspend fun commitReceived(active: ActiveRecords, action: suspend () -> Unit) = operations.withLock {
        fetches.withLock {
            check(active.canEdit && active == state.value.active)
            action()
        }
    }

    suspend fun restore(active: ActiveRecords, parts: List<File>, guarded: RecordStore) = operations.withLock {
        fun checkAccess() {
            check(active.canEdit && active == state.value.active)
        }
        checkAccess()
        active.login?.let { expected ->
            // The cached directory is enough for reading offline. Restoring needs current edit rights.
            val me = try {
                api(expected).getMe()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw RestoreNeedsConnection(e)
            }
            checkAccess()
            val member = me.collections.singleOrNull { it.id == active.collectionId && !it.gone }
            if (me.personId != active.personId || member?.role != CollectionRole.Editor) {
                refresh()
                throw RestoreAccessDenied()
            }
        }
        val result = try {
            fetches.withLock {
                BackupZipReader.restore(
                    parts, guarded, media(), active.space, active.person, Clock.System.now(),
                    TimeZone.currentSystemDefault(), ::checkAccess,
                )
            }
        } catch (e: RestoreCleanupException) {
            // The records are saved, and only moving the photos and files into place is left.
            restored(active)
            throw e
        }
        restored(active)
        result
    }

    private suspend fun restored(active: ActiveRecords) {
        synchronized(this) {
            // The backup can have replaced what the server refused.
            if (active.login === login) refusals = RefusedUploads()
            // It can also hold plants whose sellers were never made. For an account, the next run sees
            // to those.
            pulled.remove(active.space)
            adopted.remove(active.space)
        }
        localWrite(active)
        scope.launch { reschedule() }
        makeSellers(active)
    }

    @Synchronized
    private fun refusals(expected: Login): RefusedUploads {
        if (login !== expected) throw CancellationException()
        return refusals
    }

    /**
     * Gets and keeps the full size of a photo someone opened in [space]. False when it can't be had
     * now, and then the thumbnail stays. It doesn't wait for a sync, only for a restore.
     */
    suspend fun fetchFullPhoto(space: RecordSpace, id: String): Boolean {
        val active = state.value.active?.takeIf { it.space == space } ?: return false
        val expected = active.login ?: return false
        val collection = active.collectionId ?: return false
        return try {
            fetches.withLock {
                MediaSync(open(), media(), api(expected), TimeZone.currentSystemDefault(), { space }, now = Clock.System::now)
                    .fetchPhoto(collection, id, PhotoSize.Full)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** Optional account hint. An unreachable server gives no line, never a guess based on local files. */
    suspend fun photoUsage(active: ActiveRecords): app.stikling.core.sync.PhotoUsage? {
        val expected = active.login ?: return null
        val collection = active.collectionId ?: return null
        if (state.value.active != active) return null
        return try {
            api(expected).photoUsage(collection).takeIf { state.value.active == active }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchOrderFile(active: ActiveRecords, id: String): Boolean = fetches.withLock {
        val expected = active.login ?: return@withLock false
        val collection = active.collectionId ?: return@withLock false
        if (active != state.value.active) return@withLock false
        MediaSync(open(), media(), api(expected), TimeZone.currentSystemDefault(), { active.space }, now = Clock.System::now)
            .fetchFile(collection, id)
    }

    private suspend fun removal() = LocalRemoval(open(), media(), forget, pageRenames)

    /** What each person has on this phone from a sign-in, whoever is signed in now. */
    suspend fun beforeLeaving(active: ActiveRecords): Waiting {
        val expected = checkNotNull(active.login)
        request(expected)?.end?.await()
        return operations.withLock { leaveWarning(active) }
    }

    private suspend fun leaveWarning(active: ActiveRecords): Waiting {
        if (active != state.value.active || state.value.memberships.none { it.id == active.collectionId && !it.isOwner }) {
            throw SyncHttpException(409)
        }
        return removal().beforeLeaving(checkNotNull(active.personId), active.space)
    }

    /** Keep this copy for the usual removal warning, even if it was the main collection. */
    suspend fun leave(active: ActiveRecords, accepted: Waiting) = operations.withLock {
        val expected = checkNotNull(active.login)
        val person = checkNotNull(active.personId)
        val id = checkNotNull(active.collectionId)
        val waiting = leaveWarning(active)
        if (!waiting.isWithin(accepted)) return@withLock waiting
        val store = open()
        val directory = store.directory(person)
        try {
            withContext(NonCancellable) {
                val main = session.markLeaving(expected, id)
                // Any failure keeps the collection open and the mark in place. Even a refusal can mean
                // that an earlier try got through, so the next sync asks /me.
                api(expected).people.leave(id)
                select(expected, person, state.value.memberships.filterNot { it.id == id }, main)
                if (directory != null) store.saveDirectory(directory.copy(
                    collections = directory.collections.map {
                        if (it.id == id) it.copy(role = CollectionRole.Viewer, managesPeople = false, isOwner = false, gone = true)
                        else it
                    },
                ))
                // Last, so a stop before this leaves the mark for the next sync.
                session.finishLeaving(expected, id)
            }
        } finally {
            request(expected)
        }
        null
    }

    suspend fun onPhone(): List<OnPhone> = removal().people()

    /**
     * Removes what [person] has on this phone, unless they are signed in or something is only here
     * that they haven't [accepted] losing. Returns what is in the way. No sync, backup, restore or
     * photo download runs meanwhile, and a new sign-in's first sync waits for it. Once begun it isn't
     * cancelled.
     */
    suspend fun removeFromPhone(person: String, accepted: Waiting = Waiting()): Waiting {
        state.first { it.localLoaded }
        return operations.withLock {
            fetches.withLock {
                withContext(NonCancellable) {
                    check(isAway(person)) { "This person is signed in." }
                    removal().remove(person, accepted)
                }
            }
        }
    }

    /**
     * Runs [block] while no sync, backup, restore or removal is under way. A long one isn't waited
     * for longer than [patience], since [block] can also run beside it.
     */
    suspend fun <T> betweenRuns(patience: Duration, block: suspend () -> T): T {
        var held = false
        try {
            withTimeoutOrNull(patience) {
                operations.lock()
                held = true
            }
            return block()
        } finally {
            if (held) operations.unlock()
        }
    }

    // A new sign-in doesn't say who it is before its first sync, which waits while this is asked.
    @Synchronized
    private fun isAway(person: String): Boolean {
        val current = login ?: return true
        val signedIn = status.value.active?.personId ?: current.savedPersonId ?: return false
        return signedIn != person
    }

    /** Done unless the run stopped on something that another try soon could get past, or on the app's age. */
    private suspend fun sync(expected: Login): RunEnd {
        val before = synchronized(this) { calendarSettingsVerified = false; pulled.toSet().also { pulled.clear() } }
        update(expected) { it.copy(running = true, failed = false, unreachable = false) }
        var person = state.value.active?.personId ?: expected.savedPersonId
        var members: List<Membership>? = null
        var success: Long? = null
        var server: HttpSyncServer? = null
        var changed = true
        var done = false
        var calendarCollections = emptySet<String>()
        var calendarSettingsPulled = false
        var left: Boolean? = null
        try {
            server = api(expected)
            val store = open()
            val me = server.getMe()
            session.identify(expected, me.personId, me.name)
            val main = session.settleLeaving(expected, me.collections.filterNot { it.gone }.map { it.id }.toSet())
            person = me.personId
            members = me.collections
            val zone = TimeZone.currentSystemDefault()
            val sources = waitingSpaces(store, person, members, main, verified = true)
            val nonempty = sources.filter { store.hasPhoneCopy(it, media()) }
            val chosen = copyDestination(members, main, nonempty.isNotEmpty())
            val gate = phoneCopy(expected, person, chosen, nonempty, store)
            val copy = gate.choice
            if (chosen == null && nonempty.isNotEmpty()) {
                // There is no named destination the person could agree to. Do not start a
                // settings sync or clean up media while anonymous collection content is waiting.
                session.ifCurrent(expected) { store.rememberCopyDestination(me) }
                update(expected) { it.copy(
                    active = null, calendarAccount = null, memberships = emptyList(),
                    running = false, failed = false, signedOutLeft = true,
                    phoneCopy = null, phoneCopyNeedsMembership = true,
                ) }
                return RunEnd.Done
            }
            if (copy != null && !copy.keptApart) {
                // No mover, media cleanup, engine, settings push, calendar or background sync before the answer.
                session.ifCurrent(expected) { store.rememberCopyDestination(me) }
                update(expected) { it.copy(
                    active = null, calendarAccount = null, memberships = members,
                    running = false, failed = false, signedOutLeft = true, phoneCopy = copy, phoneCopyNeedsMembership = false,
                ) }
                return RunEnd.Done
            }
            update(expected) { it.copy(phoneCopy = copy, phoneAnswerFailed = false, phoneCopyNeedsMembership = false) }
            val engine = SyncEngine(store, server, zone, now = Clock.System::now)
            val mover = SignedOutRecords(store, media(), session, expected, zone, Clock.System::now, engine::pullSettings)
            // Do not call a full mover when the source was empty at the check: a late signed-out
            // write is a new decision. Leave an unclaimed main untouched when no collection is available.
            val moved = when {
                copy?.keptApart == true -> Moved.All
                // The record transaction already committed under the earlier verified name.
                // Finish only its source receipts. Never re-run a move for data that might arrive now.
                gate.finishCommittedOnly -> nonempty.maxOf { mover.finishCommitted(it, collectionSpace(person, checkNotNull(chosen).id)) }
                else -> {
                    val target = ActiveRecords(expected, person, chosen?.id, chosen?.role)
                    val fromSettings = if (MainSpaces.collection in sources && MainSpaces.collection !in nonempty)
                        mover.settingsOnly(target.person) else Moved.All
                    if (fromSettings == Moved.Failed) fromSettings
                    else adopt(expected, mover, nonempty, target, main)
                }
            }
            // An older version may have stopped after copying bytes but before moving their
            // metadata. Clear only its own unreferenced target copies BEFORE any pull can
            // introduce a record for the same id; never touch the anonymous source on Keep.
            for (member in members.filterNot { it.gone }) mover.recover(collectionSpace(person, member.id))
            left = moved != Moved.All
            select(expected, person, members, chosen?.id)
            update(expected) { it.copy(signedOutLeft = moved != Moved.All) }
            update(expected) { it.copy(lastSuccess = readLast(person)) }
            // What was moved in is waiting now, and sending it can take a while.
            count(expected, person, members)
            if (members.isEmpty()) {
                // The engine leaves the directory alone for an empty answer. Hide stale access offline too.
                val gone = store.directory(person)?.collections.orEmpty().map { it.copy(gone = true) }
                store.saveDirectory(CollectionDirectory(person, gone, me.name))
            }
            val space = { id: String -> collectionSpace(me.personId, id) }
            val images = MediaSync(store, media(), server, zone, space, refusals(expected), Clock.System::now)
            val identified = object : SyncServer by server {
                override suspend fun getMe() = me
            }
            var gotPersonalSettings = false
            val run = SyncEngine(store, identified, zone, images, space, Clock.System::now).syncAll {
                gotPersonalSettings = true
                update(expected) { it.copy(settingsReady = true) }
                reschedule()
            }
            if (run.complete()) success = run.syncedAt.toEpochMilliseconds()
            // The calendar only needs the active collection's records and this person's settings.
            // A permanently refused attachment (also in another collection) does not make either incomplete.
            calendarSettingsPulled = gotPersonalSettings && !run.settings.more && moved != Moved.Failed
            synchronized(this) { if (login === expected) calendarSettingsVerified = calendarSettingsPulled }
            calendarCollections = run.collections.filter { (id, result) ->
                val mediaResult = result.media
                !result.more && id !in run.failed && mediaResult != null &&
                    !mediaResult.photos.failed && !mediaResult.files.failed
            }.keys
            for (member in me.collections) {
                val result = run.collections[member.id] ?: continue
                // A record the server refuses can stay refused, and the web sends the renames then too.
                if (member.role != CollectionRole.Editor || result.more) continue
                try {
                    sendPageRenames(expected, me.personId, member.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A pending page rename retries next sync without failing the record sync.
                }
            }
            // A move that failed is tried again soon. One that waits for a role would only fail again.
            done = run.settled() && moved != Moved.Failed
            val refused = run.collections.values.sumOf { it.media?.refused ?: 0 }
            // A run that didn't get through every list may have missed some of them.
            val counted = run.settled() && run.collections.values.none { it.media?.collectionFull == true }
            update(expected) { it.copy(refusedMedia = if (counted) refused else maxOf(refused, it.refusedMedia)) }
            changed = mover.changed || !done || run.received()
            makeSellersPulled(me.personId, run, mover.changed, before)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last complete sync and all pending changes for retry.
        }
        // A run that stopped before it could move them takes no notice down.
        val stillLeft = left ?: (state.value.phoneCopy?.keptApart != true && (state.value.signedOutLeft || signedOutLeft()))
        currentCoroutineContext().ensureActive()
        if (person != null) {
            if (count(expected, person, members)) success?.let { saveLast(person, it) }
            else success = null
        }
        update(expected) {
            // Screens read their records again on this, so a run that brought nothing leaves them be.
            if (changed) bump(it.active)
            // Even a pull with no records can make the first settings available.
            refreshWidgets(false)
            val unreachable = server?.unreachable == true
            it.copy(
                running = false, failed = success == null, unreachable = unreachable,
                signedOutLeft = stillLeft,
                // A run that didn't reach the server says nothing new about the app's age.
                tooOld = server?.tooOld == true || it.tooOld && unreachable,
                lastSuccess = success ?: it.lastSuccess,
            )
        }
        // Settings and some records may have arrived even when a later collection failed.
        if (state.value.active != null) reschedule()
        if (calendarSettingsPulled && server?.tooOld != true) {
            state.value.calendarRecords?.takeIf { it.login === expected && (it.collectionId == null || it.collectionId in calendarCollections) }
                ?.let { active -> scope.launch { sendCalendar(active) } }
        }
        return when {
            server?.tooOld == true -> RunEnd.TooOld
            done -> RunEnd.Done
            else -> RunEnd.Failed
        }
    }

    // A run that stopped on the way through a collection can have brought plants and not yet their
    // sellers, so only those it got to the end of count. A collection that isn't in [before], the ones
    // the run before this got to the end of, can hold plants that came in a run that stopped.
    private suspend fun makeSellersPulled(person: String, run: SyncRun, moved: Boolean, before: Set<RecordSpace>) {
        synchronized(this) {
            for ((id, result) in run.collections) {
                if (result.more) continue
                val space = collectionSpace(person, id)
                pulled += space
                if (moved || result.received > 0 || space !in before) adopted.remove(space)
            }
        }
        state.value.active?.let { makeSellers(it) }
    }

    /** Whether signed-out records are here, for a run that stopped before it could move them. */
    private suspend fun signedOutLeft(): Boolean = try {
        open().holdsRecords(MainSpaces.collection)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * The spaces whose records belong in the main collection. Without a saved [main] this sign-in
     * hasn't dealt with the signed-out records yet. With one, they can still be here because the person
     * could only look at the collections there were, or because an older version left them. A main
     * collection that has left /me goes into the new one, as on the web.
     */
    private suspend fun waitingSpaces(
        store: SignInStore, person: String, members: List<Membership>, main: String?, verified: Boolean,
    ): List<RecordSpace> {
        val signedOut = MainSpaces.collection
        val spaces = mutableListOf<RecordSpace>()
        if (main == null || store.hasPhoneCopy(signedOut, media())) spaces += signedOut
        // A signed-in partition is never anonymous. Remember only an actual former MAIN of THIS
        // person, not every collection they have left. A new login has no saved main of its own.
        val known = readFormerMains(person)
        val available = members.filterNot { it.gone }.mapTo(mutableSetOf()) { it.id }
        val former = (known + listOfNotNull(main)).filterTo(mutableSetOf()) { id ->
            id !in available && store.hasPhoneCopy(collectionSpace(person, id), media())
        }
        if (verified && former != known) saveFormerMains(person, former)
        spaces += former.map { collectionSpace(person, it) }
        return spaces
    }

    private fun copyDestination(members: List<Membership>, main: String?, hasData: Boolean): Membership? {
        val available = members.filterNot { it.gone }
        val chosen = mainCollection(available, main)
        return if (!hasData || chosen?.role == CollectionRole.Editor) chosen
        else mainCollection(available.filter { it.role == CollectionRole.Editor }, null) ?: chosen
    }

    private data class CopyGate(val choice: PhoneCopy? = null, val finishCommittedOnly: Boolean = false)

    private suspend fun phoneCopy(
        expected: Login, person: String, member: Membership?, sources: List<RecordSpace>, store: SignInStore,
    ): CopyGate {
        if (member == null || sources.isEmpty()) return CopyGate()
        val shown = PhoneCopy(expected, person, member, hasFormer = sources.any { it != MainSpaces.collection },
            hasAnonymous = MainSpaces.collection in sources)
        val saved = session.phoneCopyAnswer(expected, person, member.id)
        if (saved?.combine == false) return CopyGate(shown.copy(keptApart = true))
        if (saved == PhoneCopyAnswer.forMember(person, member, true)) return CopyGate()
        if (saved?.combine == true) {
            // A changed visible name/ownership is a different SyncChoice, even with the same id.
            // If ONLY source receipts of an already committed move remain, that move cannot be
            // undone: complete its cleanup without sending any new row or touching personal settings.
            val occupied = store.recordSpaces()
            if (sources.all { it !in occupied && store.holdsMovedMedia(it) }) return CopyGate(finishCommittedOnly = true)
            session.savePhoneCopyAnswer(expected, saved, forget = true)
        }
        return CopyGate(shown)
    }

    /** Serialize against sync, sign-out and another press. A fresh /me checks the target before any move. */
    suspend fun answerPhoneCopy(copy: PhoneCopy, combine: Boolean) = operations.withLock {
        if (state.value.phoneCopy != copy || (copy.keptApart && !combine)) return@withLock
        try {
            session.savePhoneCopyAnswer(copy.login, PhoneCopyAnswer.forMember(copy.person, copy.destination, combine))
            if (!combine) saveChoice(copy.person, copy.destination.id)
            // A yes also opens what the phone already holds of the collection, since it may be offline. As after
            // a restart, what should move into it is still signed out until a sync has checked the destination.
            // A collection that isn't here yet would look empty, so that one opens after the sync.
            if (!combine || collectionSpace(copy.person, copy.destination.id) in open().recordSpaces())
                select(copy.login, copy.person, state.value.memberships, copy.destination.id)
            update(copy.login) { it.copy(
                phoneCopy = if (combine) null else copy.copy(keptApart = true),
                running = true, failed = false, signedOutLeft = false, phoneAnswerFailed = false,
            ) }
            request(copy.login)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            update(copy.login) { it.copy(phoneAnswerFailed = true) }
        }
    }

    /** The new main collection is only remembered once nothing is left, so the next sync goes on from here. */
    private suspend fun adopt(
        expected: Login, mover: SignedOutRecords, sources: List<RecordSpace>, target: ActiveRecords, main: String?,
    ): Moved {
        val moved = sources.maxOfOrNull { mover.move(it, target) } ?: Moved.All
        val id = target.collectionId
        if (moved != Moved.All || id == null || id == main) return moved
        return try {
            session.rememberMain(expected, id)
            Moved.All
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Moved.Failed
        }
    }

    /** Shows how much waits to be sent, in [members] or the collections known here. False when it can't be read. */
    private suspend fun count(expected: Login, person: String, members: List<Membership>? = null): Boolean {
        val total = try {
            val store = open()
            pendingTotal(store, person, members ?: store.directory(person)?.collections.orEmpty().filterNot { it.gone })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        update(expected) { it.copy(pending = total) }
        return total != null
    }

    private suspend fun pendingTotal(store: RecordStore, person: String, members: List<Membership>): Int {
        var total = store.countPending(RecordSpace(RecordOwner.Person, person), setOf(SyncKinds.SETTINGS))
        val kinds = SyncKinds.collection.toSet()
        for (member in members) {
            val space = collectionSpace(person, member.id)
            total += store.countPending(space, kinds)
            val files = media()
            // What the role doesn't let a sync send isn't waiting for one.
            if (member.role.sendsPhotos) total += files.photoUploads(space, null, Int.MAX_VALUE).size
            if (member.role == CollectionRole.Editor) total += pageRenames(space).size
            if (member.role.sendsFiles) total += files.fileUploads(space, null, Int.MAX_VALUE).size
        }
        return total
    }
}

// What the server refused and a full collection stay as they are until someone changes something.
private fun SyncRun.settled() = failed.isEmpty() && collections.values.all {
    val media = it.media
    !it.more && media != null && !media.photos.failed && !media.files.failed
}

private fun SyncRun.received() = settings.received > 0 || collections.values.any {
    it.received > 0 || (it.media?.photos?.downloaded ?: 0) > 0
}

private fun SyncRun.complete() = settings.refused == 0 && failed.isEmpty() && collections.values.all {
    val media = it.media
    it.refused == 0 && !it.more && media != null && media.refused == 0 && !media.collectionFull &&
        !media.photos.failed && !media.files.failed
}
