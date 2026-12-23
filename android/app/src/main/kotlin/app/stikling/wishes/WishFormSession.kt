package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.core.names.NameInUse
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishScreenActions
import app.stikling.core.wishes.WishScreenLoader
import app.stikling.core.wishes.WishScreenRules
import app.stikling.core.wishes.WishSubject
import app.stikling.core.wishes.WishWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class WishFormPhase { Loading, Failed, Gone, Ready }

internal enum class WishFormTrouble { NotAllowed, Gone, NotSaved }

/** What the form is for: a wish that is stored, or a new one with the id its photos wait for. */
internal data class WishFormSubject(val id: String, val isNew: Boolean)

internal data class WishFormState(
    val phase: WishFormPhase = WishFormPhase.Loading,
    /** The form as it opens. What is typed since is kept by the screen. */
    val start: WishForm? = null,
    val isNew: Boolean = true,
    val got: Boolean = false,
    /** The ids of the stored photos the wish has. */
    val photoIds: List<String> = emptyList(),
    /** Plants to compare a new wish with, for the warnings about plants not got again. */
    val plants: List<WishSubject> = emptyList(),
    /** The names to suggest while a name is typed in. Null until the form is ready. */
    val names: NameSuggester? = null,
    val busy: Boolean = false,
    val errors: List<WishError> = emptyList(),
    val trouble: WishFormTrouble? = null,
    /** Counts the tries that ended in errors, so the same ones are read out again. */
    val tries: Int = 0,
    val saved: Boolean = false,
)

/**
 * The form for one wish: it reads the wish once when the form opens and saves it. It holds no Android and no texts,
 * so it is tested with the in-memory store. What is typed is the screen's, and nothing here changes it: a sync never
 * changes what is typed.
 */
internal class WishFormSession(
    private val store: RecordStore,
    private val clock: Clock,
    private val zone: TimeZone,
    private val language: String,
    private val subject: WishFormSubject,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    /** The plant names to suggest, read once when the form is ready. */
    private val dictionary: suspend () -> PlantDictionary = { PlantDictionary.Empty },
    /** Saves the records a plan gives, with the photos that wait for the wish. */
    private val write: suspend (plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit,
    /** Drops the photos that wait for the wish, after a delete or when the form is left. */
    private val dropPhotos: suspend () -> Unit = {},
    private val changed: () -> Unit = {},
    private val failed: (Exception) -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
) {
    @Volatile
    var state = WishFormState()
        private set

    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val reading = Mutex()

    @Synchronized
    private fun update(change: (WishFormState) -> WishFormState) {
        state = change(state)
        changed()
    }

    private fun context() = WriteContext(space, clock.now(), zone, active.personId, newId)

    /** Reads the wish once. When the form is ready, a sync changes nothing that is on screen. */
    suspend fun load(fallbacks: WishFallbacks) = reading.withLock {
        if (state.phase == WishFormPhase.Ready) return@withLock
        try {
            withContext(Dispatchers.Default) {
                val record = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
                val deleted = record?.isDeleted() == true
                val stored = record != null && !deleted
                if (deleted || (!stored && !subject.isNew)) {
                    update { it.copy(phase = WishFormPhase.Gone, trouble = WishFormTrouble.Gone) }
                    return@withContext
                }
                val loader = WishScreenLoader(store, space, zone)
                val data = loader.load(language, fallbacks)
                val edit = data.edit(role, if (stored) subject.id else null)
                if (edit == null) {
                    update { it.copy(phase = WishFormPhase.Gone, trouble = WishFormTrouble.Gone) }
                    return@withContext
                }
                update {
                    it.copy(
                        phase = WishFormPhase.Ready,
                        start = edit.form,
                        isNew = edit.isNew,
                        got = edit.got,
                        photoIds = edit.photos,
                        plants = data.plants,
                    )
                }
                // The names are only a help, so the form is there before them, and also without them
                val names = (data.plants + data.batches).map { NameInUse(it.form.genus, it.form.species, it.form.cultivar) }
                val suggester = NameSuggester(dictionary(), names)
                update { it.copy(names = suggester) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.start == null) it.copy(phase = WishFormPhase.Failed) else it }
        }
    }

    /**
     * Saves [form] as the records are now, under the lock the pulls take. The wish, the new photos' records and the
     * removed photos' deletes are written in one saveLocal. While that runs, and once it went through, another tap
     * does nothing. A failed save keeps everything typed.
     */
    suspend fun save(form: WishForm, removedPhotoIds: List<String>) {
        synchronized(this) {
            if (state.busy || state.saved) return
            state = state.copy(busy = true, errors = emptyList(), trouble = null)
        }
        changed()
        var trouble: WishFormTrouble? = null
        var errors: List<WishError> = emptyList()
        try {
            if (!active.canEdit) trouble = WishFormTrouble.NotAllowed
            else {
                errors = WishScreenRules.errors(form)
                if (errors.isEmpty()) withContext(Dispatchers.Default) {
                    write { store, waiting ->
                        // Always look the id up, also for a new wish: it can have been stored since the form opened
                        val existing = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
                        if (existing != null && existing.isDeleted()) {
                            trouble = WishFormTrouble.Gone
                            return@write emptyList()
                        }
                        check(isCurrent()) { "The collection was closed." }
                        // A new wish gets subject.id, the id its photos wait for
                        val context = if (existing == null)
                            WriteContext(space, clock.now(), zone, active.personId) { subject.id }
                        else context()
                        val writes = mutableListOf<RecordWrite>()
                        val wishWrite = WishScreenActions.save(existing, form, context, role)
                        writes.add(wishWrite)
                        // The wish as it will be stored, for the photo records to point at
                        val wishRecord = when (wishWrite) {
                            is RecordWrite.New -> wishWrite.record
                            is RecordWrite.Edit -> (existing ?: throw WishGoneException()).edit(wishWrite.edits)
                        }
                        if (waiting.isNotEmpty()) {
                            writes.addAll(PhotoWrites(context, role).add(wishRecord, waiting))
                        }
                        for (id in removedPhotoIds) {
                            val photo = store.find(RecordKey(space, RecordKinds.photos.name, id))
                            if (photo != null && !photo.isDeleted()) {
                                writes.add(WishWrites.removePhoto(photo, context, role))
                            }
                        }
                        check(isCurrent()) { "The collection was closed." }
                        val changed = linkedMapOf<RecordKey, RawRecord>()
                        for (write in writes) when (write) {
                            is RecordWrite.New -> changed[write.record.key] = write.record
                            is RecordWrite.Edit -> {
                                val base = changed[write.key] ?: store.find(write.key) ?: throw WishGoneException()
                                changed[write.key] = base.edit(write.edits)
                            }
                        }
                        changed.values.toList()
                    }
                    if (trouble == null) saved()
                }
            }
        } catch (e: CancellationException) {
            update { it.copy(busy = false) }
            throw e
        } catch (e: Exception) {
            failed(e)
            trouble = WishFormTrouble.NotSaved
        }
        val went = trouble == null && errors.isEmpty()
        update {
            it.copy(busy = false, errors = errors, trouble = trouble,
                tries = it.tries + if (went) 0 else 1, saved = went)
        }
    }

    /** Deletes the wish with its live photos in one saveLocal, and then drops the photos that wait. */
    suspend fun delete() {
        synchronized(this) {
            if (state.busy || state.saved) return
            state = state.copy(busy = true, errors = emptyList(), trouble = null)
        }
        changed()
        var trouble: WishFormTrouble? = null
        try {
            if (!active.canEdit) trouble = WishFormTrouble.NotAllowed
            else withContext(Dispatchers.Default) {
                store.withPullLock {
                    check(isCurrent()) { "The collection was closed." }
                    val wish = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
                        ?: throw WishGoneException()
                    if (wish.isDeleted()) throw WishGoneException()
                    val photos = store.list(space, RecordKinds.photos.name)
                        .filter { it.text("subjectId") == subject.id && !it.isDeleted() }
                    val result = WishScreenActions.delete(wish, photos, context(), role)
                    val changed = linkedMapOf<RecordKey, RawRecord>()
                    for (write in result.writes) when (write) {
                        is RecordWrite.New -> changed[write.record.key] = write.record
                        is RecordWrite.Edit -> {
                            val base = changed[write.key] ?: store.find(write.key) ?: throw WishGoneException()
                            changed[write.key] = base.edit(write.edits)
                        }
                    }
                    check(isCurrent()) { "The collection was closed." }
                    if (changed.isNotEmpty()) store.saveLocal(changed.values.toList())
                }
                saved()
                // The records are deleted; a failure to drop the waiting photos is only logged
                try {
                    dropPhotos()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(e)
                }
            }
        } catch (e: CancellationException) {
            update { it.copy(busy = false) }
            throw e
        } catch (e: WishGoneException) {
            trouble = WishFormTrouble.Gone
        } catch (e: Exception) {
            failed(e)
            trouble = WishFormTrouble.NotSaved
        }
        val went = trouble == null
        update {
            it.copy(busy = false, trouble = trouble,
                tries = it.tries + if (went) 0 else 1, saved = went)
        }
    }
}

private fun RawRecord.isDeleted(): Boolean = data["deletedAt"]?.let { it !is JsonNull } == true

private fun RawRecord.text(key: String): String? =
    (data[key] as? JsonPrimitive)?.contentOrNull
