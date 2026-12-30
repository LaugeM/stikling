package app.stikling.tags

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordStore
import app.stikling.core.tags.TagsPage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface TagNotice {
    data class Saved(val receipt: TagReceipt) : TagNotice
    data class Changed(val spelling: String, val targets: List<String>) : TagNotice
    data object Failed : TagNotice
    data object Gone : TagNotice
}

/** A read, a pending form and its result belong to one account, collection and role. */
internal class TagsViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()
    val syncState get() = app.sync.state
    var openStore: suspend () -> RecordStore = { app.records.open() }
    private var owner by mutableStateOf<ActiveRecords?>(null)
    private var snapshot by mutableStateOf<TagsPage?>(null)
    private var session: TagsSession? = null
    private var reading: Job? = null
    private var requestedOwner: ActiveRecords? = null
    private var requestedLanguage = "en"
    private var failedOwner by mutableStateOf<ActiveRecords?>(null)
    private var outcome by mutableStateOf<Pair<String, TagNotice>?>(null)
    private var writing by mutableStateOf(false)

    fun data(active: ActiveRecords) = snapshot.takeIf { owner == active }
    fun failed(active: ActiveRecords) = failedOwner == active
    fun busy(active: ActiveRecords) = owner == active && writing
    fun notice(active: ActiveRecords, form: String?) = outcome?.takeIf { owner == active && it.first == form }?.second
    fun clear() { outcome = null }

    fun load(active: ActiveRecords, language: String) {
        reading?.cancel()
        if (requestedOwner != active || !active.canEdit) {
            // A committed write must still notify sync even if its form has gone away.
            writing = false
            outcome = null
            failedOwner = null
            owner = null
            session = null
            snapshot = null
        }
        requestedOwner = active
        requestedLanguage = language
        fun current() = app.sync.state.value.active == active && active.canEdit
        if (!current()) return
        reading = viewModelScope.launch {
            try {
                val currentSession = session ?: run {
                    val store = openStore()
                    if (!current()) return@launch
                    TagsSession(store, active, isCurrent = ::current, saved = { app.sync.localWrite(active) },
                        queueRename = { rename, at -> app.pageRenames.add(active.space, rename, at) }).also {
                        session = it
                        owner = active
                    }
                }
                val loaded = withContext(Dispatchers.Default) { currentSession.load(language) }
                if (current()) {
                    snapshot = loaded
                    failedOwner = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) failedOwner = active
            }
        }
    }

    fun save(active: ActiveRecords, form: String, from: String?, name: String, selected: Set<String>, language: String,
             targets: List<String>) {
        val currentSession = session ?: return
        fun current() = session === currentSession && owner == active && app.sync.state.value.active == active && active.canEdit
        if (writing || !current()) return
        writing = true
        outcome = null
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { currentSession.save(from, name, selected, language, targets) }
                if (current()) {
                    outcome = form to TagNotice.Saved(result)
                    load(active, requestedLanguage)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TagChanged) {
                if (current()) {
                    outcome = form to TagNotice.Changed(e.spelling, e.targets)
                    load(active, requestedLanguage)
                }
            } catch (_: TagSelectionGone) {
                if (current()) {
                    outcome = form to TagNotice.Gone
                    load(active, requestedLanguage)
                }
            } catch (_: Exception) {
                if (current()) outcome = form to TagNotice.Failed
            } finally {
                if (session === currentSession) writing = false
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer { TagsViewModel(checkNotNull(this[APPLICATION_KEY])) } }
    }
}
