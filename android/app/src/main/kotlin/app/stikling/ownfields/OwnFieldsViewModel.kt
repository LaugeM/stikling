package app.stikling.ownfields

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.core.edits.AskFirst
import app.stikling.edits.FormQuestion
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class FieldOutcome(val owner: ActiveRecords, val form: String, val edit: FieldEdit, val error: Exception?,
    val renamed: RawRecord? = null, val origin: String? = null)

/** The view retains drafts. Success and failure here belong to the exact owner and opening of the form. */
internal class OwnFieldsViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()
    var openStore: suspend () -> RecordStore = { app.records.open() }
    var current: () -> ActiveRecords? = { app.sync.state.value.active }
    var notifyWrite: (ActiveRecords) -> Unit = { app.sync.localWrite(it) }
    private var read by mutableStateOf<Pair<ActiveRecords, FieldCatalog>?>(null)
    private var failed by mutableStateOf<ActiveRecords?>(null)
    private var loading: Job? = null
    var writing by mutableStateOf<ActiveRecords?>(null)
        private set
    var outcome by mutableStateOf<FieldOutcome?>(null)
        private set

    val question = FormQuestion()
    fun catalog(owner: ActiveRecords) = read?.takeIf { it.first == owner && owner.canEdit }?.second
    fun rows(owner: ActiveRecords) = catalog(owner)?.rows
    fun failed(owner: ActiveRecords) = failed == owner
    fun clear() { outcome = null; question.clear() }

    private fun open(owner: ActiveRecords) = owner.canEdit && current() == owner

    // In particular, do not bind an old owner to the store that just finished opening.
    private suspend fun session(owner: ActiveRecords, danish: Boolean): OwnFieldsSession {
        if (!open(owner)) throw CancellationException()
        val store = openStore()
        if (!open(owner)) throw CancellationException()
        return OwnFieldsSession(store, owner, danish, { open(owner) })
    }

    fun load(owner: ActiveRecords, danish: Boolean) {
        loading?.cancel()
        if (read?.first != owner) read = null
        failed = null
        if (!open(owner)) return
        loading = viewModelScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) { session(owner, danish).catalog() }
                if (open(owner)) read = owner to rows
            } catch (x: CancellationException) { throw x }
            catch (_: Exception) { if (open(owner)) failed = owner }
        }
    }

    fun save(owner: ActiveRecords, danish: Boolean, form: String, edit: FieldEdit) {
        if (writing != null || !open(owner)) return
        question.opened(form)
        val answers = question.answers
        writing = owner
        outcome = null
        viewModelScope.launch {
            try {
                var renamed: RawRecord? = null
                var origin: String? = null
                withContext(Dispatchers.IO) {
                    // The committed collection still needs sync even if its page has closed.
                    val stored = session(owner, danish).apply(edit, answers, renamed = { renamed = it }, left = { origin = it })
                    if (stored) notifyWrite(owner)
                }
                if (open(owner)) {
                    outcome = FieldOutcome(owner, form, edit, null, renamed, origin)
                    load(owner, danish)
                }
            } catch (x: CancellationException) { throw x }
            catch (x: AskFirst) {
                if (open(owner) && question.form == form) { question.ask(x.question); outcome = FieldOutcome(owner, form, edit, x); load(owner, danish) }
            }
            catch (x: Exception) { if (open(owner)) { outcome = FieldOutcome(owner, form, edit, x); load(owner, danish) } }
            finally { writing = null }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer { OwnFieldsViewModel(checkNotNull(this[APPLICATION_KEY])) } }
    }
}
