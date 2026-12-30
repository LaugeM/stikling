package app.stikling.round

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordStore
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

/**
 * One visit to Just one plant. It loads once, when it is made, and a visit opened again is a new view model. The work
 * is in [OnePlantSession]; this connects it to the screen and the log.
 */
internal class OnePlantViewModel(
    application: Application,
    clock: Clock = Clock.System,
    active: ActiveRecords? = null,
    savedState: SavedStateHandle = SavedStateHandle(),
    /** A test holds the reading back with this. */
    openStore: suspend () -> RecordStore = { (application as StiklingApplication).records.open() },
) : AndroidViewModel(application), OnePlantActions {
    private val mutableState = MutableStateFlow<OnePlantUi>(OnePlantUi.Loading)
    val state: StateFlow<OnePlantUi> = mutableState.asStateFlow()

    private val builder = OnePlantUiBuilder(application.resources)

    @Volatile
    private var session: OnePlantSession? = null

    private val earlier = savedState.get<Bundle>(SAVED)
    private val earlierVisit = earlier?.getString("visit")?.let { Json.decodeFromString<OnePlantVisit>(it) }

    val draft = OnePlantDraft().apply {
        note = earlier?.getString("note")?.let { Json.decodeFromString<OnePlantNote>(it) }
        open = earlier?.getBoolean("open") == true
        left = earlier?.getString("left")
    }

    /** What an earlier visit to the plant's own page left behind. It isn't said again here. */
    val earlierPhotos = if (earlier != null) null
                        else getApplication<StiklingApplication>().photos.state.value.button?.id

    /** The result last shown with its own plant, so it isn't repeated with the next one. */
    var toldPhotos: String? = null

    init {
        savedState.setSavedStateProvider(SAVED) {
            Bundle().apply {
                putString("visit", (session?.visit() ?: earlierVisit)?.let { Json.encodeToString(it) })
                putString("note", draft.note?.let { Json.encodeToString(it) })
                putBoolean("open", draft.open)
                putString("left", draft.left)
            }
        }
        val app = getApplication<StiklingApplication>()
        val language = app.resources.getString(R.string.today_language)
        viewModelScope.launch {
            try {
                val owner = active ?: app.sync.active()
                check(owner.canLog)
                val one = OnePlantSession(
                    openStore(), clock, TimeZone::currentSystemDefault, language,
                    failed = ::log, changed = ::publish,
                    active = owner, isCurrent = { app.sync.state.value.active == owner },
                    saved = { app.sync.localWrite(owner) }, earlier = earlierVisit, kept = app.readRecords,
                )
                session = one
                val opened = app.collectionView.value
                one.load()
                launch {
                    app.collectionView.dropWhile { it == opened }.collect { if (it.space == owner.space) one.refreshPhoto() }
                }
                app.photos.state.map { it.button }.distinctUntilChanged().collect {
                    val target = it?.target ?: return@collect
                    if (it.added > 0 && target.space == owner.space && target.id == one.snapshot.plant?.id) one.refreshPhoto()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                mutableState.value = OnePlantUi.Failed(e.javaClass.name)
            }
        }
    }

    // Changes come from the thread that made them, so the newest snapshot is built and set one at a time
    @Synchronized
    private fun publish() {
        val one = session ?: return
        mutableState.value = builder.build(one.snapshot)
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e(TAG, "Just one plant failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }

    // Each answer starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    private fun answer(action: suspend OnePlantSession.() -> Unit) {
        val one = session ?: return
        viewModelScope.launch { one.action() }
    }

    override fun addNote(note: OnePlantNote) = answer {
        if (addNote(note)) draft.saved(note.id)
    }

    override fun lookedOver() = answer { lookedOver() }

    override fun water() = answer { water() }

    fun refreshIfNewDay() = answer { refreshIfNewDay() }

    override fun oneMore() = answer { oneMore() }

    companion object {
        private const val TAG = "OnePlantViewModel"
        private const val SAVED = "one-plant"

        fun factory(active: ActiveRecords): ViewModelProvider.Factory = viewModelFactory {
            initializer { OnePlantViewModel(checkNotNull(this[APPLICATION_KEY]), active = active, savedState = createSavedStateHandle()) }
        }
    }
}
