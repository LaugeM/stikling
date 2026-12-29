package app.stikling.core.sync

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.hasAnyPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.select
import app.stikling.core.storage.waitingFor
import app.stikling.core.storage.RecordOwner as SpaceOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * @property uploaded Photos whose images reached the server.
 * @property downloaded Thumbnails fetched, so the screen can show them.
 * @property collectionFull True when uploads stopped because the collection has no space left.
 */
data class PhotoSyncResult(
    val uploaded: Int,
    val downloaded: Int,
    val collectionFull: Boolean,
    /** True when the photos stopped on an error. The counts are then zero. */
    val failed: Boolean = false,
    /** Photos with an image the server won't take. They stay on the upload list. */
    val refused: Int = 0,
)

/**
 * @property uploaded Files whose bytes reached the server.
 * @property collectionFull True when uploads stopped because the collection has no space left.
 */
data class FileSyncResult(
    val uploaded: Int,
    val collectionFull: Boolean,
    /** True when the files stopped on an error. The counts are then zero. */
    val failed: Boolean = false,
    /** Files the server won't take. They stay on the upload list. */
    val refused: Int = 0,
)

data class MediaSyncResult(val photos: PhotoSyncResult, val files: FileSyncResult) {
    val collectionFull: Boolean get() = photos.collectionFull || files.collectionFull
    val refused: Int get() = photos.refused + files.refused
}

/**
 * The photos and files the server has said it will never take, by the mark they had on the upload
 * list. They stay on the list, since this device has the only copy, but the same bytes aren't sent
 * over and over. Pass the same one to every [MediaSync] of a server. It is only kept in memory, so
 * each is tried once more after a restart, when a newer server may take it. It also holds what waits
 * for a record the server refuses, by the marks of both. Only one sync at a
 * time may use it, so start a new one with each sign-in rather than empty it.
 */
class RefusedUploads {
    // A refused photo size must not hold back the other. A null size marks a refusal noted for the queue entry.
    private data class Mark(val space: RecordSpace, val id: String, val mark: String, val size: PhotoSize?)
    private val marks = mutableSetOf<Mark>()

    internal fun add(space: RecordSpace, entry: MediaUpload, size: PhotoSize? = null) {
        marks += Mark(space, entry.id, entry.mark, size)
    }

    internal fun has(space: RecordSpace, entry: MediaUpload, size: PhotoSize? = null) =
        Mark(space, entry.id, entry.mark, size) in marks

    internal fun forget(space: RecordSpace, id: String) {
        marks.removeAll { it.space == space && it.id == id }
    }
}

/**
 * Whether [MediaSync] sends what is on the photo list for this role. For any other role the list
 * stays as it is, in case the role changes back, and nothing on it is waiting for a sync.
 */
val CollectionRole.sendsPhotos: Boolean get() = this != CollectionRole.Viewer

/** As [sendsPhotos], for attached files. Only an editor adds files, so only an editor sends them. */
val CollectionRole.sendsFiles: Boolean get() = this == CollectionRole.Editor

/**
 * Moves photo images and attached files between this device and the server, after the records
 * have synced, as PhotoSyncService and FileSyncService in Core/Sync do. Every device keeps all
 * the thumbnails, so lists look complete offline. A full size image or a file only goes up from
 * the device it was added on, and is fetched by other devices when it's opened.
 */
class MediaSync(
    private val records: RecordStore,
    private val media: MediaStore,
    private val server: MediaServer,
    zone: TimeZone,
    private val space: (String) -> RecordSpace = { RecordSpace(SpaceOwner.Collection, it) },
    private val refusals: RefusedUploads = RefusedUploads(),
    private val now: () -> Instant,
) {
    private data class Fetch(val collectionId: String, val id: String, val size: PhotoSize?)

    private val deletedMedia = DeletedMedia(records, media, zone)
    private val mutex = Mutex()
    private val fetching = mutableMapOf<Fetch, CompletableDeferred<Boolean?>>()

    /**
     * Photos, then files, after the records. Trouble with one doesn't lose what the other did, as in
     * the web app's SyncRunner. A 401, a 426 or cancelling ends it, and so does both failing.
     */
    suspend fun sync(collectionId: String, personId: String, role: CollectionRole): MediaSyncResult {
        var error: Exception? = null
        val photos = try {
            syncPhotos(collectionId, personId, role)
        } catch (e: Exception) {
            error = passOn(e)
            PhotoSyncResult(0, 0, collectionFull = false, failed = true)
        }
        val files = try {
            syncFiles(collectionId, role)
        } catch (e: Exception) {
            passOn(e)
            if (error != null) throw error
            FileSyncResult(0, collectionFull = false, failed = true)
        }
        return MediaSyncResult(photos, files)
    }

    /** Throws what must end the run; returns anything else. */
    private fun passOn(e: Exception): Exception {
        if (e is CancellationException) throw e
        if (e is SyncHttpException && e.endsRun) throw e
        return e
    }

    /** An editor sends every photo's images, a helper only those of the photos they added, and a viewer none. They all fetch. */
    suspend fun syncPhotos(collectionId: String, personId: String, role: CollectionRole): PhotoSyncResult {
        val space = space(collectionId)
        val sent =
            if (role.sendsPhotos) uploadPhotos(collectionId, space, personId, role)
            else PhotoSyncResult(0, 0, false)
        return sent.copy(downloaded = downloadThumbnails(collectionId, space))
    }

    /** Sends the files on the upload list. There is no list of files to fetch. */
    suspend fun syncFiles(collectionId: String, role: CollectionRole): FileSyncResult {
        if (!role.sendsFiles) return FileSyncResult(0, false)

        val space = space(collectionId)
        resumeUploads(space, SyncKinds.FILES)
        var uploaded = 0
        var refused = 0
        var after: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = media.fileUploads(space, after, FileRules.BATCH_SIZE)
            if (batch.isEmpty()) break
            after = batch.last().id

            val found = find(space, SyncKinds.FILES, batch)
            val orphans = orphans(batch, found)
            if (orphans.isNotEmpty()) media.unlistFileUploads(space, orphans)

            // Each entry comes off by the mark it had when it was read, so one queued again while
            // this batch is sent stays listed.
            val entries = batch.associateBy { it.id }
            val done = mutableListOf<MediaUpload>()

            // A file already there only comes off the list.
            val ours = batch.map { it.id }.filter { it in found }
            val stored = if (ours.isEmpty()) emptySet() else server.storedFiles(collectionId, ours).toSet()
            val there = stored.toMutableSet()
            ours.filterTo(mutableListOf()) { it in stored }.mapTo(done) { entries.getValue(it) }
            for (id in ours) {
                if (id in stored) continue
                val entry = entries.getValue(id)
                if (isDeleted(space, SyncKinds.FILES, id)) {
                    refusals.forget(space, id)
                    done += entry
                    continue
                }
                if (refusals.has(space, entry)) {
                    refused++
                    continue
                }
                val refusedRecord = records.turnedAwayMark(RecordKey(space, SyncKinds.FILES, id))
                if (waitsForRecord(space, entry, refusedRecord)) continue
                val bytes = media.file(space, id)
                val outcome =
                    if (bytes == null) UploadOutcome.NotHere else server.uploadFile(collectionId, id, bytes)
                if (outcome == UploadOutcome.Full) {
                    forgetNotes(space, SyncKinds.FILES, there)
                    media.unlistFileUploads(space, done)
                    return FileSyncResult(uploaded, true, refused = refused)
                }

                // Not there yet stays on the list until its record has reached the server, and so does
                // a file the server won't take. Everything else is final: sent, gone from this device
                // or deleted.
                if (outcome == UploadOutcome.Refused) {
                    refuse(space, SyncKinds.FILES, entry)
                    refused++
                } else if (outcome == UploadOutcome.NotYet ||
                    isTurnedAwayWhilePending(outcome, RecordKey(space, SyncKinds.FILES, id))
                ) {
                    waitForRecord(space, SyncKinds.FILES, entry, refusedRecord)
                } else {
                    if (outcome == UploadOutcome.Forbidden) {
                        records.noteMediaOnlyHere(listOf(RecordKey(space, SyncKinds.FILES, id)))
                    }
                    done += entry
                }
                if (outcome == UploadOutcome.Uploaded) {
                    uploaded++
                    there += id
                }
            }

            forgetNotes(space, SyncKinds.FILES, there)
            media.unlistFileUploads(space, done)
            if (batch.size < FileRules.BATCH_SIZE) break
        }
        return FileSyncResult(uploaded, false, refused = refused)
    }

    /** One image on demand, e.g. the full size when a photo is opened. False when the server doesn't have it or the photo is gone here. Never throws for HTTP or network trouble. */
    suspend fun fetchPhoto(collectionId: String, photoId: String, size: PhotoSize): Boolean =
        once(Fetch(collectionId, photoId, size)) {
            val space = space(collectionId)
            if (!isLive(space, SyncKinds.PHOTOS, photoId)) return@once false
            val bytes = server.downloadPhoto(collectionId, photoId, size) ?: return@once false
            keepPhoto(space, photoId, size, bytes)
        }

    /** The bytes of a file added on another device, when it is opened. Answers and fails as [fetchPhoto] does. */
    suspend fun fetchFile(collectionId: String, fileId: String): Boolean =
        once(Fetch(collectionId, fileId, null)) {
            val space = space(collectionId)
            if (!isLive(space, SyncKinds.FILES, fileId)) return@once false
            val bytes = server.downloadFile(collectionId, fileId) ?: return@once false
            keepFile(space, fileId, bytes)
        }

    /**
     * After records were saved from the server: frees the images of photos and the bytes of files
     * that arrived deleted, when they are still deleted here. Only what sync and the web both read as deleted is
     * freed, since the images here can be the only ones.
     */
    suspend fun forgetDeleted(space: RecordSpace, saved: List<RawRecord>) {
        for (record in saved) {
            if (!record.data.isDeletedToAll()) continue
            if (record.key.kind == SyncKinds.PHOTOS || record.key.kind == SyncKinds.FILES) {
                deletedMedia.freeIf(space, record.key.kind, record.key.id) { it.data.isDeletedToAll() }
            }
        }
    }

    /**
     * A pending record might bring a deletion back or let the server take the bytes later.
     * Without a pending record, a 403 leaves a note for [resumeUploads].
     */
    private suspend fun isTurnedAwayWhilePending(outcome: UploadOutcome, key: RecordKey) =
        (outcome == UploadOutcome.Gone || outcome == UploadOutcome.Forbidden) && records.isPending(key)

    private suspend fun refuse(space: RecordSpace, kind: String, entry: MediaUpload) {
        refusals.add(space, entry)
        records.noteRefusedUploads(listOf(WaitingItem(RecordKey(space, kind, entry.id), entry.mark)))
    }

    /**
     * Whether the server has turned the entry away for its record, while it refuses that record as it is
     * now. The bytes are tried once first, since the server can have the record and only refuse the last
     * change to it. They are sent again as soon as it takes the record, or the record is changed.
     */
    private fun waitsForRecord(space: RecordSpace, entry: MediaUpload, refusedRecord: String?) =
        refusedRecord != null && refusals.has(space, entry.copy(mark = waitingFor(entry.mark, refusedRecord)))

    private suspend fun waitForRecord(space: RecordSpace, kind: String, entry: MediaUpload, refusedRecord: String?) {
        if (refusedRecord != null) refuse(space, kind, entry.copy(mark = waitingFor(entry.mark, refusedRecord)))
    }

    private suspend fun forgetNotes(space: RecordSpace, kind: String, ids: Set<String>) {
        if (ids.isNotEmpty()) records.forgetMediaOnlyHere(ids.map { RecordKey(space, kind, it) })
    }

    // Older versions also left these notes after a 403 or when a helper couldn't send a photo.
    // Requeue only live records. Never refresh an existing upload mark, since a refusal of those
    // exact bytes must still apply. Keep the note until the server confirms the upload.
    private suspend fun resumeUploads(
        space: RecordSpace, kind: String, allowed: (RawRecord) -> Boolean = { true },
    ) {
        val notes = records.mediaOnlyHere(space).filter { it.kind == kind }
        if (notes.isEmpty()) return
        media.withSpaceLock(space) {
            val photos = kind == SyncKinds.PHOTOS
            val listed = if (photos) media.photoUploads(space, null, Int.MAX_VALUE)
                else media.fileUploads(space, null, Int.MAX_VALUE)
            val queued = listed.mapTo(mutableSetOf()) { it.id }
            for (batch in notes.filterNot { it.id in queued }.chunked(SyncRules.BATCH_SIZE)) {
                for (record in records.findReadable(space, kind, batch.map { it.id })) {
                    if (record.data.hasValue("deletedAt") || !allowed(record)) continue
                    val id = record.key.id
                    if (photos) media.queuePhotoUpload(space, id) else media.queueFileUpload(space, id)
                }
            }
        }
    }

    /** Sync starts over with the collection: everything here goes on the upload lists. */
    suspend fun queueAll(space: RecordSpace) = media.queueAll(space)

    /** Sends the images on the upload list. Nothing is fetched yet, so that count is zero. */
    private suspend fun uploadPhotos(
        collectionId: String,
        space: RecordSpace,
        personId: String,
        role: CollectionRole,
    ): PhotoSyncResult {
        var uploaded = 0
        var refused = 0
        val person = guid(personId)
        resumeUploads(space, SyncKinds.PHOTOS) {
            HelperSync.maySend(SyncKinds.PHOTOS, it.json, personId, role)
        }
        var after: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = media.photoUploads(space, after, PhotoRules.BATCH_SIZE)
            if (batch.isEmpty()) break
            after = batch.last().id

            val found = find(space, SyncKinds.PHOTOS, batch)
            val orphans = orphans(batch, found)
            if (orphans.isNotEmpty()) media.unlistPhotoUploads(space, orphans)

            // A helper only sends the images of what they added. The server would turn the rest away,
            // so those wait in the notes until an editor syncs. One without a record yet stays listed.
            var ours = batch.map { it.id }.filter { it in found }
            // Each entry comes off by the mark it had when it was read, so one queued again while
            // this batch is sent stays listed.
            val entries = batch.associateBy { it.id }
            val done = mutableListOf<MediaUpload>()
            if (role != CollectionRole.Editor) {
                val (mine, others) = ours.partition {
                    person != null && guid(found.getValue(it).data["createdBy"].string) == person
                }
                ours = mine
                noteOnlyHere(collectionId, space, others, found)
                others.mapTo(done) { entries.getValue(it) }
            }

            // A photo whose images are already there only comes off the list.
            val stored =
                if (ours.isEmpty()) emptyMap()
                else server.storedPhotos(collectionId, ours).associateBy { it.id }
            // A thumbnail can be made again from the full size. Some restores have only a thumbnail.
            val whole = stored.values.filter { it.full }.map { it.id }.toMutableSet()
            for (id in ours) {
                val there = stored[id]
                val entry = entries.getValue(id)
                if (isDeleted(space, SyncKinds.PHOTOS, id)) {
                    refusals.forget(space, id)
                    done += entry
                    continue
                }
                val refusedRecord = records.turnedAwayMark(RecordKey(space, SyncKinds.PHOTOS, id))
                if (waitsForRecord(space, entry, refusedRecord)) continue
                var keep = false
                var sent = false
                var turnedAway = false

                // The thumbnail first, since that's what the other devices fetch straight away.
                for (size in listOf(PhotoSize.Thumbnail, PhotoSize.Full)) {
                    val isThere = if (size == PhotoSize.Thumbnail) there?.thumbnail else there?.full
                    if (isThere == true) continue
                    if (refusals.has(space, entry, size)) {
                        turnedAway = true
                        continue
                    }

                    val bytes = media.photo(space, id, size)
                    val outcome =
                        if (bytes == null) UploadOutcome.NotHere
                        else server.uploadPhoto(collectionId, id, size, bytes)
                    if (size == PhotoSize.Full && outcome == UploadOutcome.NotHere && (sent || there?.thumbnail == true)) {
                        whole += id
                    }
                    if (outcome == UploadOutcome.Full) {
                        forgetNotes(space, SyncKinds.PHOTOS, whole)
                        media.unlistPhotoUploads(space, done)
                        return PhotoSyncResult(uploaded, 0, true, refused = refused)
                    }
                    if (outcome == UploadOutcome.Gone || outcome == UploadOutcome.Forbidden) {
                        keep = isTurnedAwayWhilePending(outcome, RecordKey(space, SyncKinds.PHOTOS, id))
                        if (!keep && outcome == UploadOutcome.Forbidden && id !in whole) {
                            val key = RecordKey(space, SyncKinds.PHOTOS, id)
                            records.noteMediaOnlyHere(listOf(key))
                            // The note has no mark of its own. See OnlyHere.disowned.
                            if (role == CollectionRole.Helper) records.noteRefusedUploads(listOf(WaitingItem(key, "")))
                        }
                        turnedAway = false
                        break
                    }
                    if (outcome == UploadOutcome.NotYet) {
                        keep = true
                        // The server takes the record before the images, so while it doesn't have the
                        // thumbnail yet there's no point trying the full size too.
                        if (size == PhotoSize.Thumbnail) break
                    } else if (outcome == UploadOutcome.Uploaded) {
                        sent = true
                        if (size == PhotoSize.Full) whole += id
                    } else if (outcome == UploadOutcome.Refused) {
                        refusals.add(space, entry, size)
                        turnedAway = true
                    }
                }

                if (keep) waitForRecord(space, SyncKinds.PHOTOS, entry, refusedRecord)
                if (turnedAway) {
                    refused++
                    // While the other size waits for the record, the photo is tried again next time.
                    if (!keep && !refusals.has(space, entry)) refuse(space, SyncKinds.PHOTOS, entry)
                } else if (!keep) done += entry
                if (sent) uploaded++
            }

            forgetNotes(space, SyncKinds.PHOTOS, whole)
            media.unlistPhotoUploads(space, done)
            if (batch.size < PhotoRules.BATCH_SIZE) break
        }
        return PhotoSyncResult(uploaded, 0, false, refused = refused)
    }

    /**
     * These come off the list without being sent. The ones the server doesn't have are remembered,
     * so removing the collection from this device can't take the only copy.
     */
    private suspend fun noteOnlyHere(
        collectionId: String, space: RecordSpace, ids: List<String>, found: Map<String, RawRecord>,
    ) {
        val here = ids.filter {
            !found.getValue(it).data.isDeletedToAll() && media.hasAnyPhoto(space, it)
        }
        if (here.isEmpty()) return
        val stored = server.storedPhotos(collectionId, here)
            // A thumbnail is all there is when the full size isn't here either.
            .filter { it.full || it.thumbnail && !media.hasPhoto(space, it.id, PhotoSize.Full) }.map { it.id }.toSet()
        forgetNotes(space, SyncKinds.PHOTOS, stored)
        val missing = here.filter { it !in stored }
        if (missing.isNotEmpty()) records.noteMediaOnlyHere(missing.map { RecordKey(space, SyncKinds.PHOTOS, it) })
    }

    // One not on the server yet is asked for again next sync, when the device it was taken on may
    // have sent it. A few are fetched at a time, since a newly signed in device has them all to get.
    private suspend fun downloadThumbnails(collectionId: String, space: RecordSpace): Int {
        val here = media.photosWithThumbnail(space)
        val wanted = records.select(space, SyncKinds.PHOTOS) { photo ->
            photo.key.id.takeIf { !photo.data.hasValue("deletedAt") && it !in here }
        }
            .sorted()

        var downloaded = 0
        for (batch in wanted.chunked(PhotoRules.BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            val there = server.storedPhotos(collectionId, batch).filter { it.thumbnail }
            for (group in there.chunked(DOWNLOADS_AT_ONCE)) {
                downloaded += coroutineScope {
                    group.map { photo ->
                        async {
                            val bytes = server.downloadPhoto(collectionId, photo.id, PhotoSize.Thumbnail)
                            bytes != null && keepPhoto(space, photo.id, PhotoSize.Thumbnail, bytes)
                        }
                    }.awaitAll().count { it }
                }
            }
        }
        return downloaded
    }

    private suspend fun find(space: RecordSpace, kind: String, batch: List<MediaUpload>): Map<String, RawRecord> =
        records.findMany(space, kind, batch.map { it.id }).associateBy { it.key.id }

    // Images and files are listed before their record is saved, so one without a record is only
    // an orphan once it has waited a while.
    private fun orphans(batch: List<MediaUpload>, found: Map<String, RawRecord>): List<MediaUpload> {
        val cutoff = now() - ORPHAN_AFTER
        return batch.filter { it.id !in found && it.queuedAt < cutoff }
    }

    private suspend fun isLive(space: RecordSpace, kind: String, id: String): Boolean {
        val record = records.findMany(space, kind, listOf(id)).singleOrNull() ?: return false
        return !record.data.hasValue("deletedAt")
    }

    // Read again right before each upload, since sending the ones before it can take minutes. What is
    // deleted here comes off the list, and Put back lists it again. One that is still shown here is
    // remembered, since the image or file can be the only copy.
    private suspend fun isDeleted(space: RecordSpace, kind: String, id: String): Boolean {
        val data = records.findMany(space, kind, listOf(id)).singleOrNull()?.data ?: return false
        if (!data.hasValue("deletedAt")) return false
        if (data.isDeletedByNameOnly()) records.noteMediaOnlyHere(listOf(RecordKey(space, kind, id)))
        return true
    }

    // Bytes that aren't an image or a file, or that were cut off, are not kept. They would be taken
    // for the real thing, and nothing would fetch them again.
    //
    // What was fetched is kept only while its record is there and not deleted, since it may have
    // been deleted while the bytes were on their way. After the write the record is read again. A
    // photo deleted in that moment keeps its images, since one deleted here keeps them for Put back,
    // and freeDeleted frees them later. Only a photo whose record is gone loses them at once.
    private suspend fun keepPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray): Boolean {
        if (!PhotoRules.reads(bytes) || !isLive(space, SyncKinds.PHOTOS, id)) return false
        return withContext(NonCancellable) {
            media.putFetchedPhoto(space, id, size, bytes)
            media.withSpaceLock(space) {
                val record = records.findMany(space, SyncKinds.PHOTOS, listOf(id)).singleOrNull()
                if (record == null) media.removePhoto(space, id)
                record != null && !record.data.hasValue("deletedAt")
            }
        }
    }

    private suspend fun keepFile(space: RecordSpace, id: String, bytes: ByteArray): Boolean {
        if (!FileRules.reads(bytes) || !isLive(space, SyncKinds.FILES, id)) return false
        return withContext(NonCancellable) {
            media.putFetchedFile(space, id, bytes)
            media.withSpaceLock(space) {
                val record = records.findMany(space, SyncKinds.FILES, listOf(id)).singleOrNull()
                if (record == null || record.data.isDeletedToAll()) media.removeFile(space, id)
                record != null && !record.data.hasValue("deletedAt")
            }
        }
    }

    // Asked for twice at once, it is fetched once. When the first caller is cancelled there is
    // no answer, and one of the others fetches it instead.
    private suspend fun once(fetch: Fetch, block: suspend () -> Boolean): Boolean {
        while (true) {
            var first = false
            val running = mutex.withLock {
                fetching.getOrPut(fetch) {
                    first = true
                    CompletableDeferred()
                }
            }
            if (!first) return running.await() ?: continue

            var result: Boolean? = null
            try {
                result = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                return result
            } finally {
                withContext(NonCancellable) { mutex.withLock { fetching.remove(fetch) } }
                running.complete(result)
            }
        }
    }

    private companion object {
        /** How many thumbnails are fetched at the same time. */
        const val DOWNLOADS_AT_ONCE = 6

        /** How long an upload may wait for its record, as ORPHAN_AFTER in db.js. */
        val ORPHAN_AFTER = 15.minutes
    }
}
