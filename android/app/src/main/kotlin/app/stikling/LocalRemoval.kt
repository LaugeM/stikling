package app.stikling

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.hasAnyPhoto
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.personId
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.Membership
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.sendsFiles
import app.stikling.core.sync.sendsPhotos
import app.stikling.core.sync.RecordOwner as KindOwner
import kotlinx.coroutines.CancellationException

private const val PLANTS = "plants"
private const val PROPAGATIONS = "propagations"

/** What one person has on this phone from a sign-in, and what stands in the way of removing it. */
internal data class OnPhone(val personId: String, val name: String?, val waiting: Waiting)

/** A collection the account can't open any more, and what the phone has of it. The name isn't always known. */
internal data class Gone(
    val name: String?, val plants: Int = 0, val propagations: Int = 0, val photos: Int = 0,
    /** Whether the person the data is of owned it, and who else did, for what to call it. */
    val isOwner: Boolean = false, val ownerName: String? = null,
)

/** Everything that may exist only on this phone, in numbers for the screen and piece by piece in [items]. */
internal data class Waiting(
    /** Changes still to be sent. Some of them can be ones the server has refused before. */
    val changes: Int = 0,
    val unreadable: Int = 0,
    val media: Int = 0,
    /** Changes, photos and files the server turned away for good. */
    val turnedAway: Int = 0,
    /** Records shown here that the server keeps as deleted, so they don't come back from it. */
    val deletedOnServer: Int = 0,
    val gone: List<Gone> = emptyList(),
    /** Whether signing in again could send some of it. Then that is the way, and nothing can be removed. */
    val canSend: Boolean = false,
    val items: Set<WaitingItem> = emptySet(),
    /** The entries on the upload lists. */
    val uploads: Set<WaitingItem> = emptySet(),
    /** Tag renames the public pages haven't followed yet, each with its collection. They are among the [changes]. */
    val renames: Set<Pair<RecordSpace, String>> = emptySet(),
) {
    val nothing: Boolean get() = this == Waiting()

    /** Something changed again since has a new mark, so it counts as new. */
    fun isWithin(accepted: Waiting) = accepted.items.containsAll(items) && accepted.uploads.containsAll(uploads) &&
        accepted.renames.containsAll(renames) &&
        gone.size <= accepted.gone.size && accepted.gone.containsAll(gone)
}

/**
 * Removes one signed-in person's data from the phone. The database deletes all their records at
 * once and leaves a receipt for each of their spaces. From then on the removal has happened, and
 * [finish] frees the images and files, now or when the database is next opened.
 */
internal class LocalRemoval(
    private val store: SignInStore,
    private val media: MediaStore,
    /** Drops what the phone keeps about a space outside the database. */
    private val forget: (RecordSpace) -> Unit,
    /** The tag renames still to be sent for a collection. */
    private val renames: suspend (RecordSpace) -> Set<String> = { emptySet() },
) {
    suspend fun people(): List<OnPhone> {
        val images = media.spaces()
        val people = store.people() + (store.recordSpaces() + images).mapNotNull { it.personId }
        return people.sorted().map { check(it, images) }
    }

    suspend fun check(person: String): OnPhone = check(person, media.spaces())

    suspend fun beforeLeaving(person: String, space: RecordSpace): Waiting =
        check(person, media.spaces(), space).waiting

    private suspend fun check(person: String, images: Set<RecordSpace>, only: RecordSpace? = null): OnPhone {
        val directory = store.directory(person)
        val roles = directory?.collections.orEmpty().filterNot { it.gone }.associate { collectionSpace(person, it.id) to it.role }
        val known = directory?.collections.orEmpty().associateBy { collectionSpace(person, it.id) }
        var waiting = Waiting()
        for (space in (store.recordSpaces() + images).filter { it.personId == person }.sortedBy { it.id }) {
            if (only != null && space != only) continue
            val here = store.onlyHere(space)
            // Without the list of collections it isn't known whether the account can open this one.
            val unknown = space.owner == RecordOwner.Person || directory == null
            val role = roles[space]
            val disowned = if (role == CollectionRole.Helper) here.disowned else emptySet()
            // A viewer sends nothing to a collection, so signing in again wouldn't either.
            val sendable = unknown || role != null && role != CollectionRole.Viewer
            waiting = waiting.copy(
                changes = waiting.changes + here.changes.size,
                unreadable = waiting.unreadable + here.unreadable.size,
                turnedAway = waiting.turnedAway + here.turnedAway.size,
                canSend = waiting.canSend || sendable && here.changes.isNotEmpty() ||
                    couldGo(space, person, role, unknown, (here.blocked - disowned).map { it.key }),
                items = waiting.items + here.records,
            )
            if (space.owner != RecordOwner.Collection) continue
            // Only an editor can send them, and a collection the account can't open is counted as a whole.
            val renamed = if (unknown || role != null) renames(space) else emptySet()
            waiting = waiting.copy(
                changes = waiting.changes + renamed.size,
                canSend = waiting.canSend || renamed.isNotEmpty() && (unknown || role == CollectionRole.Editor),
                renames = waiting.renames + renamed.map { space to it },
            )
            val uploads = media.photoUploads(space, null, Int.MAX_VALUE).mapNotNull { it.item(space, SyncKinds.PHOTOS) } +
                media.fileUploads(space, null, Int.MAX_VALUE).mapNotNull { it.item(space, SyncKinds.FILES) }
            val listed = uploads.map { it.key }.toSet()
            // Freed since, or on the list again and counted there.
            val refused = here.media.filter { (key) ->
                key !in listed && if (key.kind == SyncKinds.PHOTOS) media.hasAnyPhoto(space, key.id)
                else media.hasFile(space, key.id)
            }
            // One still to be sent is counted as that. A collection the account can't open is counted as a whole.
            val counted = listed + here.records.map { it.key }
            val deleted = if (space !in roles) emptyList() else deletedByNameOnly(space).filter { it.key !in counted }
            val deletedKeys = deleted.map { it.key }.toSet()
            val waits = uploads.filter(here::canBeSent)
            // The role also decides which images and files sync sends. What it doesn't send stays listed.
            val goes = waits.any {
                unknown || if (it.key.kind == SyncKinds.PHOTOS) role?.sendsPhotos == true else role?.sendsFiles == true
            }
            waiting = waiting.copy(
                media = waiting.media + waits.size,
                turnedAway = waiting.turnedAway + refused.count { it.key !in deletedKeys } + uploads.size - waits.size,
                deletedOnServer = waiting.deletedOnServer + deleted.size,
                // Signing in again wouldn't bring it back.
                gone = if (space in roles) waiting.gone else waiting.gone + gone(space, known[space]),
                canSend = waiting.canSend || goes || couldGo(space, person, role, unknown, (refused - disowned).map { it.key }, media = true),
                items = waiting.items + refused + deleted,
                uploads = waiting.uploads + uploads,
            )
        }
        return OnPhone(person, directory?.name, waiting)
    }

    /** Whether the role now lets sync send any of what an earlier one held back. Sync asks the same before it sends. */
    private suspend fun couldGo(
        space: RecordSpace, person: String, role: CollectionRole?, unknown: Boolean, keys: List<RecordKey>, media: Boolean = false,
    ): Boolean {
        if (!unknown && role == null) return false
        for ((kind, ofKind) in keys.groupBy { it.kind }) {
            for (record in store.findReadable(space, kind, ofKind.map { it.id })) {
                // The images of a deleted record are never sent.
                if (media && (record.data.isDeletedToAll() || record.data.isDeletedByNameOnly())) continue
                if (role == null) return true
                if (if (media && kind == SyncKinds.FILES) role.sendsFiles else HelperSync.maySend(kind, record.json, person, role)) {
                    return true
                }
            }
        }
        return false
    }

    /** The mark changes with the record, so one changed since it was accepted counts as new. */
    private suspend fun deletedByNameOnly(space: RecordSpace): List<WaitingItem> =
        RecordKinds.all.filter { it.owner == KindOwner.Collection }.flatMap { kind ->
            store.listReadable(space, kind.name).filter { it.data.isDeletedByNameOnly() }
                .map { WaitingItem(it.key, "deleted ${it.json.hashCode()}") }
        }

    private suspend fun gone(space: RecordSpace, collection: Membership?): Gone {
        val keys = store.readableKeys(space, setOf(PLANTS, PROPAGATIONS, SyncKinds.PHOTOS))
        suspend fun live(kind: String) = store.findMany(space, kind, keys.filter { it.kind == kind }.map { it.id })
            .count { !it.data.isDeletedToAll() }
        return Gone(collection?.name, live(PLANTS), live(PROPAGATIONS), live(SyncKinds.PHOTOS),
            collection?.isOwner == true, collection?.ownerName)
    }

    private fun MediaUpload.item(space: RecordSpace, kind: String) = try {
        WaitingItem(RecordKey(space, kind, id), mark)
    } catch (_: IllegalArgumentException) {
        // No record can have this name, so it is never shown or sent.
        null
    }

    /**
     * Returns what is in the way, or nothing when the person's records are gone. [accepted] is what
     * they were shown and chose to lose. Anything more, also a record saved in the meantime, stops
     * it, and so does anything that can still be sent. The caller keeps syncs, backups and restores away.
     */
    suspend fun remove(person: String, accepted: Waiting = Waiting()): Waiting {
        val waiting = check(person).waiting
        if (waiting.canSend || !waiting.isWithin(accepted)) return waiting
        val images = media.spaces().filter { it.personId == person }.toSet()
        if (!store.removePerson(person, images, accepted.items, waiting.uploads)) return check(person).waiting
        try {
            finish()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The records are gone whatever happens to the rest.
        }
        return Waiting()
    }

    /**
     * Frees the images and files of removals that have happened. Safe to repeat. A space that can't
     * be freed now keeps its receipt, so the next start tries again.
     */
    suspend fun finish() {
        for (space in store.removals()) {
            try {
                // The person can have signed in again since, and then these are about the new sign-in.
                if (store.directory(checkNotNull(space.personId)) == null) forget(space)
                if (space.owner == RecordOwner.Collection) media.clearSent(space, store.removedUploads(space), ::hasRecord)
                store.removalDone(space)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    // An image whose record has come back with a new sign-in is left alone.
    private suspend fun hasRecord(key: RecordKey) = try {
        store.find(key) != null
    } catch (e: CancellationException) {
        throw e
    } catch (_: IllegalArgumentException) {
        true
    } catch (_: IllegalStateException) {
        // It is there but can't be read.
        true
    }
}
