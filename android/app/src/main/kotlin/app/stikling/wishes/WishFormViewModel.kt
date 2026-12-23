package app.stikling.wishes

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.names.PlantDictionary
import app.stikling.core.wishes.WishFallbacks
import app.stikling.photos.PhotoTarget
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.SerializationException

/** Keeps the form for one wish while the phone is turned. The work is in [WishFormSession]. */
internal class WishFormViewModel(
    private val app: StiklingApplication,
    private val subject: WishFormSubject,
    /** New each time a form is opened, and saved with the screen. */
    formId: String,
    private val active: ActiveRecords,
    private val language: String,
    private val fallbacks: WishFallbacks,
    private val clock: Clock = Clock.System,
) : ViewModel() {
    private val zone = TimeZone.currentSystemDefault()
    private val mutableState = MutableStateFlow(WishFormState())
    val state: StateFlow<WishFormState> = mutableState.asStateFlow()

    /**
     * Where the new photos wait until the wish is saved. They wait for this opening of the form and not for the wish, so
     * one that comes in after the form was left is dropped without taking those of the next opening with it.
     */
    val photos = PhotoTarget(active.space, SubjectType.Wish, formId, draft = true)

    private var session: WishFormSession? = null
    private var loading: Job? = null
    private var dictionary: PlantDictionary? = null

    /** Reads what the form offers, for a new revision of the collection or after an error. */
    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                session().load(fallbacks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                if (session == null) mutableState.value = mutableState.value.copy(phase = WishFormPhase.Failed)
            }
        }
    }

    // A save starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    fun save(draft: WishFormDraft) {
        val session = session ?: return
        viewModelScope.launch { session.save(draft) }
    }

    fun delete() {
        val session = session ?: return
        viewModelScope.launch { session.delete() }
    }

    private suspend fun session(): WishFormSession {
        session?.let { return it }
        val store = app.records.open()
        val isCurrent = { app.sync.state.value.active == active }
        val made = WishFormSession(
            store, clock, zone, language, subject, active, isCurrent,
            { app.sync.localWrite(active) },
            dictionary = ::names,
            write = { plan -> app.photos.saveWith(photos, active, plan) },
            dropPhotos = { app.photos.drop(photos) },
            changed = ::publish, failed = ::log,
        )
        return made.also { session = it }
    }

    private suspend fun names(): PlantDictionary = dictionary ?: withContext(Dispatchers.IO) {
        try {
            PlantDictionary.read(app.assets.open("plant-names.json").bufferedReader().use { it.readText() })
        } catch (e: IOException) {
            log(e)
            PlantDictionary.Empty
        } catch (e: SerializationException) {
            log(e)
            PlantDictionary.Empty
        }
    }.also { dictionary = it }

    // Changes come from the thread that made them, so the newest state is set one at a time
    @Synchronized
    private fun publish() {
        mutableState.value = session?.state ?: return
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("WishForm", "The wish form failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }
}
