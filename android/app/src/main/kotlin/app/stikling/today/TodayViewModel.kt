package app.stikling.today

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.AccountState
import app.stikling.account.Accounts
import app.stikling.core.storage.MainSpaces
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Loads the Today tab. The screen calls [refresh] each time it comes to the front, and keeps
 * showing what it had until the new [state] is ready.
 */
class TodayViewModel internal constructor(
    application: Application,
    private val clock: Clock = Clock.System,
    accountState: StateFlow<AccountState> = Accounts.session(application).state,
) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow<TodayUi>(TodayUi.Loading)

    // Signing in or out under More changes the reminder without another read of the collection.
    val state: StateFlow<TodayUi> = mutableState.combine(accountState) { ui, account ->
        if (ui is TodayUi.Ready && account != AccountState.SignedOut) ui.copy(backup = null) else ui
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TodayUi.Loading)

    private var loading: Job? = null

    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val app = getApplication<StiklingApplication>()
            val language = app.resources.getString(R.string.today_language)
            val builder = TodayUiBuilder(app.resources, language)
            val zone = TimeZone.currentSystemDefault()
            val now = clock.now()
            val today = now.toLocalDateTime(zone).date
            val result = try {
                val store = app.records.open()
                withContext(Dispatchers.Default) {
                    val data = TodayLoader(store, MainSpaces.person).load(MainSpaces.collection, today, zone)
                    ensureActive()
                    builder.build(data, TodaySections.forDay(data, today, zone, now, language))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the type and where it was thrown: a message can quote a record.
                Log.e(TAG, "Today could not be read: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
                TodayUi.Failed(builder.date(today), e.javaClass.name)
            }
            mutableState.value = result
        }
    }

    companion object {
        private const val TAG = "TodayViewModel"

        val Factory = viewModelFactory {
            initializer { TodayViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
