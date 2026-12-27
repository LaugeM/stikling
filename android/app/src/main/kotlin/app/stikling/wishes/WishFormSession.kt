package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.names.NameInUse
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishEditData
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishNames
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class WishFormPhase { Loading, Failed, Gone, Ready }

internal enum class WishFormTrouble { NotAllowed, Gone, NotSaved, NotDeleted }

/** What the form is for: a wish that is stored, or a new one with the id it gets. */
internal data class WishFormSubject(val id: String, val isNew: Boolean)

internal data class WishFormState(
    val phase: WishFormPhase = WishFormPhase.Loading,
    /** The form as it opens. What is typed since is kept by the screen. */
    val start: WishForm? = null,
    /** The whole wish as it was read for [start]. Null for a new one. */
    val row: JsonObject? = null,
    /** True for a form that came back after its wish was deleted. It can still bring the wish back. */
    val gone: Boolean = false,
    val isNew: Boolean = true,
    val got: Boolean = false,
    /** The ids of the stored photos the wish has. */
    val photoIds: List<String> = emptyList(),
    /** Plants to compare a new wish with, for the warnings about plants not got again. */
    val plants: List<WishSubject> = emptyList(),
    /** The names to suggest while a name is typed in. Null until the form is ready. */
    val names: NameSuggester? = null,
    /** The catalog with the everyday names, for the line under the name boxes. Null until the form is ready. */
    val catalog: WishNames? = null,
    val busy: Boolean = false,
    val errors: List<WishError> = emptyList(),
    /** The form the errors are about, so one goes away when its box is changed. */
    val refused: WishFormDraft? = null,
    val trouble: WishFormTrouble? = null,
    /** What has to be answered before the form can be saved, because the wish was changed or deleted meanwhile. */
    val question: EditQuestion? = null,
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
    /** The catalog with the everyday names, read once when the form is ready. */
    private val catalog: suspend () -> WishNames = { WishNames.None },
    /** Saves the records a plan gives, with the photos that wait for the wish. */
    private val write: suspend (plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit,
    /** Drops the photos that wait for the wish, after a delete or when the form is left. */
    private val dropPhotos: suspend () -> Unit = {},
    private val changed: () -> Unit = {},
    private val failed: (Exception) -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
    /** What the search box looks through. The app has one for all forms. */
    private val searchIndex: suspend (PlantDictionary) -> NameSearchIndex = { NameSearchIndex(it, emptyList(), language) },
) {
    @Volatile
    var state = WishFormState()
        private set

    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val reading = Mutex()
    private var namesInUse = emptyList<NameInUse>()

    @Synchronized
    private fun update(change: (WishFormState) -> WishFormState) {
        state = change(state)
        changed()
    }

    private fun context() = WriteContext(space, clock.now(), zone, active.personId, newId)

    /**
     * Reads the wish once. When the form is ready, a sync changes nothing that is on screen. A sync can also stop this
     * before the names are there, and then only they are read the next time. [kept] is the wish as a form that came back
     * opened it, which is what it goes by when the wish is deleted since.
     */
    suspend fun load(fallbacks: WishFallbacks, kept: JsonObject? = null) = reading.withLock {
        if (state.names != null) return@withLock
        try {
            withContext(Dispatchers.Default) {
                if (state.phase != WishFormPhase.Ready && !readWish(fallbacks, kept)) return@withContext
                // The names are only a help, so the form is there before them, and also without them
                val words = dictionary()
                val suggester = NameSuggester(words, namesInUse, searchIndex(words))
                val book = catalog()
                update { it.copy(names = suggester, catalog = book) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.start == null) it.copy(phase = WishFormPhase.Failed) else it }
        }
    }

    /** False when the wish isn't there. */
    private suspend fun readWish(fallbacks: WishFallbacks, kept: JsonObject?): Boolean {
        val record = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
        val stored = record != null && !record.isDeleted()
        val back = kept.takeIf { !stored }
        val data = if (!stored && back == null && (record != null || !subject.isNew)) null
            else WishScreenLoader(store, space, zone).load(language, fallbacks)
        // The form is also read for someone who lost the right to change it while it was open, so what is typed can
        // still be seen. The save asks for the role.
        val edit = if (back != null) WishEditData(WishScreenActions.opened(back), isNew = false, got = back.has("gotOn"), emptyList(), emptyList())
            else data?.edit(CollectionRole.Editor, if (stored) subject.id else null)
        if (data == null || edit == null) {
            update { it.copy(phase = WishFormPhase.Gone, trouble = WishFormTrouble.Gone) }
            return false
        }
        namesInUse = (data.plants + data.batches).map { NameInUse(it.form.genus, it.form.species, it.form.cultivar) }
        update {
            it.copy(phase = WishFormPhase.Ready, start = edit.form, row = back ?: record?.data, gone = back != null, isNew = edit.isNew, got = edit.got,
                photoIds = edit.photos, plants = data.plants, trouble = null)
        }
        return true
    }

    /**
     * Saves [draft] as the records are now, under the lock the pulls take. Of a stored wish only what was changed since
     * the form opened is written, and it stops to ask when the wish was changed in the same place or deleted meanwhile and
     * [answers] don't settle it. The wish, the new photos' records and the removed photos' deletes are written in one
     * saveLocal. While that runs, and once it went through, another tap does nothing. A failed save keeps everything
     * typed.
     */
    suspend fun save(draft: WishFormDraft, answers: EditAnswers = EditAnswers()) {
        require(draft.id == subject.id && (subject.isNew || !draft.isNew))
        synchronized(this) {
            if (state.busy || state.saved) return
            state = state.copy(busy = true, errors = emptyList(), trouble = null, question = null)
        }
        changed()
        var trouble: WishFormTrouble? = null
        var errors: List<WishError> = emptyList()
        var question: EditQuestion? = null
        try {
            if (!active.canEdit) trouble = WishFormTrouble.NotAllowed
            else {
                errors = errors(draft, draft.toForm())
                if (errors.isEmpty()) withContext(Dispatchers.Default) {
                    write { store, waiting ->
                        // Always look the id up, also for a new wish: it can have been stored since the form opened
                        val existing = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
                        if (draft.row == null && existing?.isDeleted() ?: !draft.isNew) {
                            trouble = WishFormTrouble.Gone
                            return@write emptyList()
                        }
                        check(isCurrent()) { "The collection was closed." }
                        val context = context()
                        val base = draft.row?.let {
                            EditBase.of(existing, RawRecord.read(space, RecordKinds.wishes.name, it.toString()), answers, context)
                        }
                        val current = base?.row ?: existing
                        // One an earlier try stored is this form's own, and gets everything in it unless it was changed since
                        val form = if (current == null || draft.isNew && !WishScreenActions.changedSinceMade(current.data)) draft.toForm()
                            else WishScreenActions.merged(current, draft.startedAs() ?: draft.opened?.toForm().takeIf { !draft.isNew }, draft.typedAs(), answers)
                        errors = errors(draft, form)
                        if (errors.isNotEmpty()) return@write emptyList()
                        // A new wish gets subject.id, so another try can't make it twice
                        val wishWrite = WishScreenActions.save(current, form, if (current == null) context.copy(newId = { subject.id }) else context, role)
                        val writes = mutableListOf<RecordWrite>()
                        writes.add(wishWrite)
                        // The wish as it will be stored, for the photo records to point at
                        val wishRecord = when (wishWrite) {
                            is RecordWrite.New -> wishWrite.record
                            is RecordWrite.Edit -> (current ?: throw WishGoneException()).edit(wishWrite.edits)
                        }
                        if (waiting.isNotEmpty()) {
                            writes.addAll(PhotoWrites(context, role).add(wishRecord, waiting))
                        }
                        for (id in draft.removedPhotoIds) {
                            val photo = store.find(RecordKey(space, RecordKinds.photos.name, id))
                            // Another device may have moved the photo to a plant since the form opened, so only one
                            // that still belongs to this wish is deleted
                            if (photo != null && !photo.isDeleted() && photo.text("subjectId") == subject.id) {
                                writes.add(WishWrites.removePhoto(photo, context, role))
                            }
                        }
                        check(isCurrent()) { "The collection was closed." }
                        val changed = linkedMapOf<RecordKey, RawRecord>()
                        for (write in base?.writes(writes, context) ?: writes) when (write) {
                            is RecordWrite.New -> changed[write.record.key] = write.record
                            is RecordWrite.Edit -> {
                                val now = changed[write.key] ?: store.find(write.key) ?: throw WishGoneException()
                                changed[write.key] = now.editToSave(write.edits)
                            }
                        }
                        changed.values.toList()
                    }
                    if (trouble == null && errors.isEmpty()) saved()
                }
            }
        } catch (e: CancellationException) {
            update { it.copy(busy = false) }
            throw e
        } catch (e: AskFirst) {
            question = e.question
        } catch (e: EditsDontFit) {
            errors = e.reasons.filterIsInstance<WishError>()
        } catch (e: Exception) {
            failed(e)
            trouble = WishFormTrouble.NotSaved
        }
        val went = trouble == null && question == null && errors.isEmpty()
        update {
            it.copy(busy = false, errors = errors, refused = draft.takeIf { errors.isNotEmpty() }, trouble = trouble, question = question,
                tries = it.tries + if (went) 0 else 1, saved = went)
        }
    }

    private fun errors(draft: WishFormDraft, form: WishForm) =
        WishScreenRules.errors(form) + listOfNotNull(WishError.PriceNotNumber.takeIf { draft.priceWrong })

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
                var wrote = false
                store.withPullLock {
                    check(isCurrent()) { "The collection was closed." }
                    val wish = store.find(RecordKey(space, RecordKinds.wishes.name, subject.id))
                    if (wish == null) return@withPullLock
                    // Another device can have deleted the wish already. Its photos that are left are still deleted.
                    val photos = store.list(space, RecordKinds.photos.name)
                        .filter { it.text("subjectId") == subject.id && !it.isDeleted() }
                    val result = WishScreenActions.delete(wish, photos, context(), role)
                    val changed = linkedMapOf<RecordKey, RawRecord>()
                    for (write in result.writes) when (write) {
                        is RecordWrite.New -> changed[write.record.key] = write.record
                        is RecordWrite.Edit -> {
                            val base = changed[write.key] ?: store.find(write.key) ?: throw WishGoneException()
                            changed[write.key] = base.editToSave(write.edits)
                        }
                    }
                    check(isCurrent()) { "The collection was closed." }
                    if (changed.isNotEmpty()) {
                        store.saveLocal(changed.values.toList())
                        wrote = true
                    }
                }
                if (wrote) saved()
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
            trouble = WishFormTrouble.NotDeleted
        }
        val went = trouble == null
        update {
            it.copy(busy = false, trouble = trouble,
                tries = it.tries + if (went) 0 else 1, saved = went)
        }
    }
}

private fun RawRecord.isDeleted(): Boolean = MeasurementForm.isDeleted(this)

private fun JsonObject.has(key: String) = webField(key).let { it != null && it != JsonNull }

private fun RawRecord.text(key: String): String? =
    (data.webField(key) as? JsonPrimitive)?.contentOrNull
