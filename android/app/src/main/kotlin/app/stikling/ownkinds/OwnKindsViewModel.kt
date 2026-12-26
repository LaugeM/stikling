package app.stikling.ownkinds

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.care.CareKind
import app.stikling.core.edits.AskFirst
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.edits.FormQuestion
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** What a save or remove ended as, for the sheet that asked for it. */
internal sealed interface OwnKindsResult {
    data object Saved : OwnKindsResult
    data class CareSaved(val changedEntries: Int, val entryCount: Int, val countsAsChanged: Boolean, val alsoChange: Boolean) : OwnKindsResult
    data class AlreadyExists(val existingName: String) : OwnKindsResult
    data class NameTaken(val existingName: String) : OwnKindsResult
    data class BuiltInName(val name: String) : OwnKindsResult
    data object NewerVersion : OwnKindsResult
    data object Gone : OwnKindsResult
    data object Failed : OwnKindsResult
}

/**
 * Holds the own kinds through a turn of the phone. The reading and writing is in
 * [OwnKindsSession]; this connects it to the screens. One save runs at a time, so a second tap
 * does nothing. A new revision of the collection reads again without clearing what is on the
 * screen or touching an open sheet.
 */
internal class OwnKindsViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    var openStore: suspend () -> RecordStore = { app.records.open() }

    private var read by mutableStateOf<Pair<RecordSpace, OwnKindsData>?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var result by mutableStateOf<OwnKindsResult?>(null)
        private set

    private var session: OwnKindsSession? = null
    private var owner: ActiveRecords? = null
    private var sessionDanish: Boolean? = null
    private var loading: Job? = null

    /** The last data read from [space], kept while a new read is under way. Never another collection's. */
    fun data(space: RecordSpace): OwnKindsData? = read?.takeIf { it.first == space }?.second

    /** What is asked before the open sheet can be saved, and what was answered. */
    val question = FormQuestion()

    /** Forgets the last result, when a sheet is opened again. */
    fun clearResult() {
        result = null
        question.clear()
    }

    fun load(view: CollectionView, danish: Boolean) {
        // A save that ends after a change of collection must not stop the read of the new one
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                val current = if (owner != active || sessionDanish != danish) {
                    // Another collection's saved line must not show here, and the session sorts in the new language
                    if (owner != active) result = null
                    OwnKindsSession(
                        openStore(), active, clock, TimeZone.currentSystemDefault(), danish,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    ).also {
                        // Only now: a newer load can cancel this one while the store is opening
                        session = it
                        owner = active
                        sessionDanish = danish
                    }
                } else {
                    checkNotNull(session)
                }
                val loaded = withContext(Dispatchers.Default) { current.load() }
                read = view.space to loaded
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space) == null
            }
        }
    }

    fun addCare(view: CollectionView, name: String, countsAs: CareKind?, onHistory: Boolean, danish: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        result = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.addCare(name, countsAs, onHistory) }
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: KindAlreadyExistsException) {
                result = OwnKindsResult.AlreadyExists(e.existingName)
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                busy = false
            }
        }
    }

    fun saveCare(
        view: CollectionView,
        id: String,
        name: String,
        originalName: String,
        countsAsCode: Int?,
        originalCountsAsCode: Int?,
        onHistory: Boolean,
        originalOnHistory: Boolean,
        alsoChange: Boolean,
        danish: Boolean,
        /** The kind as it was when the sheet opened. */
        row: String?,
    ) {
        val session = session ?: return
        if (busy) return
        busy = true
        val answers = question.answers
        result = null
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.Default) {
                    session.saveCare(id, name, originalName, countsAsCode, originalCountsAsCode,
                        onHistory, originalOnHistory, alsoChange,
                        row?.let { RawRecord.read(view.space, RecordKinds.ownCareKinds.name, it) }, answers)
                }
                result = OwnKindsResult.CareSaved(saved.changedEntries, saved.entryCount, saved.countsAsChanged, saved.alsoChange)
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (asked: AskFirst) {
                question.ask(asked.question)
                load(view, danish)
            } catch (_: KindGoneException) {
                result = OwnKindsResult.Gone
            } catch (e: KindNameTakenException) {
                result = OwnKindsResult.NameTaken(e.existingName)
            } catch (_: KindNewerVersionException) {
                result = OwnKindsResult.NewerVersion
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                // Something else is wrong, or it is saved
                if (result != null) question.hide()
                busy = false
            }
        }
    }

    fun removeCare(view: CollectionView, id: String, danish: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        result = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.removeCare(id) }
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: KindGoneException) {
                // Gone already counts as removed
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                busy = false
            }
        }
    }

    fun addMeasure(view: CollectionView, name: String, isLength: Boolean, danish: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        result = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.addMeasure(name, isLength) }
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: KindAlreadyExistsException) {
                result = OwnKindsResult.AlreadyExists(e.existingName)
            } catch (e: KindBuiltInException) {
                result = OwnKindsResult.BuiltInName(e.name)
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                busy = false
            }
        }
    }

    fun renameMeasure(view: CollectionView, id: String, name: String, originalName: String, danish: Boolean, row: String?) {
        val session = session ?: return
        if (busy) return
        busy = true
        val answers = question.answers
        result = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    session.renameMeasure(id, name, originalName, row?.let { RawRecord.read(view.space, RecordKinds.ownMeasureKinds.name, it) }, answers)
                }
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (asked: AskFirst) {
                question.ask(asked.question)
                load(view, danish)
            } catch (_: KindGoneException) {
                result = OwnKindsResult.Gone
            } catch (e: KindNameTakenException) {
                result = OwnKindsResult.NameTaken(e.existingName)
            } catch (e: KindBuiltInException) {
                result = OwnKindsResult.BuiltInName(e.name)
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                // Something else is wrong, or it is saved
                if (result != null) question.hide()
                busy = false
            }
        }
    }

    fun removeMeasure(view: CollectionView, id: String, danish: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        result = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.removeMeasure(id) }
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: KindGoneException) {
                // Gone already counts as removed
                result = OwnKindsResult.Saved
                load(view, danish)
            } catch (error: Exception) {
                log(error)
                result = OwnKindsResult.Failed
            } finally {
                busy = false
            }
        }
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("OwnKinds", "A kind failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { OwnKindsViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
