package app.stikling.week

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.*
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

internal data class WeekRead(val today: LocalDate, val week: WeekPageData? = null,
    val flowers: FloweringCalendarRows? = null, val receipt: WeekLogReceipt = WeekLogReceipt())

/** Doesn't store records in a Bundle. The screen's restored selection is checked against the
 * live collection on every attempt; load, writes and their results all check the same owner. */
internal class WeekModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()
    var openStore: suspend () -> RecordStore = { app.records.open() }
    var now: Clock = Clock.System
    var activeVisit by mutableStateOf<String?>(null); private set
    var read by mutableStateOf<WeekRead?>(null); private set
    var readError by mutableStateOf(false); private set
    var writeError by mutableStateOf(false); private set
    var reviewToken by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var finished by mutableStateOf<String?>(null); private set
    private var loading: Job? = null
    private var owner: ActiveRecords? = null

    private suspend fun session(active: ActiveRecords, visit: String): WeekSession {
        val store = openStore()
        check(app.sync.state.value.active == active && activeVisit == visit)
        owner = active
        val prefs = app.getSharedPreferences("week-receipts", Context.MODE_PRIVATE)
        val prefix = listOf(visit, active.login != null, active.personId, active.collectionId, active.role?.name).joinToString("|") + "|"
        val receipts = object : WeekReceipts {
            override var pending: WeekSignal?
                get() = prefs.getStringSet(prefix + "pending", null)?.let {
                    WeekSignal(it.toSet(), prefs.getBoolean(prefix + "deleting", false))
                }
                set(value) {
                    val edit = prefs.edit()
                    if (value == null) edit.remove(prefix + "pending").remove(prefix + "deleting")
                    else edit.putStringSet(prefix + "pending", value.ids).putBoolean(prefix + "deleting", value.deleted)
                    check(edit.commit())
                }
            override fun read() = WeekLogReceipt(prefs.getStringSet(prefix + "water", null).orEmpty().toList(),
                prefs.getStringSet(prefix + "care", null).orEmpty().toList())
            override val companions get() = prefs.getStringSet(prefix + "companions", null).orEmpty()
            override fun replace(receipt: WeekLogReceipt, companions: Set<String>) {
                check(prefs.edit().putStringSet(prefix + "water", receipt.waterings.toSet())
                    .putStringSet(prefix + "care", receipt.care.toSet())
                    .putStringSet(prefix + "companions", companions).commit())
            }
        }
        return WeekSession(store, active, now, TimeZone.currentSystemDefault(),
            { app.sync.state.value.active == active && activeVisit == visit }, receipts) { app.sync.localWrite(active) }
    }

    fun load(active: ActiveRecords, flowers: Boolean, lang: String, visit: String) {
        loading?.cancel()
        if (owner != active || activeVisit != visit) { read = null; readError = false; clearError() }
        activeVisit = visit
        loading = viewModelScope.launch {
            try {
                val s = session(active, visit)
                val result = withContext(Dispatchers.IO) {
                    if (flowers) WeekRead(s.today(), flowers = s.flowers(lang))
                    else WeekRead(s.today(), week = s.week(lang), receipt = s.receipt())
                }
                if (app.sync.state.value.active == active && activeVisit == visit) { read = result; readError = false }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (app.sync.state.value.active == active && activeVisit == visit) readError = true }
        }
    }

    fun clearError() { writeError = false; finished = null; reviewToken = null }
    fun save(active: ActiveRecords, lang: String, form: WeekDraft, visit: String) =
        change(active, lang, form.token, visit) {
            mark(LocalDate.parse(form.day), form.ticks(), lang, form.token, form.actions())
        }
    fun undo(active: ActiveRecords, lang: String, visit: String) = change(active, lang, "undo", visit) { undo() }

    private fun change(active: ActiveRecords, lang: String, token: String, visit: String, action: suspend WeekSession.() -> Unit) {
        if (busy || activeVisit != visit || !active.canLog || app.sync.state.value.active != active) return
        busy = true
        clearError()
        viewModelScope.launch {
            try {
                val s = session(active, visit)
                withContext(Dispatchers.IO) { s.action() }
                if (app.sync.state.value.active == active && activeVisit == visit) finished = token
            } catch (e: CancellationException) { throw e }
            catch (_: WeekChoicesChanged) {
                if (app.sync.state.value.active == active && activeVisit == visit) { reviewToken = token; read = null }
            } catch (_: Exception) { if (app.sync.state.value.active == active && activeVisit == visit) writeError = true }
            finally {
                busy = false
                if (app.sync.state.value.active == active && activeVisit == visit) load(active, false, lang, visit)
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer { WeekModel(checkNotNull(this[APPLICATION_KEY])) } }

        fun leave(context: Context, visit: String) {
            val prefs = context.getSharedPreferences("week-receipts", Context.MODE_PRIVATE)
            // Navigation has really left the visit. Rotation and visits to an underlying
            // plant, care interval or Away page don't take this path.
            val edit = prefs.edit()
            prefs.all.keys.filter { it.startsWith("$visit|") }.forEach { edit.remove(it) }
            edit.apply()
        }
    }
}
