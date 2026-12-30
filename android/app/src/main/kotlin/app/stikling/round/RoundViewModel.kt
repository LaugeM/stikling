package app.stikling.round

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/**
 * One visit to the watering round. It loads once, when it is made, and a round opened again is a new view model.
 * The work is in [RoundSession]; this connects it to the screen and the log.
 */
internal class RoundViewModel(
    application: Application,
    request: RoundRequest,
    clock: Clock = Clock.System,
    active: ActiveRecords? = null,
    earlier: Bundle? = null,
) : AndroidViewModel(application), RoundActions {
    private val mutableState = MutableStateFlow<RoundUi>(RoundUi.Loading)
    val state: StateFlow<RoundUi> = mutableState.asStateFlow()

    private val builder: RoundUiBuilder

    @Volatile
    private var session: RoundSession? = null

    val snapshot get() = session?.snapshot
    val finishedBeforeRestore = earlier?.getBoolean("done") == true

    init {
        val app = getApplication<StiklingApplication>()
        val language = app.resources.getString(R.string.today_language)
        builder = RoundUiBuilder(app.resources, language, request)
        if (!finishedBeforeRestore) viewModelScope.launch {
            try {
                val owner = active ?: app.sync.active()
                check(owner.canLog)
                val store = app.records.open()
                val preferences = app.getSharedPreferences("round", Context.MODE_PRIVATE)
                val round = RoundSession(
                    store, request, clock, TimeZone::currentSystemDefault, language,
                    failed = ::log, changed = ::publish,
                    active = owner, isCurrent = { app.sync.state.value.active == owner },
                    saved = { app.sync.localWrite(owner) }, kept = app.readRecords,
                    handDay = { preferences.getString(HAND_DAY, null) },
                    saveHandDay = { day -> preferences.edit { putString(HAND_DAY, day) } },
                )
                session = round
                round.load(
                    keep = earlier?.getString("card"),
                    visit = earlier?.let {
                        RoundProgress(it.getString("day"), it.getBoolean("skipped"), it.getStringArrayList("order"))
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                mutableState.value = builder.build(RoundSnapshot(phase = RoundPhase.Failed, failure = e.javaClass.name))
            }
        }
    }

    // Changes come from the thread that made them, so the newest snapshot is built and set one at a time
    @Synchronized
    private fun publish() {
        val round = session ?: return
        mutableState.value = builder.build(round.snapshot)
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e(TAG, "The round failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }

    // Each answer starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    private fun answer(action: suspend RoundSession.() -> Unit) {
        val round = session ?: return
        viewModelScope.launch { round.action() }
    }

    override fun reading(value: Int) = answer { reading(value) }

    override fun water() = answer { water() }

    override fun lookedOver() = answer { lookedOver() }

    fun photosAdded(id: String) = answer { photosAdded(id) }
    fun refreshIfNewDay() = answer { refreshIfNewDay() }

    override fun skip() = answer { skip() }

    override fun back() = answer { back() }

    override fun leaveOutHand(on: Boolean) = answer { leaveOutHand(on) }

    override fun goThroughSkipped() = answer { goThroughSkipped() }

    companion object {
        private const val HAND_DAY = "round-leave-out-hand"
        private const val TAG = "RoundViewModel"

        fun factory(request: RoundRequest, active: ActiveRecords, saved: Bundle?): ViewModelProvider.Factory = viewModelFactory {
            initializer { RoundViewModel(checkNotNull(this[APPLICATION_KEY]), request, active = active, earlier = saved) }
        }
    }
}
