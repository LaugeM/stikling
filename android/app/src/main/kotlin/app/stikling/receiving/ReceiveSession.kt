package app.stikling.receiving

import app.stikling.ActiveRecords
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.media.MediaStore
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.receiving.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.today.WriteContext
import app.stikling.photos.PhotoConverter
import app.stikling.storage.RestoreCleanupException
import java.io.File
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone

internal data class ReceiveCheck(
    val subject: RawRecord?, val missing: List<String>, val locations: List<String>,
) {
    val here get() = subject?.isLiveForLinks() == true

    private fun offers(location: String) = locations.any { PlaceFormWrites.sameName(it, location) }

    /** Saving would recreate a room or spot that was already there when the person chose it. */
    fun lostLocation(previous: ReceiveCheck?, location: String) = previous?.offers(location) == true && !offers(location)
}

internal data class ReceiveForm(val nickname: String, val giver: String, val location: String, val count: Int)
internal class ChangedCopy : Exception()
/** What is in the collection on the server could not be fetched first. */
internal class NotPulled : Exception()
internal class PendingImages : Exception()

internal class ReceiveSession(
    private val store: RecordStore, private val media: MediaStore, private val active: ActiveRecords,
    private val current: () -> ActiveRecords?, private val saved: () -> Unit,
) {
    private val space = active.space
    private fun context() = WriteContext(space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) {
        UUID.randomUUID().toString()
    }

    private suspend fun places() = RoomScreenEdits.places(store.list(space, "places"), context())

    suspend fun checkCopy(copy: ShareCopy): ReceiveCheck {
        val subject = store.find(RecordKey(space, copy.kind, copy.localId))
        val present = store.findMany(space, "photos", copy.ids.values).filter { it.isLiveForLinks() }.mapTo(hashSetOf()) { it.key.id }
        // A deleted subject may have live photo rows whose files have already been freed.
        // For a copy already here, an account fetches a missing full size on demand as for other photos.
        // Without an account, or with no thumbnail either, only the link has the image.
        val linkOnly = subject?.isDeleted() == true || active.login == null
        val missing = copy.ordered.map { it.id }.filter {
            val local = copy.ids.getValue(it)
            local !in present || !media.hasPhoto(space, local, PhotoSize.Full) &&
                (linkOnly || !media.hasPhoto(space, local, PhotoSize.Thumbnail))
        }
        val places = places()
        val locations = places.currentRooms.flatMap { room ->
            listOf(room.name) + places.spotsIn(room.id).mapNotNull { places.nameOf(it.id) }
        }
        check(current() == active)
        return ReceiveCheck(subject, missing, locations)
    }

    /** Download outside the sync lock. A stopped download has no records or upload marks. */
    suspend fun download(
        shown: ReceiveCheck, directory: File,
        fetch: suspend (String) -> ByteArray, progress: (Int, Int) -> Unit,
    ): Set<String> {
        val wanted = shown.missing
        val done = mutableSetOf<String>()
        progress(0, wanted.size)
        for ((index, id) in wanted.withIndex()) {
            currentCoroutineContext().ensureActive()
            check(active.canEdit && current() == active)
            try {
                val full = directory.resolve(id)
                full.writeBytes(fetch(id))
                directory.resolve("$id.thumb").writeBytes(PhotoConverter.convert(full).thumbnail)
                done.add(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Closing the connection to cancel also fails the read.
                currentCoroutineContext().ensureActive()
                // A failed image remains in the history and can be fetched again from the link.
            }
            progress(index + 1, wanted.size)
        }
        return done
    }

    /** Called with sync paused. Recheck the preview, then commit media, upload marks and rows together. */
    suspend fun commit(copy: ShareCopy, shown: ReceiveCheck, form: ReceiveForm, files: File, downloaded: Set<String>) {
        val caller = currentCoroutineContext()
        fun guard() {
            caller.ensureActive()
            check(active.canEdit && current() == active)
        }
        guard()
        var committed = false
        try {
            media.withSpaceLock(space) {
                store.withPullLock {
                    guard()
                    val now = checkCopy(copy)
                    if (shown.subject?.json != now.subject?.json || now.missing.any { it !in shown.missing }) throw ChangedCopy()
                    val fetched = downloaded.intersect(now.missing.toSet())
                    val ctx = context()
                    val rules = ReceivedRecords(copy, ctx)
                    val writes = if (now.here) {
                        rules.retry(checkNotNull(now.subject), fetched)
                    } else {
                        if (now.subject?.data?.isDeletedToOne() == true) throw ChangedCopy()
                        if (now.lostLocation(shown, form.location)) throw ChangedCopy()
                        val place = PlaceFormWrites.placeId(form.location, null, places(), CollectionRole.Editor, ctx)
                        val request = ReceiveRequest(form.nickname, form.giver, place.id, form.count)
                        place.writes.map { it.record } + rules.initial(request, fetched + (copy.ids.keys - now.missing.toSet()))
                    }
                    val originals = writes.associate { it.key to store.find(it.key) }
                    val records = writes.mapNotNull { row ->
                        val old = originals[row.key] ?: return@mapNotNull row
                        when {
                            now.here && row.key == now.subject?.key -> row
                            old.data.isDeletedToAll() -> rules.merge(old, row.data)
                            row.key.kind == "photos" && old.isLiveForLinks() -> null
                            row.key.kind in setOf("timeline", "receivedHistories") && now.subject == null && old.isLiveForLinks() -> null
                            now.subject != null && row.key.kind in setOf("timeline", "receivedHistories") ->
                                rules.merge(old, row.data)
                            else -> throw ChangedCopy()
                        }
                    }
                    // A photo whose record is here can still need its image.
                    if (records.isEmpty() && fetched.isEmpty()) return@withPullLock
                    check(records.all { SyncRules.problem(it.json, ctx.now, ctx.zone) == null })
                    withContext(NonCancellable) {
                        if (fetched.isEmpty()) store.saveRestore(records, originals, null, ::guard)
                        else media.duringRestore(space) { batch ->
                            for (id in fetched) {
                                guard()
                                media.putPhoto(space, copy.ids.getValue(id), files.resolve(id).readBytes(),
                                    files.resolve("$id.thumb").readBytes())
                            }
                            media.flushRestore(space)
                            store.saveRestore(records, originals, batch, ::guard)
                            committed = true
                        }
                        committed = true
                    }
                }
            }
        } catch (e: RestoreCleanupException) {
            if (!committed) throw e
            throw PendingImages()
        } finally {
            if (committed) saved()
        }
    }
}
