package app.stikling.today

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.away.AwaySession
import app.stikling.careintervals.DoneCareAction
import app.stikling.careintervals.TodayCareSession
import app.stikling.careintervals.TodayCareState
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.dataAsRead
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Loads the Today tab. The screen calls [refresh] each time it comes to the front, and keeps
 * showing what it had until the new [state] is ready.
 */
class TodayViewModel(
    application: Application,
    private val clock: Clock = Clock.System,
    /** What "I'm back" and the answers to a note that came back write to. */
    private val awayStore: suspend () -> RecordStore = { (application as StiklingApplication).records.open() },
) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow<TodayUi>(TodayUi.Loading)
    val state: StateFlow<TodayUi> = mutableState.asStateFlow()

    private val mutableCareState = MutableStateFlow(TodayCareState())
    internal val careState: StateFlow<TodayCareState> = mutableCareState.asStateFlow()

    private val mutableAwayState = MutableStateFlow(TodayAwayState())
    internal val awayState: StateFlow<TodayAwayState> = mutableAwayState.asStateFlow()
    private val mutableComingBackState = MutableStateFlow(TodayComingBackState())
    internal val comingBackState: StateFlow<TodayComingBackState> = mutableComingBackState.asStateFlow()

    /** The stretch Today showed at the latest "I'm back". */
    private var askedAbout: AwayUi? = null

    private val careSession = TodayCareSession(
        openStore = { getApplication<StiklingApplication>().records.open() },
        clock = clock,
        failed = { e -> Log.e(TAG, "Care interval action failed: ${e.javaClass.name}") },
    )

    private var loading: Job? = null
    private var lastActive: ActiveRecords? = null
    /** The day the latest refresh reads for. */
    private var refreshedOn: LocalDate? = null

    internal fun refresh(active: ActiveRecords? = null) {
        val zone = TimeZone.currentSystemDefault()
        val now = clock.now()
        val today = now.toLocalDateTime(zone).date
        // Remembered where the work begins, not after the reading, so two calls close together do not read twice
        refreshedOn = today
        loading?.cancel()
        // That a note was gone is said until the page is read the next time
        if (mutableComingBackState.value.gone) mutableComingBackState.value = TodayComingBackState()
        loading = viewModelScope.launch {
            val app = getApplication<StiklingApplication>()
            val language = app.resources.getString(R.string.today_language)
            val builder = TodayUiBuilder(app.resources, language)
            val result = try {
                val owner = active ?: app.sync.active()
                lastActive = owner
                careSession.resetIfChanged(owner, today)
                val store = app.records.open()
                withContext(Dispatchers.Default) {
                    careSession.pruneDeleted { ids ->
                        store.findMany(owner.space, RecordKinds.careLogs.name, ids)
                            .filter { it.dataAsRead()["deletedAt"].let { v -> v == null || v is JsonNull } }
                            .mapTo(mutableSetOf()) { it.key.id }
                    }
                    mutableCareState.value = careSession.snapshot()
                    val built = builder.load(store, owner, zone, now, app.backupDays.read(owner.space), app.readRecords)
                    if (built is TodayUi.Ready) {
                        careSession.mergeInto(
                            built,
                            app.resources.getString(R.string.today_care),
                            app.resources.getString(R.string.today_coming_up),
                        )
                    } else built
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the type and where it was thrown: a message can quote a record.
                Log.e(TAG, "Today could not be read: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
                TodayUi.Failed(builder.date(today), e.javaClass.name)
            }
            mutableState.value = result
            // A failure says nothing about a stretch that has since changed or ended
            if (result is TodayUi.Ready && result.away != askedAbout && mutableAwayState.value.failed) {
                mutableAwayState.value = mutableAwayState.value.copy(failed = false)
            }
        }
    }

    /** Reads again only when the day has moved on since the latest refresh, and nothing before the first one. */
    internal fun refreshIfNewDay(active: ActiveRecords) {
        val today = clock.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val read = refreshedOn
        if (read != null && read != today) refresh(active)
    }

    internal fun imBack(active: ActiveRecords) {
        if (mutableAwayState.value.busy) return
        askedAbout = (mutableState.value as? TodayUi.Ready)?.away
        mutableAwayState.value = TodayAwayState(busy = true)
        viewModelScope.launch {
            val app = getApplication<StiklingApplication>()
            try {
                withContext(Dispatchers.Default) {
                    val zone = TimeZone.currentSystemDefault()
                    AwaySession(
                        awayStore(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    ).imBack()
                }
                if (app.sync.state.value.active == active) {
                    mutableAwayState.value = TodayAwayState()
                    refresh(active)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The screen gets words of its own, never an exception's text.
                Log.e(TAG, "I'm back failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
                if (app.sync.state.value.active == active) {
                    mutableAwayState.value = TodayAwayState(failed = true)
                }
            } finally {
                if (mutableAwayState.value.busy) {
                    mutableAwayState.value = mutableAwayState.value.copy(busy = false)
                }
            }
        }
    }

    /** Done or "Again next year" on a note that came back. */
    internal fun answerComingBack(active: ActiveRecords, note: ComingBackUi, again: Boolean) {
        if (mutableComingBackState.value.busy != null) return
        mutableComingBackState.value = TodayComingBackState(busy = note.id)
        viewModelScope.launch {
            val app = getApplication<StiklingApplication>()
            var after = TodayComingBackState()
            try {
                val gone = withContext(Dispatchers.Default) {
                    ComingBackSession(
                        awayStore(), active, clock, TimeZone.currentSystemDefault(),
                        danish = app.resources.getString(R.string.today_language) == "da",
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    ).answer(note.id, note.comesBackOn, again)
                }
                after = TodayComingBackState(gone = gone, answered = true)
                if (app.sync.state.value.active == active) refresh(active)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "Answering a note failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
                after = TodayComingBackState(failed = note.id)
            } finally {
                mutableComingBackState.value = after
            }
            // Only a moment, so opening Today again later doesn't move the focus
            delay(2000)
            mutableComingBackState.update { if (it === after) it.copy(answered = false) else it }
        }
    }

    internal fun logCare(active: ActiveRecords, group: CareGroupUi, items: List<CareItemUi>, all: Boolean) {
        val app = getApplication<StiklingApplication>()
        viewModelScope.launch {
            careSession.log(
                active = active,
                group = group,
                items = items,
                all = all,
                isCurrent = { app.sync.state.value.active == active },
                saved = { app.sync.localWrite(active) },
                onState = { mutableCareState.value = it },
            )
        }
    }

    internal fun careFocused(id: String) {
        careSession.focused(id)
        mutableCareState.value = careSession.snapshot()
    }

    internal fun undoCare(active: ActiveRecords, action: DoneCareAction) {
        val app = getApplication<StiklingApplication>()
        viewModelScope.launch {
            careSession.undo(
                active = active,
                action = action,
                isCurrent = { app.sync.state.value.active == active },
                saved = { app.sync.localWrite(active) },
                onState = { mutableCareState.value = it },
            )
        }
    }

    companion object {
        private const val TAG = "TodayViewModel"

        val Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) as StiklingApplication
                TodayViewModel(app, app.todayClock)
            }
        }
    }
}
