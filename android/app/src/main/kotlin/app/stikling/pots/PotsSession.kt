package app.stikling.pots

import app.stikling.core.storage.webField
import app.stikling.ActiveRecords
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
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull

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
                     answers: EditAnswers = EditAnswers()) {
        write {
            val latest = store.find(RecordKey(space, RecordKinds.pots.name, potId))
            val save = PotsLibraryForm.save(potId, pot, original, latest, removedPhotos, context(), role,
                attempted[potId].orEmpty(), answers)
            if (original == null) {
                val record = when (save) {
                    is RecordWrite.New -> save.record
                    is RecordWrite.Edit -> checkNotNull(latest).editToSave(save.edits)
                }
                attempted[potId] = attempted[potId].orEmpty() + record
            }
            // An unchanged creation retry is already saved, including its current upload mark.
            val writes = if (save is RecordWrite.Edit && save.edits.isEmpty()) emptyList() else listOf(save)
            writes to Unit
        }
    }

    /** Deletes a pot and its photos. Returns the ids of the photos whose bytes go too. */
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

    private fun RawRecord.isDeleted() =
        data.webField("deletedAt").let { it != null && it != JsonNull }

    /**
     * Builds the writes from what is stored now and saves them in one transaction, so a failure
     * leaves nothing half done and the screen can simply be tried again.
     */
    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>): Pair<List<RecordWrite>, T> {
        val result = store.withPullLock {
            check(isCurrent()) { "The collection was closed." }
            val result = build()
            val changed = linkedMapOf<RecordKey, RawRecord>()
            for (write in result.first) when (write) {
                is RecordWrite.New -> changed[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val base = changed[write.key] ?: store.find(write.key) ?: throw PotGoneException()
                    changed[write.key] = base.editToSave(write.edits)
                }
            }
            check(isCurrent()) { "The collection was closed." }
            if (changed.isNotEmpty()) store.saveLocal(changed.values.toList())
            result
        }
        if (result.first.isNotEmpty()) saved()
        return result
    }
}
