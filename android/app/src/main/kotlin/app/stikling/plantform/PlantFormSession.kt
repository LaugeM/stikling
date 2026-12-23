package app.stikling.plantform

import app.stikling.ActiveRecords
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.PlantFormChoices
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormOutcome
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class PlantFormPhase { Loading, Failed, Gone, Ready }

internal enum class PlantFormTrouble { NotAllowed, Gone, NotSaved }

/**
 * What a form is for: a plant that is stored, or a new one, which can be a young plant of [parentId]. A new one can turn
 * out to be stored already, when Android ended the app right after it was saved. Then the form goes on as an edit of it.
 */
internal data class PlantFormSubject(val id: String, val isNew: Boolean, val parentId: String? = null)

internal data class PlantFormState(
    val today: LocalDate,
    val phase: PlantFormPhase = PlantFormPhase.Loading,
    /** The form as it opens. What is typed since is kept by the screen. */
    val start: PlantFormDraft? = null,
    val records: PlantFormRecords? = null,
    val choices: PlantFormChoices? = null,
    val names: NameSuggester? = null,
    val busy: Boolean = false,
    val errors: List<PlantFormError> = emptyList(),
    /** The form the errors are about, so one goes away when its box is changed. */
    val refused: PlantFormDraft? = null,
    val trouble: PlantFormTrouble? = null,
    /** Counts the tries that ended in errors, so the same ones are read out again. */
    val tries: Int = 0,
    val saved: Boolean = false,
)

/**
 * The form for one plant: it reads what the form offers and saves it. It holds no Android and no texts, so it is tested
 * with the in-memory store. What is typed is the screen's, and nothing here changes it: a sync only brings new choices.
 */
internal class PlantFormSession(
    private val store: RecordStore,
    private val clock: Clock,
    private val zone: TimeZone,
    private val language: String,
    private val subject: PlantFormSubject,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    /** A pot's name as the history has it, in centimetres. */
    private val potName: (PotChoice) -> String,
    private val dictionary: suspend () -> PlantDictionary = { PlantDictionary.Empty },
    /** Saves the records a plan gives. For a new plant that is along with its photos. */
    private val write: suspend (plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit = { plan ->
        store.withPullLock {
            val records = plan(store, emptyList())
            if (records.isNotEmpty()) {
                check(isCurrent())
                store.saveLocal(records)
            }
        }
    },
    private val changed: () -> Unit = {},
    private val failed: (Exception) -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
    /** What the search box looks through. The app has one for all forms. */
    private val searchIndex: suspend (PlantDictionary) -> NameSearchIndex = { NameSearchIndex(it, emptyList(), language) },
) {
    @Volatile
    var state = PlantFormState(today())
        private set

    private val reading = Mutex()

    private fun today() = clock.now().toLocalDateTime(zone).date

    @Synchronized
    private fun update(change: (PlantFormState) -> PlantFormState) {
        state = change(state)
        changed()
    }

    /** Reads what the form offers. What is on screen stays there if it can't be read again. */
    suspend fun load() = reading.withLock {
        try {
            withContext(Dispatchers.Default) {
                val records = read()
                val choices = records.choices(language)
                val stored = !subject.isNew || records.isStored(subject.id)
                val read = if (stored) records.edit(subject.id) else records.new(subject.id, subject.parentId, clock.now())
                update {
                    // The form stays as it opened, except that a new plant can have been stored since
                    val held = it.start.takeIf { start -> start != null && (!start.isNew || !stored || it.busy || it.saved) }
                    val start = held ?: read
                    it.copy(phase = if (start == null) PlantFormPhase.Gone else PlantFormPhase.Ready, start = start, records = records,
                        choices = choices, today = today(), trouble = if (start == null) PlantFormTrouble.Gone else it.trouble)
                }
                // The names are only a help, so the form is there before them, and also without them
                val words = dictionary()
                val names = NameSuggester(words, choices.names, searchIndex(words))
                update { it.copy(names = names) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.choices == null || it.start == null) it.copy(phase = PlantFormPhase.Failed) else it }
        }
    }

    private suspend fun read() = PlantFormRecords.read(store, active.space, active.person, zone)

    /**
     * Saves [draft] as the records are now, under the lock the pulls take. While that runs, and once it went through,
     * another tap does nothing.
     */
    suspend fun save(draft: PlantFormDraft) {
        require(draft.id == subject.id && (subject.isNew || !draft.isNew))
        synchronized(this) {
            if (state.busy || state.saved) return
            state = state.copy(busy = true, errors = emptyList(), trouble = null)
        }
        changed()
        var outcome: PlantFormOutcome? = null
        var trouble: PlantFormTrouble? = null
        try {
            if (!active.canEdit) trouble = PlantFormTrouble.NotAllowed
            else withContext(Dispatchers.Default) {
                write { _, photos ->
                    val context = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    PlantFormSave.plan(draft, read(), photos, CollectionRole.Editor, context, language == "da", potName)
                        .also { outcome = it }.let { (it as? PlantFormOutcome.Save)?.records.orEmpty() }
                }
                if (outcome is PlantFormOutcome.Save) saved()
            }
            if (outcome == PlantFormOutcome.Gone) trouble = PlantFormTrouble.Gone
        } catch (e: CancellationException) {
            // Whoever asked is gone, so the next one must be able to
            update { it.copy(busy = false) }
            throw e
        } catch (e: Exception) {
            failed(e)
            trouble = PlantFormTrouble.NotSaved
        }
        val errors = (outcome as? PlantFormOutcome.Refused)?.errors.orEmpty()
        val went = trouble == null && errors.isEmpty()
        update { it.copy(busy = false, errors = errors, refused = draft.takeIf { errors.isNotEmpty() }, trouble = trouble, tries = it.tries + if (went) 0 else 1, saved = went) }
    }
}
