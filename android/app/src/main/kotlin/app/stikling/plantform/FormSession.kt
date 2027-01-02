package app.stikling.plantform

import app.stikling.ActiveRecords
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.names.NameInUse
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.FormDraft
import app.stikling.core.plantform.PlantFormChoices
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormOutcome
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.propagations.BatchFormData
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKind
import app.stikling.core.today.WriteContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

internal enum class PlantFormPhase { Loading, Failed, Gone, Ready }

internal enum class PlantFormTrouble { NotAllowed, Gone, NotSaved }

/**
 * What a form is for: a plant or a propagation that is stored, or a new one, which can be made from [parentId]. A new one
 * can turn out to be stored already, when Android ended the app right after it was saved. Then the form goes on as an
 * edit of it.
 */
internal data class PlantFormSubject(
    val id: String, val isNew: Boolean, val parentId: String? = null, val lotId: String? = null,
    /** What the names start as, when it is added from the dictionary. */
    val name: NameInUse? = null,
    val copyOf: String? = null,
    val inbox: List<String> = emptyList(),
    /** A new plant that starts with its photos, as the web's plants/new?from=photos does. */
    val startsFromPhotos: Boolean = false,
    val wishId: String? = null,
)

internal data class FormState<D>(
    val today: LocalDate,
    val phase: PlantFormPhase = PlantFormPhase.Loading,
    /** The form as it opens. What is typed since is kept by the screen. */
    val start: D? = null,
    val records: PlantFormRecords? = null,
    val choices: PlantFormChoices? = null,
    /** What only the form for a propagation offers. */
    val batch: BatchFormData? = null,
    val dictionary: PlantDictionary = PlantDictionary.Empty,
    val names: NameSuggester? = null,
    val busy: Boolean = false,
    val errors: List<PlantFormError> = emptyList(),
    /** The form the errors are about, so one goes away when its box is changed. */
    val refused: D? = null,
    val trouble: PlantFormTrouble? = null,
    /** Counts the tries that ended in errors, so the same ones are read out again. */
    val tries: Int = 0,
    val saved: Boolean = false,
    val likesOffer: app.stikling.core.plantform.SpeciesLikesOffer? = null,
    /** What the person has to answer before it can be saved. */
    val question: EditQuestion? = null,
)

internal typealias PlantFormState = FormState<PlantFormDraft>

/** Saves the records a plan gives. For something new that is along with its photos. */
internal typealias FormWrite = suspend (plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit

/**
 * The form for one plant or propagation: it reads what the form offers and saves it. It holds no Android and no texts, so
 * it is tested with the in-memory store. What is typed is the screen's, and nothing here changes it: a sync only brings
 * new choices.
 */
internal abstract class FormSession<D : FormDraft<D>>(
    private val store: RecordStore,
    private val clock: Clock,
    private val zone: TimeZone,
    protected val language: String,
    protected val subject: PlantFormSubject,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val dictionary: suspend () -> PlantDictionary,
    write: FormWrite?,
    private val changed: () -> Unit,
    private val failed: (Exception) -> Unit,
    private val newId: () -> String,
    /** What the search box looks through. The app has one for all forms. */
    private val searchIndex: suspend (PlantDictionary) -> NameSearchIndex,
    /** The kinds it reads on top of what [PlantFormRecords] always does, for showing the form and for saving it. */
    private val shows: List<RecordKind> = emptyList(),
    private val saves: List<RecordKind> = emptyList(),
) {
    /** The form as it opens, null when what it is for is gone. */
    protected class Opened<D>(val draft: D?, val batch: BatchFormData? = null)

    protected abstract fun isStored(records: PlantFormRecords): Boolean
    /** [kept] is the record as a form that came back opened it, which is what it goes by when the record is deleted since. */
    protected abstract fun opened(records: PlantFormRecords, stored: Boolean, now: Instant, kept: JsonObject?): Opened<D>
    /** Throws AskFirst when the record was changed or deleted somewhere else and [answers] don't settle it. */
    protected abstract fun plan(draft: D, records: PlantFormRecords, photos: List<StoredPhoto>, context: WriteContext, answers: EditAnswers, offeredWishId: String?): PlantFormOutcome

    private val write: FormWrite = write ?: { plan ->
        store.withPullLock {
            val records = plan(store, emptyList())
            if (records.isNotEmpty()) {
                check(isCurrent())
                store.saveLocal(records)
            }
        }
    }

    @Volatile
    var state = FormState<D>(today())
        private set

    private val reading = Mutex()

    private fun today() = clock.now().toLocalDateTime(zone).date

    @Synchronized
    private fun update(change: (FormState<D>) -> FormState<D>) {
        state = change(state)
        changed()
    }

    /** Reads what the form offers. What is on screen stays there if it can't be read again. */
    suspend fun load(kept: JsonObject? = null) = reading.withLock {
        try {
            withContext(Dispatchers.Default) {
                val records = read(shows)
                val choices = records.choices(language)
                val stored = !subject.isNew || isStored(records)
                val read = opened(records, stored, clock.now(), kept)
                update {
                    // The form stays as it opened, except that a new one can have been stored since
                    val held = it.start.takeIf { start -> start != null && (!start.isNew || !stored || it.busy || it.saved) }
                    val start = held ?: read.draft
                    it.copy(phase = if (start == null) PlantFormPhase.Gone else PlantFormPhase.Ready, start = start, records = records,
                        choices = choices, batch = read.batch ?: it.batch, today = today(), trouble = if (start == null) PlantFormTrouble.Gone else it.trouble)
                }
                // The names are only a help, so the form is there before them, and also without them
                val known = dictionary()
                val names = NameSuggester(known, choices.names, searchIndex(known))
                update { it.copy(dictionary = known, names = names) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.choices == null || it.start == null) it.copy(phase = PlantFormPhase.Failed) else it }
        }
    }

    /** Dismissing a question only clears this refusal; a later Save checks the wish again. */
    fun keepEditingWish() = update { state ->
        state.copy(errors = state.errors.filterNot { it.problem == PlantFormProblem.WishNoLongerOpen })
    }

    private suspend fun read(more: List<RecordKind>) = PlantFormRecords.read(store, active.space, active.person, zone, more)

    /**
     * Saves [draft] as the records are now, under the lock the pulls take. While that runs, and once it went through,
     * another tap does nothing.
     */
    suspend fun save(draft: D, answers: EditAnswers = EditAnswers(), offeredWishId: String? = null) {
        require(draft.id == subject.id && (subject.isNew || !draft.isNew))
        synchronized(this) {
            if (state.busy || state.saved) return
            state = state.copy(busy = true, errors = emptyList(), trouble = null, question = null)
        }
        changed()
        var outcome: PlantFormOutcome? = null
        var trouble: PlantFormTrouble? = null
        var question: EditQuestion? = null
        try {
            if (!active.canEdit) trouble = PlantFormTrouble.NotAllowed
            else withContext(Dispatchers.Default) {
                write { _, photos ->
                    val context = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    plan(draft, read(saves), photos, context, answers, offeredWishId)
                        .also { outcome = it }.let { (it as? PlantFormOutcome.Save)?.records.orEmpty() }
                }
                if (outcome is PlantFormOutcome.Save) saved()
            }
            if (outcome == PlantFormOutcome.Gone) trouble = PlantFormTrouble.Gone
        } catch (e: CancellationException) {
            // Whoever asked is gone, so the next one must be able to
            update { it.copy(busy = false) }
            throw e
        } catch (e: AskFirst) {
            question = e.question
        } catch (e: Exception) {
            failed(e)
            trouble = PlantFormTrouble.NotSaved
        }
        val errors = (outcome as? PlantFormOutcome.Refused)?.errors.orEmpty()
        val went = trouble == null && question == null && errors.isEmpty()
        update {
            it.copy(busy = false, errors = errors, refused = draft.takeIf { errors.isNotEmpty() }, trouble = trouble, question = question,
                tries = it.tries + if (went) 0 else 1, saved = went, likesOffer = (outcome as? PlantFormOutcome.Save)?.offer)
        }
    }
}
