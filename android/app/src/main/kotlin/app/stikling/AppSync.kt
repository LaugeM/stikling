package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.reminders.DailyReminders
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SignInStore
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HttpSyncServer
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRun
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.mainCollection
import app.stikling.core.sync.settingsReady
import app.stikling.storage.backup.BackupZipReader
import app.stikling.storage.backup.BackupZipWriter
import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

// Even two members of the same collection have independent edits, cursors and upload lists.
internal fun collectionSpace(personId: String, id: String) = RecordSpace(RecordOwner.Collection, "${personId}_$id")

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
    val lastSuccess: Long? = null,
    val pending: Int? = null,
    /** Records saved before signing in that should have moved into the collection and are still here. */
    val signedOutLeft: Boolean = false,
)

/**
 * One queue per sign-in. A write during a slow run always gets another turn. After /me, before
 * the first pull or push, merge signed-out records into the main collection and personal settings
 * into the person's space. Only an editor can take the collection. Sign-out hides these spaces.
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
) {
    private val status = MutableStateFlow(SyncStatus())
    val state = status.asStateFlow()
    private var login: Login? = null
    private var worker: Job? = null
    private var debounce: Job? = null
    private var requests = Channel<Unit>(Channel.CONFLATED)
    private var started = false
    // Each run creates a new engine. Backups and restores must exclude every run, even across sign-ins.
    private val operations = Mutex()

    init {
        bump(null)
        scope.launch { session.observe(::changeAccount) }
    }

    /** Opening the UI starts network work. Alarm receivers only need the cached directory. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        refresh()
    }

    @Synchronized
    fun refresh() {
        if (login != null) requests.trySend(Unit)
    }

    @Synchronized
    private fun changeAccount(next: Login?) {
        worker?.cancel()
        debounce?.cancel()
        requests.close()
        val queue = Channel<Unit>(Channel.CONFLATED)
        requests = queue
        login = next
        if (next != null && status.value.active == null) bump(null)
        publish(SyncStatus(
            signedIn = next != null,
            localLoaded = next == null,
            settingsReady = next == null,
            active = if (next == null) ActiveRecords() else null,
        ))
        if (next != null) {
            worker = scope.launch {
                next.savedPersonId?.let { person ->
                    try {
                        val store = open()
                        val members = store.directory(person)?.collections.orEmpty().filterNot { it.gone }
                        select(next, person, members, next.savedMain)
                        val ready = store.settingsReady(RecordSpace(RecordOwner.Person, person))
                        update(next) { it.copy(lastSuccess = readLast(person), settingsReady = ready) }
                        count(next, store, person, members)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        update(next) { it.copy(failed = true) }
                    }
                }
                update(next) { it.copy(localLoaded = true) }
                for (request in queue) operations.withLock { sync(next) }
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
        return DailyReminders(store, active.person, active.space, zone) {
            val expected = checkNotNull(active.login)
            try {
                // A record that can't be read still exists, so a new one must not be made.
                checkNotNull(SyncEngine(store, api(expected), zone, now = Clock.System::now).pullSettings(active.person))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SettingsUnavailableException(e)
            }
            if (active != state.value.active) throw CancellationException()
        }
    }

    suspend fun active(): ActiveRecords = checkNotNull(cachedActive())

    @Synchronized
    fun localWrite(active: ActiveRecords) {
        if (active != status.value.active) return
        bump(active)
        if (login == null) return
        debounce?.cancel()
        val queue = requests
        val expected = checkNotNull(active.login)
        val person = checkNotNull(active.personId)
        debounce = scope.launch {
            delay(1_000)
            try {
                val store = open()
                count(expected, store, person, store.directory(person)?.collections.orEmpty().filterNot { it.gone })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                update(expected) { it.copy(pending = null) }
            }
            queue.trySend(Unit)
        }
    }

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
            if (previous != null) clearNotification()
            bump(next.active)
            if (next.active != null) scope.launch { reschedule() }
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

    suspend fun export(active: ActiveRecords, folder: File) = operations.withLock {
        check(active == state.value.active)
        val store = open()
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val day = now.toLocalDateTime(zone).date
        val files = media()
        val images = active.login?.let { login ->
            MediaSync(store, files, api(login), zone, { active.space }, Clock.System::now)
        }
        val id = active.collectionId
        val caller = currentCoroutineContext()
        fun checkCurrent() {
            caller.ensureActive()
            check(active == state.value.active)
        }
        val result = BackupZipWriter(store, files).export(
            active.space, active.person, now, day,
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

    suspend fun restore(active: ActiveRecords, parts: List<File>) = operations.withLock {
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
        val result = BackupZipReader.restore(
            parts, open(), media(), active.space, active.person, Clock.System.now(),
            TimeZone.currentSystemDefault(), ::checkAccess,
        )
        localWrite(active)
        scope.launch { reschedule() }
        result
    }

    private suspend fun sync(expected: Login) {
        update(expected) { it.copy(running = true, failed = false, unreachable = false) }
        var person = state.value.active?.personId ?: expected.savedPersonId
        var members: List<Membership>? = null
        var success: Long? = null
        var server: HttpSyncServer? = null
        try {
            server = api(expected)
            val store = open()
            val me = server.getMe()
            val main = session.identify(expected, me.personId, me.name)
            person = me.personId
            members = me.collections
            val chosen = mainCollection(members, main)
            val zone = TimeZone.currentSystemDefault()
            // Whatever happens here, the collection is selected and synced. A move is tried again next time.
            var left = false
            if (chosen != null && chosen.id != main) {
                left = !adopt(expected, store, server, zone, person, chosen, main)
            }
            select(expected, person, members, chosen?.id)
            update(expected) { it.copy(signedOutLeft = left) }
            update(expected) { it.copy(lastSuccess = readLast(person)) }
            if (members.isEmpty()) {
                // The engine leaves the directory alone for an empty answer. Hide stale access offline too.
                val gone = store.directory(person)?.collections.orEmpty().map { it.copy(gone = true) }
                store.saveDirectory(CollectionDirectory(person, gone, me.name))
            }
            val space = { id: String -> collectionSpace(me.personId, id) }
            val images = MediaSync(store, media(), server, zone, space, Clock.System::now)
            val identified = object : SyncServer by server {
                override suspend fun getMe() = me
            }
            val run = SyncEngine(store, identified, zone, images, space, Clock.System::now).syncAll {
                update(expected) { it.copy(settingsReady = true) }
                reschedule()
            }
            if (run.complete()) success = run.syncedAt.toEpochMilliseconds()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last complete sync and all pending changes for retry.
        }
        currentCoroutineContext().ensureActive()
        if (person != null) {
            try {
                val store = open()
                val visible = members ?: store.directory(person)?.collections.orEmpty().filterNot { it.gone }
                count(expected, store, person, visible)
                success?.let { saveLast(person, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                success = null
                update(expected) { it.copy(pending = null) }
            }
        }
        update(expected) {
            bump(it.active)
            it.copy(
                running = false, failed = success == null, unreachable = server?.unreachable == true,
                lastSuccess = success ?: it.lastSuccess,
            )
        }
        // Settings and some records may have arrived even when a later collection failed.
        if (state.value.active != null) reschedule()
    }

    /**
     * Without a saved main collection this sign-in hasn't dealt with the signed-out records yet.
     * With one that has left /me, its space goes into the new main, as the web does. True when done.
     */
    private suspend fun adopt(
        expected: Login, store: SignInStore, server: HttpSyncServer, zone: TimeZone,
        person: String, chosen: Membership, main: String?,
    ): Boolean {
        val engine = SyncEngine(store, server, zone, now = Clock.System::now)
        val mover = SignedOutRecords(store, media(), session, expected, zone, Clock.System::now, engine::pullSettings)
        val target = ActiveRecords(expected, person, chosen.id, chosen.role)
        val done = try {
            if (main == null) mover.move(MainSpaces.collection, target, true)
            else mover.move(collectionSpace(person, main), target, false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (done) {
            try {
                session.rememberMain(expected, chosen.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        }
        return done
    }

    private suspend fun count(expected: Login, store: RecordStore, person: String, members: List<Membership>) {
        var total = store.pendingCount(RecordSpace(RecordOwner.Person, person), setOf(SyncKinds.SETTINGS))
        val kinds = SyncKinds.collection.toSet()
        for (member in members) {
            val space = collectionSpace(person, member.id)
            total += store.pendingCount(space, kinds)
            val files = media()
            total += files.photoUploads(space, null, Int.MAX_VALUE).size
            total += files.fileUploads(space, null, Int.MAX_VALUE).size
        }
        update(expected) { it.copy(pending = total) }
    }
}

private suspend fun RecordStore.pendingCount(space: RecordSpace, kinds: Set<String>): Int {
    var after: RecordKey? = null
    var count = 0
    do {
        val batch = pending(space, kinds, 100, after)
        count += batch.size
        after = batch.lastOrNull()?.key
    } while (batch.size == 100)
    return count
}

private fun SyncRun.complete() = settings.refused == 0 && failed.isEmpty() && collections.values.all {
    val media = it.media
    it.refused == 0 && media != null && !media.collectionFull && !media.photos.failed && !media.files.failed
}
