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
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.PotGoneException
import app.stikling.core.pots.PotsLibrary
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeletedToAll
import app.stikling.edits.FormQuestion
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The record read for a form in [space], or null when the pot is gone. */
internal class PotRead(val space: RecordSpace, val id: String, val record: RawRecord?)

/**
 * Holds the pot library through a turn of the phone. The reading and writing is in [PotsSession];
 * this connects it to the screen. One save runs at a time, so a second tap does nothing. A new
 * revision of the collection reads again without clearing what is on the screen. The chosen tab is
 * kept on the phone, as the web keeps it in the device's own storage.
 */
internal class PotsViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    var openStore: suspend () -> RecordStore = { app.records.open() }

    private var read by mutableStateOf<Pair<RecordSpace, PotsLibrary>?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private var failedSpaces by mutableStateOf<Set<RecordSpace>>(emptySet())
    private var readFailedSpaces by mutableStateOf<Set<RecordSpace>>(emptySet())

    /** The form that was saved, its id and whether another size was asked for. The screen acts once. */
    var savedForm by mutableStateOf<Pair<String, Boolean>?>(null)
        private set
    /** The pot whose deletion finished. The screen acts once. */
    var removedId by mutableStateOf<String?>(null)
        private set
    private var goneSpaces by mutableStateOf<Set<RecordSpace>>(emptySet())
    private var mergeProblems by mutableStateOf<Map<RecordSpace, List<String>>>(emptyMap())
    /** What was read for a form. The screen acts once. */
    var potRead by mutableStateOf<PotRead?>(null)
        private set

    /** What is asked before the open form can be saved, and what was answered. */
    val question = FormQuestion()

    fun clearSavedForm() { savedForm = null }
    fun clearRemovedId() { removedId = null }
    fun clearPotRead() { potRead = null }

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

    /** Whether a write or form read failed in this collection. The text is chosen by the screen. */
    fun saveError(space: RecordSpace): Boolean = space in failedSpaces

    /** Whether reading a pot's record for its form failed in this collection. */
    fun readError(space: RecordSpace): Boolean = space in readFailedSpaces

    /** Whether the pot whose sheet or form was asked for turned out to be gone. */
    fun goneError(space: RecordSpace): Boolean = space in goneSpaces

    /** What would be wrong with the pot if the form and another device's change were both kept. */
    fun mergeProblem(space: RecordSpace): List<String>? = mergeProblems[space]

    fun clearError() {
        failedSpaces = emptySet()
        readFailedSpaces = emptySet()
        goneSpaces = emptySet()
        mergeProblems = emptyMap()
    }

    private fun clearError(space: RecordSpace) {
        failedSpaces = failedSpaces - space
        readFailedSpaces = readFailedSpaces - space
        goneSpaces = goneSpaces - space
        mergeProblems = mergeProblems - space
    }

    private fun fail(space: RecordSpace) {
        failedSpaces = failedSpaces + space
    }

    private fun failRead(space: RecordSpace) {
        readFailedSpaces = readFailedSpaces + space
    }

    /** Tells the view model that a record read for a form could not be parsed, from the screen. */
    fun reportReadError(space: RecordSpace) {
        failRead(space)
    }

    /** Tells the view model that the pot the screen had open was deleted on another device. */
    fun reportGone(space: RecordSpace) {
        goneSpaces = goneSpaces + space
    }

    /** Reads the stored record for a pot, so a form that edits it opens with the original. */
    fun readPot(view: CollectionView, id: String) {
        clearError(view.space)
        val session = session ?: run {
            failRead(view.space)
            return
        }
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.Default) { session.getPot(id) }
                potRead = PotRead(view.space, id, raw)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                failRead(view.space)
            }
        }
    }

    fun load(view: CollectionView, language: String, generatedName: (LibraryPot) -> String) {
        // A save that ends after a change of collection must not stop the read of the new one
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        val older = loading
        loading = viewModelScope.launch {
            try {
                val current = if (owner != active) {
                    PotsSession(
                        openStore(), active, clock, TimeZone.currentSystemDefault(),
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    ).also {
                        session = it
                        owner = active
                    }
                } else {
                    checkNotNull(session)
                }
                val loaded = withContext(Dispatchers.Default) {
                    current.load(language, savedTab(), null, generatedName)
                }
                if (loaded != null) {
                    read = view.space to loaded
                    failed = false
                } else {
                    // Only an editor can open the library. A role change is a way out, not a failed read.
                    if (read?.first == view.space) read = null
                    failed = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space) == null
            }
        }
        // An older read that ends late would put back what a newer one has replaced. It is stopped after
        // the newer one is known, since a save that waits for it looks for the newer one at once.
        older?.cancel()
    }

    /** The session, after the read that opens it has ended. Null when the store could not be opened. */
    private suspend fun openedSession(): PotsSession? {
        while (session == null) {
            val reading = loading ?: return null
            reading.join()
            // A newer read can have taken its place
            if (reading === loading) break
        }
        return session
    }

    fun save(view: CollectionView, language: String, potId: String, pot: LibraryPot,
             original: RawRecord?, removedPhotos: Set<String>,
             generatedName: (LibraryPot) -> String, anotherSize: Boolean, target: app.stikling.photos.PhotoTarget? = null) {
        if (busy) return
        busy = true
        clearError(view.space)
        viewModelScope.launch {
            try {
                val answers = question.answers
                // A new pot can be typed and saved before the library has been read for the first time
                val session = openedSession()
                if (session == null) {
                    fail(view.space)
                    return@launch
                }
                val removed = withContext(Dispatchers.IO) {
                    session.save(potId, pot, original, removedPhotos, answers, app.photos, target)
                }
                freeDeleted(view, removed)
                question.clear()
                savedForm = potId to anotherSize
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PotGoneException) {
                reportGone(view.space)
            } catch (asked: AskFirst) {
                question.ask(asked.question)
            } catch (wrong: EditsDontFit) {
                question.hide()
                mergeProblems = mergeProblems + (view.space to wrong.reasons.map { it.toString() })
            } catch (error: Exception) {
                log(error)
                fail(view.space)
            } finally {
                busy = false
            }
        }
    }

    private suspend fun freeDeleted(view: CollectionView, photoIds: List<String>) {
        if (photoIds.isEmpty()) return
        // Free the photos only when their record, read again under the lock, is still
        // deleted, so a restore can't lose its only copy. A failure here is only logged.
        withContext(Dispatchers.IO) {
            try {
                val store = app.records.open()
                app.media.withSpaceLock(view.space) {
                    for (photoId in photoIds) {
                        val record = store.findMany(view.space, "photos", listOf(photoId)).singleOrNull()
                        if (record == null || record.data.isDeletedToAll()) {
                            app.media.removePhoto(view.space, photoId)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
            }
        }
    }

    val pictureQuestion = FormQuestion()
    var savedPicture by mutableStateOf<String?>(null)
        private set

    fun openPicture(key: String) {
        savedPicture = null
        pictureQuestion.opened(key)
        pictureQuestion.clear()
        clearError()
    }

    fun savePicture(view: CollectionView, language: String, id: String, photoId: String, key: String,
                    opened: kotlinx.serialization.json.JsonObject, typed: kotlinx.serialization.json.JsonObject,
                    generatedName: (LibraryPot) -> String) {
        if (busy) return
        busy = true
        clearError(view.space)
        val answers = pictureQuestion.answers
        viewModelScope.launch {
            try {
                val current = checkNotNull(openedSession())
                withContext(Dispatchers.IO) { current.pictureFields(id, photoId, opened, typed, answers) }
                savedPicture = key
                load(view, language, generatedName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AskFirst) {
                pictureQuestion.ask(e.question)
            } catch (_: PotGoneException) {
                reportGone(view.space)
                load(view, language, generatedName)
            } catch (e: Exception) {
                log(e)
                fail(view.space)
            } finally { busy = false }
        }
    }

    fun changePhoto(view: CollectionView, language: String, id: String, photoId: String,
                    generatedName: (LibraryPot) -> String, remove: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        clearError(view.space)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (remove) freeDeleted(view, session.removePhoto(id, photoId))
                    else session.cover(id, photoId)
                }
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                fail(view.space)
            } finally {
                busy = false
            }
        }
    }

    fun remove(view: CollectionView, language: String, id: String,
               generatedName: (LibraryPot) -> String) {
        val session = session ?: return
        if (busy) return
        busy = true
        clearError(view.space)
        viewModelScope.launch {
            try {
                val photoIds = withContext(Dispatchers.Default) { session.remove(id) }
                freeDeleted(view, photoIds)
                removedId = id
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                fail(view.space)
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
        clearError(view.space)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.addToShopping(id, generatedFamilyName) }
                load(view, language, generatedName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PotGoneException) {
                goneSpaces = goneSpaces + view.space
                load(view, language, generatedName)
            } catch (error: Exception) {
                log(error)
                fail(view.space)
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
