package app.stikling.round

import android.app.Application
import android.util.Log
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
 * One visit to Just one plant. It loads once, when it is made, and a visit opened again is a new view model. The work
 * is in [OnePlantSession]; this connects it to the screen and the log.
 */
internal class OnePlantViewModel(
    application: Application,
    clock: Clock = Clock.System,
    active: ActiveRecords? = null,
) : AndroidViewModel(application), OnePlantActions {
    private val mutableState = MutableStateFlow<OnePlantUi>(OnePlantUi.Loading)
    val state: StateFlow<OnePlantUi> = mutableState.asStateFlow()

    private val builder = OnePlantUiBuilder(application.resources)

    @Volatile
    private var session: OnePlantSession? = null

    init {
        val app = getApplication<StiklingApplication>()
        val language = app.resources.getString(R.string.today_language)
        viewModelScope.launch {
            try {
                val owner = active ?: app.sync.active()
                check(owner.canLog)
                val one = OnePlantSession(
                    app.records.open(), clock, TimeZone::currentSystemDefault, language,
                    failed = ::log, changed = ::publish,
                    active = owner, isCurrent = { app.sync.state.value.active == owner },
                    saved = { app.sync.localWrite(owner) }, kept = app.readRecords,
                )
                session = one
                one.load()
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

    override fun lookedOver() = answer { lookedOver() }

    override fun water() = answer { water() }

    override fun oneMore() = answer { oneMore() }

    companion object {
        private const val TAG = "OnePlantViewModel"

        fun factory(active: ActiveRecords): ViewModelProvider.Factory = viewModelFactory {
            initializer { OnePlantViewModel(checkNotNull(this[APPLICATION_KEY]), active = active) }
        }
    }
}
