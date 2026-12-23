package app.stikling.plantform

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.names.PlantDictionary
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.photos.PhotoTarget
import app.stikling.propagations.potName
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
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException

/** Keeps the form for one plant while the phone is turned. The work is in [PlantFormSession]. */
internal class PlantFormViewModel(
    private val app: StiklingApplication,
    private val subject: PlantFormSubject,
    private val active: ActiveRecords,
    private val language: String,
    private val clock: Clock = Clock.System,
) : ViewModel() {
    private val zone = TimeZone.currentSystemDefault()
    private val mutableState = MutableStateFlow(PlantFormState(clock.now().toLocalDateTime(zone).date))
    val state: StateFlow<PlantFormState> = mutableState.asStateFlow()

    /** Where a new plant's photos wait until it is saved. */
    val photos = if (subject.isNew) PhotoTarget(active.space, SubjectType.Plant, subject.id, draft = true) else null

    private var session: PlantFormSession? = null
    private var loading: Job? = null
    private var dictionary: PlantDictionary? = null

    /** Reads what the form offers, for a new revision of the collection or after an error. */
    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                session().load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                if (session == null) mutableState.value = mutableState.value.copy(phase = PlantFormPhase.Failed)
            }
        }
    }

    // A save starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    fun save(draft: PlantFormDraft) {
        val form = session ?: return
        viewModelScope.launch { form.save(draft) }
    }

    private suspend fun session(): PlantFormSession {
        session?.let { return it }
        val store = app.records.open()
        val isCurrent = { app.sync.state.value.active == active }
        val pot = { pot: app.stikling.core.propagations.PotChoice -> potName(pot, inches = false, app.resources) }
        val made = if (photos == null) PlantFormSession(store, clock, zone, language, subject, active, isCurrent,
            { app.sync.localWrite(active) }, pot, ::names, changed = ::publish, failed = ::log)
        else PlantFormSession(store, clock, zone, language, subject, active, isCurrent, { app.sync.localWrite(active) }, pot, ::names,
            { plan -> app.photos.saveWith(photos, active, plan) }, ::publish, ::log)
        return made.also { session = it }
    }

    private suspend fun names(): PlantDictionary = dictionary ?: readPlantNames(app, ::log).also { dictionary = it }

    // Changes come from the thread that made them, so the newest state is set one at a time
    @Synchronized
    private fun publish() {
        mutableState.value = session?.state ?: return
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("PlantForm", "The plant form failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }
}

/** The names the app comes with. Without them the forms still suggest the collection's own. */
internal suspend fun readPlantNames(context: Context, failed: (Exception) -> Unit): PlantDictionary = withContext(Dispatchers.IO) {
    try {
        PlantDictionary.read(context.assets.open("plant-names.json").bufferedReader().use { it.readText() })
    } catch (e: IOException) {
        failed(e)
        PlantDictionary.Empty
    } catch (e: SerializationException) {
        failed(e)
        PlantDictionary.Empty
    }
}
