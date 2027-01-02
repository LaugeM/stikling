package app.stikling.plantform

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.FormDraft
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.edits.FormQuestion
import app.stikling.photos.PhotoTarget
import app.stikling.propagations.potName
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

/** What a form's session needs from the app around it. */
internal class FormTools(
    val store: RecordStore, val clock: Clock, val zone: TimeZone, val isCurrent: () -> Boolean, val saved: () -> Unit,
    val potName: (PotChoice) -> String, val dictionary: suspend () -> PlantDictionary,
    val searchIndex: suspend (PlantDictionary) -> NameSearchIndex, val write: FormWrite?,
    val changed: () -> Unit, val failed: (Exception) -> Unit,
)

/** Keeps a form while the phone is turned. The work is in its [FormSession]. */
internal abstract class FormViewModel<D : FormDraft<D>>(
    private val app: StiklingApplication,
    private val subject: PlantFormSubject,
    formId: String,
    private val active: ActiveRecords,
    type: SubjectType,
    private val language: String,
) : ViewModel() {
    private val clock: Clock = Clock.System
    private val zone = TimeZone.currentSystemDefault()
    private val mutableState = MutableStateFlow(FormState<D>(clock.now().toLocalDateTime(zone).date))
    val state: StateFlow<FormState<D>> = mutableState.asStateFlow()

    /**
     * Where photos wait until the form is saved. For something that is stored already they wait for this opening of the
     * form, so leaving it doesn't also drop those of the next one.
     */
    val photos = PhotoTarget(active.space, type, if (subject.isNew) subject.id else formId, draft = true)

    /** The form of something stored only takes the photo its name was found from. */
    val addsPhotos = subject.isNew
    /** A new plant whose photos come before the rest of the form, as on the web when it starts from old photos. */
    val startsFromPhotos = subject.startsFromPhotos
    val offeredInbox = subject.inbox
    private var savingInbox: Set<String> = emptySet()

    /** What is asked when the record was changed or deleted while the form was open. */
    val question = FormQuestion()

    private var session: FormSession<D>? = null
    private var loading: Job? = null

    protected abstract fun session(tools: FormTools): FormSession<D>

    /** Reads what the form offers, for a new revision of the collection or after an error. See [FormSession] for [kept]. */
    fun refresh(kept: JsonObject?) {
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                session().load(kept)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                if (session == null) mutableState.value = mutableState.value.copy(phase = PlantFormPhase.Failed)
            }
        }
    }

    fun keepEditingWish() { session?.keepEditingWish() }

    // A save starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    fun save(draft: D, inboxIds: Set<String> = emptySet(), offeredWishId: String? = null) {
        val form = session ?: return
        if (form.state.busy || form.state.saved) return
        // Preserve the exact submission across the asynchronous transaction, never a later UI selection.
        savingInbox = if (draft.isNew) inboxIds.intersect(offeredInbox.toSet()) else emptySet()
        viewModelScope.launch {
            form.save(draft, question.answers, offeredWishId)
            val state = form.state
            when {
                state.question != null -> question.ask(state.question)
                state.saved -> question.clear()
                state.errors.isNotEmpty() -> question.hide()
            }
        }
    }

    private suspend fun session(): FormSession<D> {
        session?.let { return it }
        val tools = FormTools(app.records.open(), clock, zone, { app.sync.state.value.active == active }, { app.sync.localWrite(active) },
            { pot -> potName(pot, inches = false, app.resources) }, app.names::dictionary, { app.names.searchIndex(language) },
            ::saveWithPhotos, ::publish, ::log)
        return session(tools).also { session = it }
    }

    private suspend fun saveWithPhotos(plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) =
        app.photos.saveWith(photos, active, savedAs = subject.id, inboxIds = savingInbox, plan = plan)

    // Changes come from the thread that made them, so the newest state is set one at a time
    @Synchronized
    private fun publish() {
        mutableState.value = session?.state ?: return
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("PlantForm", "A form failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }
}

internal class PlantFormViewModel(app: StiklingApplication, private val subject: PlantFormSubject, formId: String, private val active: ActiveRecords, private val language: String) :
    FormViewModel<PlantFormDraft>(app, subject, formId, active, SubjectType.Plant, language) {
    override fun session(tools: FormTools) = with(tools) {
        PlantFormSession(store, clock, zone, language, subject, active, isCurrent, saved, potName, dictionary, write, changed, failed,
            searchIndex = searchIndex)
    }
}
