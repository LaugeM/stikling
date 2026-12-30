package app.stikling.core.sync

import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonElement
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner as SpaceOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.storedUpdatedAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

// Personal settings have no change feed. Older versions used 1 for any completed pull.
// Remember an empty pull across restarts until the first local settings reach the server.
private const val SETTINGS_PULLED = 1L
private const val SETTINGS_EMPTY = 2L

suspend fun RecordStore.settingsReady(person: RecordSpace): Boolean =
    person == MainSpaces.person || syncState(person)?.cursor in setOf(SETTINGS_PULLED, SETTINGS_EMPTY)

// Older copies can have another id. The same record must supply both the display and the edit.
suspend fun RecordStore.latestSettings(person: RecordSpace, zone: TimeZone): RawRecord? =
    list(person, SyncKinds.SETTINGS).maxByOrNull { RecordStamp.read(it.data, zone)?.updatedAt ?: Instant.DISTANT_PAST }

data class SyncRun(
    val syncedAt: Instant,
    val settings: SyncResult,
    val collections: Map<String, SyncResult>,
    /** HTTP status by collection, or zero when there was no HTTP response. */
    val failed: Map<String, Int> = emptyMap(),
)

class SyncEngine(
    private val store: RecordStore,
    private val server: SyncServer,
    private val zone: TimeZone,
    /** Photo images and files, moved after a collection's records. Without it only records sync. */
    private val media: MediaSync? = null,
    /** A shared collection can have a separate local copy for each person on a device. */
    private val collectionSpace: (String) -> RecordSpace = { RecordSpace(SpaceOwner.Collection, it) },
    private val now: () -> Instant,
) {
    private val running = Mutex()

    /** Runs a restore or other work that must not overlap a sync. */
    suspend fun <T> exclusive(block: suspend () -> T): T = running.withLock { block() }

    /** Refresh access first. A missing membership leaves the local collection and its edits alone. */
    suspend fun syncAll(onSettingsPulled: suspend () -> Unit = {}): SyncRun = running.withLock {
        val me = server.getMe()
        if (me.collections.isEmpty()) {
            val settings = syncSettings(me.personId, onSettingsPulled)
            return@withLock SyncRun(now(), settings, emptyMap())
        }
        val previous = store.directory(me.personId)?.collections.orEmpty().associateBy { it.id }
        val active = me.collections.map { member ->
            val owner = member.ownerName ?: me.name?.takeIf { member.isOwner } ?: previous[member.id]?.ownerName
            member.copy(ownerName = owner, gone = false)
        }
        val ids = active.map { it.id }.toSet()
        val gone = previous.values.filterNot { it.id in ids }.map {
            it.copy(gone = true, role = CollectionRole.Viewer, managesPeople = false, isOwner = false)
        }
        store.saveDirectory(CollectionDirectory(me.personId, active + gone, me.name))

        val settings = syncSettings(me.personId, onSettingsPulled)
        val results = mutableMapOf<String, SyncResult>()
        val failed = mutableMapOf<String, Int>()
        for (member in active) {
            try {
                results[member.id] = syncCollection(member.id, me.personId, member.role)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncHttpException) {
                failed[member.id] = e.status
                if (e.endsRun) break
            } catch (_: Exception) {
                failed[member.id] = 0
            }
        }
        SyncRun(now(), settings, results, failed)
    }

    /** Only fetches a collection's records, so nothing waits for photos or files. Its [SyncResult.more] is as after a sync. */
    suspend fun pullCollection(collectionId: String): SyncResult = running.withLock { pull(collectionId) }

    internal suspend fun syncCollection(collectionId: String, personId: String, role: CollectionRole): SyncResult {
        val pulled = pull(collectionId)
        val sent = send(collectionSpace(collectionId), personId, role, pulled.received, collectionId)
        return withMedia(sent.copy(more = pulled.more || sent.more), collectionId, personId, role)
    }

    private suspend fun pull(collectionId: String): SyncResult {
        val space = collectionSpace(collectionId)
        var state = prepare(space)
        var received = 0
        var more = true
        var startedOver = false
        var emptyPages = 0
        while (more) {
            currentCoroutineContext().ensureActive()
            val page = server.pull(collectionId, state.cursor)
            if (page.startOver) {
                if (startedOver) break
                startedOver = true
                emptyPages = 0
                state = startOver(space)
                continue
            }
            val moved = page.next > state.cursor
            received += save(space, page.records.filter { SyncKinds.isCollection(it.kind) })
            state = state.copy(cursor = page.next)
            store.saveSyncState(space, state)
            more = page.more
            // A real page may contain only unknown kinds or records already here.
            // Count empty replies, not discarded records, when guarding a broken feed.
            emptyPages = if (page.records.isEmpty()) emptyPages + 1 else 0
            if (!moved || emptyPages >= MAX_EMPTY_PAGES) break
        }
        return SyncResult(received, 0, 0, more = more)
    }

    // The records are saved and sent by now, so trouble with images or files doesn't undo that.
    private suspend fun withMedia(
        result: SyncResult,
        collectionId: String,
        personId: String,
        role: CollectionRole,
    ): SyncResult {
        val media = media ?: return result
        return try {
            result.copy(media = media.sync(collectionId, personId, role))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncHttpException) {
            if (e.endsRun) throw e
            result
        } catch (_: Exception) {
            result
        }
    }

    internal suspend fun syncSettings(personId: String, onPulled: suspend () -> Unit = {}): SyncResult {
        val space = RecordSpace(SpaceOwner.Person, personId)
        val received = pullSettings(space, prepare(space)) ?: return SyncResult(0, 0, 1)
        onPulled()
        val first = store.syncState(space)?.cursor == SETTINGS_EMPTY
        return try {
            send(space, personId, CollectionRole.Viewer, received, firstSettings = first)
        } catch (e: SyncHttpException) {
            if (!first || e.status != 412) throw e
            // Fetch again and read the new change mark, including edits made during the PUT.
            val merged = pullSettings(space) ?: throw e
            if (store.syncState(space)?.cursor != SETTINGS_PULLED) throw e
            send(space, personId, CollectionRole.Viewer, received + merged)
        }
    }

    /** Also used before creating settings and before moving signed-out edits into this space. */
    suspend fun pullSettings(space: RecordSpace): Int? = pullSettings(space, store.syncState(space))

    private suspend fun pullSettings(space: RecordSpace, state: SyncState?): Int? {
        require(space.owner == SpaceOwner.Person)
        val remote = server.getSettings()
        if (remote == null) {
            // The first sign-in can move a record here before syncSettings runs.
            if (state?.cursor != SETTINGS_EMPTY) {
                store.saveSyncState(space, (state ?: startOver(space)).copy(cursor = SETTINGS_EMPTY))
            }
            return 0
        }
        val stamp = RecordStamp.read(remote, zone) ?: return null
        val received = if (state?.cursor == SETTINGS_EMPTY && mergeFirstSettings(space, remote, stamp)) {
            1
        } else {
            saveSettings(space, remote)
        }
        // Only the server's record, since an older one with another id may be unreadable.
        checkNotNull(store.find(RecordKey(space, SyncKinds.SETTINGS, stamp.id)))
        if (state != null && state.cursor != SETTINGS_PULLED) store.saveSyncState(space, state.copy(cursor = SETTINGS_PULLED))
        return received
    }

    // The server's record is the base, and what was picked here goes on top of it.
    private suspend fun mergeFirstSettings(space: RecordSpace, remote: String, stamp: RecordStamp): Boolean =
        store.withPullLock {
            val change = store.pending(space, setOf(SyncKinds.SETTINGS), 1, null).firstOrNull()
                ?: return@withPullLock false
            val local = change.record ?: return@withPullLock false
            val base = RawRecord.read(space, SyncKinds.SETTINGS, remote)
            val previous = maxOf(stamp.updatedAt, checkNotNull(RecordStamp.read(local.data, zone)).updatedAt)
            val at = now()
            val updated = RecordStamp.text(maxOf(previous + 100.nanoseconds, at,
                nextUpdatedPast(base.data, at, zone), nextUpdatedPast(local.data, at, zone)))
            val (known, unknown) = pickedSettings(local.data, base.data).entries.partition { it.key in settingDefaults }
            fun changes(fields: List<Map.Entry<String, JsonElement>>) = fields.map { (key, value) ->
                JsonEdit.Set(listOf(JsonStep.Field(key)), value)
            }
            // Only known settings have aliases we can safely collapse.
            val edits = changes(known) + base.data.setEdits("updatedAt", JsonPrimitive(updated))
            // The server can know the settings by another id. Only one of the two records may stay.
            store.replaceLocal(change, base.editToSave(edits).edit(changes(unknown)))
            true
        }

    private suspend fun prepare(space: RecordSpace): SyncState {
        val state = store.syncState(space) ?: return startOver(space)
        if (state.kinds == knownKinds) return state
        // New kinds need a full pull, but nothing here needs sending again.
        return SyncState(if (space.owner == SpaceOwner.Person) state.cursor else 0, knownKinds)
            .also { store.saveSyncState(space, it) }
    }

    private suspend fun startOver(space: RecordSpace): SyncState {
        // The media first. Queueing the records clears the notes of what is only here, so the uploads have to be listed by then.
        if (space.owner == SpaceOwner.Collection) media?.queueAll(space)
        store.queueAll(space)
        return SyncState(0, knownKinds).also { store.saveSyncState(space, it) }
    }

    private suspend fun send(
        space: RecordSpace,
        personId: String,
        role: CollectionRole,
        received: Int,
        collectionId: String? = null,
        firstSettings: Boolean = false,
    ): SyncResult {
        val personal = space.owner == SpaceOwner.Person
        val kinds = if (personal) setOf(SyncKinds.SETTINGS) else SyncKinds.collection.toSet()
        var after: RecordKey? = null
        var sent = 0
        var newer = 0
        var refused = 0
        var blocked = 0
        var more = true
        while (more) {
            currentCoroutineContext().ensureActive()
            val batch = store.pending(space, kinds, SyncRules.BATCH_SIZE, after)
            if (batch.isEmpty()) {
                more = false
                break
            }
            // The store returns keys strictly after the cursor, even if refused rows stay pending.
            // If it repeats a page, do not send those changes twice.
            if (after != null && compareValuesBy(batch.first().key, after, { it.kind }, { it.id }) <= 0) break
            more = batch.size == SyncRules.BATCH_SIZE
            after = batch.last().key
            val done = mutableListOf<PendingChange>()
            val denied = mutableListOf<PendingChange>()
            val refusals = mutableListOf<PendingChange>()
            val disowned = mutableListOf<PendingChange>()
            val outgoing = mutableListOf<Pair<PendingChange, SyncRecord>>()
            for (change in batch) {
                val record = change.record
                when {
                    change.unreadable -> refused++
                    record == null -> done += change
                    record.json.recordObject() == null -> refusals += change
                    personal -> {
                        val kept = server.putSettings(record.json, firstSettings)
                        if (kept == null) refusals += change else {
                            newer += saveSettings(space, kept)
                            if (firstSettings) store.saveSyncState(space, SyncState(SETTINGS_PULLED, knownKinds))
                            sent++
                            done += change
                        }
                    }
                    else -> {
                        val upload = forPush(change.key.kind, record.json, personId, role)
                        if (upload == null) denied += change else outgoing += change to upload
                    }
                }
            }

            if (outgoing.isNotEmpty()) {
                val response = server.push(checkNotNull(collectionId), outgoing.map { it.second })
                val reasons = response.refused.distinctBy { it.index }.associate { it.index to it.reason }
                outgoing.forEachIndexed { index, (change, _) ->
                    val reason = reasons[index]
                    when {
                        reason == null -> {
                            done += change
                            sent++
                        }
                        HelperSync.isHelperReason(reason) -> {
                            denied += change
                            // The phone thought a helper could send it, so for a helper it isn't waiting for a role.
                            if (role == CollectionRole.Helper) disowned += change
                        }
                        else -> refusals += change
                    }
                }
                newer += save(space, response.newer.filter { SyncKinds.isCollection(it.kind) })
            }
            if (done.isNotEmpty()) store.markSent(done)
            if (refusals.isNotEmpty()) {
                refused += refusals.size
                store.noteRefused(refusals.map { WaitingItem(it.key, it.mark) })
            }
            blocked += denied.size
            // The note puts a blocked one back among the ordinary changes, and then it is blocked again.
            if (disowned.isNotEmpty()) store.noteRefused(disowned.map { WaitingItem(it.key, it.mark) })
            val newlyBlocked = denied.filter { !it.blocked || it in disowned }
            if (newlyBlocked.isNotEmpty()) store.blockPending(newlyBlocked)
        }
        return SyncResult(received + newer, sent, refused, blocked, more = more)
    }

    private suspend fun saveSettings(space: RecordSpace, data: String) =
        save(space, listOf(SyncRecord(SyncKinds.SETTINGS, data)))

    private suspend fun save(space: RecordSpace, records: List<SyncRecord>): Int {
        var received = 0
        for ((kind, group) in records.groupBy { it.kind }) {
            val winners = mutableMapOf<String, SyncVersion>()
            for (record in group) {
                val version = record.withCreatedBy(zone) ?: continue
                val best = winners[version.stamp.id]
                if (best == null || version.replaces(best)) winners[version.stamp.id] = version
            }

            val here = store.findReadable(space, kind, winners.keys).associateBy { it.key.id }
            val acknowledged = mutableListOf<ServerCopy>()
            val copies = winners.mapNotNull { (id, version) ->
                val local = here[id]
                if (local != null && SyncRules.sameStoredCopy(kind, version, local, zone)) {
                    // The server has what is here, so nothing waits. A deletion keeps its full copy, and
                    // a live record takes the server's, which knows who made it.
                    if (version.stamp.deletedAt != null || kind !in HelperSync.kinds ||
                        version.data["createdBy"] == local.data["createdBy"]
                    ) {
                        acknowledged += ServerCopy(local, storedUpdatedAt(local))
                        return@mapNotNull null
                    }
                    return@mapNotNull ServerCopy(RawRecord.read(space, kind, version.json, version.data), storedUpdatedAt(local))
                }
                if (!SyncRules.shouldApplyPull(version, local?.json, zone)) return@mapNotNull null
                ServerCopy(RawRecord.read(space, kind, version.json, version.data), storedUpdatedAt(local))
            }
            if (acknowledged.isNotEmpty()) store.saveFromServer(acknowledged)
            // SyncService counts the winners even if a concurrent edit prevents a write.
            if (copies.isNotEmpty()) {
                val written = store.saveFromServer(copies)
                if (kind == SyncKinds.PHOTOS || kind == SyncKinds.FILES) {
                    media?.forgetDeleted(space, copies.map { it.record }.filter { it.key in written })
                }
            }
            received += copies.size
        }
        return received
    }

    private fun SyncRecord.withCreatedBy(zone: TimeZone): SyncVersion? {
        val fields = data.recordObject() ?: return null
        if (kind !in HelperSync.kinds) return SyncVersion.of(data, fields, zone)
        val signed = JsonObject(fields + ("createdBy" to JsonPrimitive(guid(createdBy))))
        return SyncVersion.of(signed.toString(), signed, zone)
    }

    companion object {
        private const val MAX_EMPTY_PAGES = 100
        private val knownKinds = SyncKinds.all.joinToString(",")

        internal fun forPush(kind: String, json: String, personId: String, role: CollectionRole): SyncRecord? {
            if (!HelperSync.maySend(kind, json, personId, role)) return null
            // A merge queued by an older version can have only the imported spelling. Without the
            // exact link the server strips the record down to its id and dates.
            if (kind in SyncRules.mergeableKinds) {
                val fields = json.recordObject()
                val link = fields?.webField("mergedIntoId")
                if (fields != null && fields.hasValue("deletedAt") && guid(link.string) != null && fields["mergedIntoId"] != link)
                    return SyncRecord(kind, JsonObject(fields + ("mergedIntoId" to requireNotNull(link))).toString())
            }
            return SyncRecord(kind, json)
        }
    }
}
