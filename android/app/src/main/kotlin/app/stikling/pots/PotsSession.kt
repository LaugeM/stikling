package app.stikling.pots

import app.stikling.core.storage.isDeleted
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.pots.PotWrites
import app.stikling.photos.PhotoTarget
import app.stikling.photos.Photos
import app.stikling.storage.recordsForWrites
import app.stikling.core.edits.EditAnswers
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.PotGoneException
import app.stikling.core.pots.PotsLibrary
import app.stikling.core.pots.PotsLibraryForm
import app.stikling.core.pots.PotsLibraryLoader
import app.stikling.core.pots.PotDeletion
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone

/**
 * The reads and writes of the pot library for one collection. Every write reads the records again,
 * builds the web's records with the rules in `:core` and saves them all in one go, under the pull
 * lock, only while the same sign-in and collection are still open. It holds no Android and no
 * texts, so it is tested with the in-memory store.
 */
internal class PotsSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    /** What the saves of each new pot's form set out to store. */
    private val attempted = mutableMapOf<String, List<RawRecord>>()

    suspend fun load(language: String, savedKind: String?, shownId: String?,
                     generatedName: (LibraryPot) -> String): PotsLibrary? =
        PotsLibraryLoader.load(store, context(), role, language, savedKind, shownId, active.person, generatedName)

    /** The stored record for a pot, as the form that edits it opened with. Null when it was deleted. */
    suspend fun getPot(id: String): RawRecord? =
        store.find(RecordKey(space, RecordKinds.pots.name, id))?.takeUnless { it.isDeleted() }

    /**
     * Saves the form for a pot. [original] is the record as the form opened, null for a new pot.
     * The newest stored record is read inside the pull lock, so a change from another device is
     * built on rather than replaced. [removedPhotos] are the photos the form removed; the latest
     * stored cover wins unless it is one of them.
     */
    suspend fun save(potId: String, pot: LibraryPot, original: RawRecord?, removedPhotos: Set<String>,
                     answers: EditAnswers = EditAnswers(), photos: Photos? = null,
                     target: PhotoTarget? = null): List<String> {
        suspend fun plan(waiting: List<StoredPhoto>): Pair<List<RecordWrite>, List<String>> {
            check(isCurrent())
            val ctx = context()
            val latest = store.find(RecordKey(space, RecordKinds.pots.name, potId))
            // A photo can have moved to another subject since the form was opened.
            val removing = removedPhotos.mapNotNull { id ->
                store.find(RecordKey(space, RecordKinds.photos.name, id))?.takeIf { PotWrites.mayRemovePhoto(it, potId) }
            }
            val deletion = PotWrites.delete(potId, null, removing, ctx, role)
            val save = PotsLibraryForm.save(potId, pot, original, latest, deletion.photoIds.toSet(), ctx, role,
                attempted[potId].orEmpty(), answers)
            val record = when (save) {
                is RecordWrite.New -> save.record
                is RecordWrite.Edit -> checkNotNull(latest).editToSave(save.edits)
            }
            if (original == null) attempted[potId] = attempted[potId].orEmpty() + record
            val writes = buildList {
                // A creation retry keeps its existing upload mark.
                if (save !is RecordWrite.Edit || save.edits.isNotEmpty()) add(save)
                addAll(deletion.writes)
                if (waiting.isNotEmpty()) addAll(PhotoWrites(ctx, role).add(record, waiting))
            }
            return writes to deletion.photoIds
        }
        if (target == null) return write { plan(emptyList()) }.second
        require(target.type == SubjectType.Pot)
        var removed = emptyList<String>()
        var changed = false
        requireNotNull(photos).saveWith(target, active, savedAs = potId) { locked, waiting ->
            check(locked === store)
            val (writes, ids) = plan(waiting)
            removed = ids
            changed = writes.isNotEmpty()
            locked.recordsForWrites(writes, ::PotGoneException)
        }
        if (changed) saved()
        return removed
    }

    suspend fun pictureFields(id: String, photoId: String, opened: kotlinx.serialization.json.JsonObject,
                              typed: kotlinx.serialization.json.JsonObject, answers: EditAnswers) = write {
        val photo = store.find(RecordKey(space, RecordKinds.photos.name, photoId))
        app.stikling.core.pots.PotPictureEdits.plan(getPot(id), photo, id, photoId, opened, typed, answers, context(), role) to Unit
    }

    suspend fun removePhoto(id: String, photoId: String): List<String> = write {
        if (getPot(id) == null) throw PotGoneException()
        val photo = store.find(RecordKey(space, RecordKinds.photos.name, photoId))
            ?.takeIf { PotWrites.mayRemovePhoto(it, id) }
            ?: throw PotGoneException()
        val deletion = PotWrites.delete(id, null, listOf(photo), context(), role)
        deletion.writes to deletion.photoIds
    }.second

    suspend fun cover(id: String, photoId: String) {
        write {
            val pot = getPot(id) ?: throw PotGoneException()
            val photo = store.find(RecordKey(space, RecordKinds.photos.name, photoId))
                ?.takeIf { !it.isDeleted() && PotWrites.belongsToPot(it, id) } ?: throw PotGoneException()
            listOf(PotsLibraryForm.setCover(pot, photo, context(), role)) to Unit
        }
    }

    /** Deletes a pot and its removable photos. Only their ids may be handed to media cleanup. */
    suspend fun remove(id: String): List<String> = write {
        val pot = store.find(RecordKey(space, RecordKinds.pots.name, id))
        val photos = store.list(space, RecordKinds.photos.name)
        val deletion: PotDeletion = PotsLibraryForm.remove(id, pot, photos, context(), role)
        deletion.writes to deletion.photoIds
    }.second

    /** Puts a pot on the shopping list, unless an open line for it is there already. */
    suspend fun addToShopping(id: String, generatedFamilyName: (RawRecord) -> String) {
        write {
            val pot = store.find(RecordKey(space, RecordKinds.pots.name, id))?.takeUnless { it.isDeleted() }
                ?: throw PotGoneException()
            val shopping = store.list(space, RecordKinds.shoppingItems.name)
            PotsLibraryForm.addToShopping(pot, shopping, generatedFamilyName, context(), role) to Unit
        }
    }

    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>): Pair<List<RecordWrite>, T> =
        store.saveWrites(isCurrent, saved, ::PotGoneException, build)
}
