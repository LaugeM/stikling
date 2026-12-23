package app.stikling.pots

import android.app.Application
import android.content.Context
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
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.PotsLibrary
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/**
 * Holds the pot library through a turn of the phone. The reading and writing is in [PotsSession];
 * this connects it to the screen. One save runs at a time, so a second tap does nothing. A new
 * revision of the collection reads again without clearing what is on the screen. The chosen tab is
 * kept on the phone, as the web keeps it in the device's own storage.
 */
internal class PotsViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System

    private var read by mutableStateOf<Pair<RecordSpace, PotsLibrary>?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var saveError by mutableStateOf<String?>(null)
        private set

    private var session: PotsSession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null

    private val preferences = application.getSharedPreferences("pots", Context.MODE_PRIVATE)

    /** The last data read from [space], kept while a new read is under way. Never another collection's. */
    fun data(space: RecordSpace): PotsLibrary? = read?.takeIf { it.first == space }?.second

    /** The tab kept on the phone, or null when none was chosen yet. */
    fun savedTab(): String? = preferences.getString("tab", null)

    fun saveTab(kind: String) {
        preferences.edit().putString("tab", kind).apply()
    }

    fun clearError() {
        saveError = null
    }

    /** Reads the stored record for a pot, so a form that edits it opens with the original. */
    fun readPot(id: String, done: (RawRecord?) -> Unit) {
        val session = session ?: return
        viewModelScope.launch {
            val raw = withContext(Dispatchers.Default) { session.getPot(id) }
            done(raw)
        }
    }

    fun load(view: CollectionView, language: String, generatedName: (LibraryPot) -> String) {
        // A save that ends after a change of collection must not stop the read of the new one
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    owner = active
                    session = PotsSession(
                        app.records.open(), active, clock, TimeZone.currentSystemDefault(),
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    )
                }
                val loaded = withContext(Dispatchers.Default) {
                    session!!.load(language, savedTab(), null, generatedName)
                }
                if (loaded != null) {
                    read = view.space to loaded
                    failed = false
                } else {
                    failed = data(view.space) == null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space) == null
            }
        }
    }

    fun save(view: CollectionView, language: String, potId: String, pot: LibraryPot,
             original: RawRecord?, removedPhotos: Set<String>,
             generatedName: (LibraryPot) -> String, done: () -> Unit) {
        val session = session ?: return
        if (busy) return
        busy = true
        saveError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.save(potId, pot, original, removedPhotos) }
                done()
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                saveError = error.message ?: error.javaClass.name
            } finally {
                busy = false
            }
        }
    }

    fun remove(view: CollectionView, language: String, id: String,
               generatedName: (LibraryPot) -> String, done: (List<String>) -> Unit) {
        val session = session ?: return
        if (busy) return
        busy = true
        saveError = null
        viewModelScope.launch {
            try {
                val photoIds = withContext(Dispatchers.Default) { session.remove(id) }
                done(photoIds)
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                saveError = error.message ?: error.javaClass.name
            } finally {
                busy = false
            }
        }
    }

    fun addToShopping(view: CollectionView, language: String, id: String,
                      generatedFamilyName: (RawRecord) -> String,
                      generatedName: (LibraryPot) -> String) {
        val session = session ?: return
        if (busy) return
        busy = true
        saveError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.addToShopping(id, generatedFamilyName) }
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                saveError = error.message ?: error.javaClass.name
            } finally {
                busy = false
            }
        }
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Pots", "A pot failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { PotsViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
