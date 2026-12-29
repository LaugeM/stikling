package app.stikling.away

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.SettingsUnavailableException
import app.stikling.StiklingApplication
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.core.edits.AskFirst
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.edits.FormQuestion
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The form as it opened, to see what changed and to leave another device's fields alone. */
@Serializable
internal data class OpenedAway(
    val kind: AwayKind,
    val from: LocalDate,
    val until: LocalDate,
    val length: QuietLength,
)

/**
 * What the form holds while it is filled in, kept in the saved state so a turn of the phone or a
 * stop by the system doesn't lose it. [opened] is the stretch as the form started.
 */
@Serializable
internal data class AwayDraft(
    val from: LocalDate,
    val until: LocalDate,
    val opened: OpenedAway,
    /** Null while the stretch is new. */
    val id: String? = null,
    /** What a new stretch is stored as, so a second save of the form doesn't add another. */
    val newId: String? = null,
    val kind: AwayKind = AwayKind.Away,
    val length: QuietLength = QuietLength.Week,
    /** Someone has picked the day back themselves, so it no longer follows the day of leaving. */
    val untilTouched: Boolean = false,
    /** What the saves of a new stretch held that can be stored without the app having heard of it. */
    val tried: List<OpenedAway> = emptyList(),
    /** The record the form was read from, so a stretch deleted while the form is open can come back. Null while it is new. */
    val row: String? = null,
) {
    /** The day back: picked for Away, and for quiet time worked out from the length unless a date is picked. */
    val end: LocalDate get() = if (kind == AwayKind.Away) until else quietEnd(from, length, until)

    /** True once leaving would lose something. */
    val changed: Boolean
        get() = kind != opened.kind || from != opened.from || until != opened.until || length != opened.length

    /** Leaving changed: on a new trip the day back follows a week on, until someone has picked it themselves. */
    fun withFrom(day: LocalDate) =
        copy(from = day, until = if (id == null && !untilTouched) day.plus(7, DateTimeUnit.DAY) else until)

    /** The stretch as the form opened, for the session to leave another device's fields alone. */
    fun openedStretch(): AwayStretch? = id?.let { AwayStretch(it, opened.from, opened.until, opened.kind) }

    /** The earlier saves of a new stretch, for the session to know its own fields from another device's. */
    fun triedStretches(): List<AwayStretch> =
        newId?.let { key -> tried.map { AwayStretch(key, it.from, it.until, it.kind) } }.orEmpty()

    /** The form with this save remembered as the last one. An edit needs none, as it starts from [opened]. */
    fun withTry(): AwayDraft {
        val now = OpenedAway(kind, from, end, length)
        return if (id != null) this else copy(tried = tried - now + now)
    }
}

/** How a write ended, shown on the page that asked for it. */
internal enum class AwayProblemKind { Gone, Unreadable, BackAfterLeave, EndAfterStart, SaveFailed, DeleteFailed, SettingsNotReady }

internal data class AwayProblem(val kind: AwayProblemKind)

/** What one reading gave, and which in the row of readings it was. */
private data class Read(val space: RecordSpace, val data: AwayData, val number: Int)

/**
 * Holds the away page through a turn of the phone. The reading and writing is in [AwaySession];
 * this connects it to the screen. One save runs at a time, so a second tap does nothing. A new
 * revision of the collection reads the list again without touching an open form.
 */
internal class AwayViewModel(application: Application, savedState: SavedStateHandle) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    /** The time zone is read each time it is used, so a journey moves the days with it. Tests can pin it. */
    var zone: () -> TimeZone = { TimeZone.currentSystemDefault() }

    var openStore: suspend () -> RecordStore = { app.records.open() }

    private var read by mutableStateOf<Read?>(null)
    /** How many reads have begun. */
    var reads = 0
        private set
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<AwayProblem?>(null)
        private set
    /** Goes up with each save or delete, so the same error is shown anew. */
    var tries by mutableIntStateOf(0)
        private set

    /** The back list's length has its own, so a slow server doesn't hold the form. */
    var savingLength by mutableStateOf(false)
        private set
    var lengthProblem by mutableStateOf<AwayProblem?>(null)
        private set

    /** The form, while one is open. Null shows the list. */
    var draft by mutableStateOf<AwayDraft?>(null)
        private set

    /** What the form asks before it can be saved. */
    val question = FormQuestion()
    /** The latest opening of the page that has been dealt with. */
    var handledNavId = -1
        private set
    /** Whether the open form came from Today's Change, so Back from it returns there. */
    var formFromToday = false
        private set

    private var session: AwaySession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null

    init {
        val saved = savedState.get<Bundle>(SAVED)
        draft = saved?.getString(DRAFT)?.let { runCatching { Json.decodeFromString<AwayDraft>(it) }.getOrNull() }
            // A form kept by an older version has no id for its new stretch
            ?.let { if (it.id == null && it.newId == null) it.copy(newId = Uuid.random().toString()) else it }
        handledNavId = saved?.getInt(HANDLED, -1) ?: -1
        formFromToday = saved?.getBoolean(FROM_TODAY) == true
        savedState.setSavedStateProvider(SAVED) {
            Bundle().apply {
                putString(DRAFT, draft?.let { Json.encodeToString(it) })
                putInt(HANDLED, handledNavId)
                putBoolean(FROM_TODAY, formFromToday)
            }
        }
    }

    /**
     * The last data read from [space], kept while a new read is under way. Never another collection's.
     * With [after], only from a read that began when [reads] had passed it.
     */
    fun data(space: RecordSpace, after: Int = 0): AwayData? =
        read?.takeIf { it.space == space && it.number > after }?.data

    fun today(): LocalDate = clock.now().toLocalDateTime(zone()).date

    fun load(view: CollectionView) {
        // A save that ends after a change of collection must not stop the read of the new one
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        val number = ++reads
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    session = AwaySession(
                        openStore(), active, clock, zone(),
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                        recheck = { app.sync.recheckSettings(active) },
                    )
                    // Last, so a read that is cancelled while the store opens leaves the next one to make the session
                    owner = active
                }
                val loaded = withContext(Dispatchers.Default) { session!!.load() }
                read = Read(view.space, loaded, number)
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space) == null
            }
        }
    }

    /**
     * An opening of the page. Without a stretch it shows the list. With one, from Today's Change, a form
     * for that stretch which was left with changes stays. Otherwise the form opens from [fresh], read since
     * the opening, as the days may have moved since the last visit. Until there is such a read the opening
     * is not handled. It never [keeps] a form the person has said may be dropped.
     */
    fun arrive(navId: Int, editId: String?, fromToday: Boolean, fresh: AwayData?, keeps: Boolean = true) {
        if (navId == handledNavId) return
        lengthProblem = null
        if (keeps && editId != null && draft?.id == editId && draft?.changed == true) {
            formFromToday = fromToday
        } else {
            closeForm()
            if (editId != null) {
                val stretches = fresh?.stretches ?: return
                if (editId == "new") openNew() else stretches.firstOrNull { it.id == editId }?.let { openEdit(it, fromToday) }
            }
        }
        handledNavId = navId
    }

    /** Something was picked on the list, which an opening still waiting for its read must not replace. */
    fun handled(navId: Int) {
        handledNavId = navId
    }

    /** Opens the form for a new stretch, with the days the web starts it with. */
    fun openNew() {
        formFromToday = false
        val today = today()
        val until = today.plus(7, DateTimeUnit.DAY)
        draft = AwayDraft(
            from = today, until = until, opened = OpenedAway(AwayKind.Away, today, until, QuietLength.Week),
            newId = Uuid.random().toString(),
        )
        problem = null
        question.clear()
    }

    /** Opens the form for a stretch already stored, with the length that fits its days. */
    fun openEdit(stretch: AwayStretch, fromToday: Boolean = false) {
        formFromToday = fromToday
        val length = quietLength(stretch.from, stretch.until)
        draft = AwayDraft(
            from = stretch.from, until = stretch.until,
            opened = OpenedAway(stretch.kind, stretch.from, stretch.until, length),
            id = stretch.id, kind = stretch.kind, length = length, untilTouched = true,
            row = read?.data?.rows?.get(stretch.id)?.json,
        )
        problem = null
        question.clear()
    }

    fun closeForm() {
        draft = null
        problem = null
        question.clear()
    }

    /** The screen's edits to the form. Nothing changes while a save runs, so what is typed isn't lost. */
    fun update(change: (AwayDraft) -> AwayDraft) {
        if (busy) return
        draft = draft?.let(change)
        problem = null
    }

    fun save(view: CollectionView) {
        val form = draft ?: return
        if (busy) return
        tries++
        val session = session
        if (session == null) {
            // A form Android brought back is drawn before the records are open, and they may never open
            problem = AwayProblem(AwayProblemKind.SaveFailed)
            return
        }
        val end = form.end
        if (end <= form.from) {
            question.hide()
            problem = AwayProblem(
                if (form.kind == AwayKind.Away) AwayProblemKind.BackAfterLeave else AwayProblemKind.EndAfterStart,
            )
            return
        }
        busy = true
        problem = null
        // Kept before the write, so a form Android brings back knows of it. A save that failed stored
        // nothing, as it is one transaction, so it is taken out again and the next one counts as typed.
        draft = form.withTry()
        val answers = question.answers
        val row = form.row?.let { RawRecord.read(view.space, RecordKinds.awayStretches.name, it) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    session.save(
                        form.id, form.from, end, form.kind, form.openedStretch(), form.newId, form.triedStretches(),
                        row, answers,
                    )
                }
                closeForm()
                load(view)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (asked: AskFirst) {
                forgetTry(form)
                question.ask(asked.question)
                load(view)
            } catch (_: AwayGoneException) {
                forgetTry(form)
                // Said on the form, which stays open, so what was typed isn't lost
                problem = AwayProblem(AwayProblemKind.Gone)
            } catch (_: AwayUnreadableException) {
                forgetTry(form)
                problem = AwayProblem(AwayProblemKind.Unreadable)
            } catch (error: Exception) {
                forgetTry(form)
                log(error)
                problem = AwayProblem(AwayProblemKind.SaveFailed)
            } finally {
                // Something else is wrong with the form now
                if (problem != null) question.hide()
                busy = false
            }
        }
    }

    /** Puts the tries back to what [form] had before its save, unless another form is open by now. */
    private fun forgetTry(form: AwayDraft) {
        draft = draft?.let { if (it.newId == form.newId) it.copy(tried = form.tried) else it }
    }

    fun remove(view: CollectionView) {
        val id = draft?.id ?: return
        if (busy) return
        tries++
        val session = session
        if (session == null) {
            problem = AwayProblem(AwayProblemKind.DeleteFailed)
            return
        }
        busy = true
        problem = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.remove(id) }
                closeForm()
                load(view)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AwayGoneException) {
                problem = AwayProblem(AwayProblemKind.Gone)
            } catch (error: Exception) {
                log(error)
                problem = AwayProblem(AwayProblemKind.DeleteFailed)
            } finally {
                busy = false
            }
        }
    }

    /** The back list's length is saved at once. It is a personal setting, so everyone may change it. */
    fun setBackLength(view: CollectionView, value: Int) {
        val session = session ?: return
        if (savingLength) return
        savingLength = true
        lengthProblem = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.setBackLength(value) }
                load(view)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AwaySettingsNotReadyException) {
                // The same words as the settings page: the settings haven't been read from the server yet
                lengthProblem = AwayProblem(AwayProblemKind.SettingsNotReady)
            } catch (_: SettingsUnavailableException) {
                lengthProblem = AwayProblem(AwayProblemKind.SettingsNotReady)
            } catch (error: Exception) {
                log(error)
                lengthProblem = AwayProblem(AwayProblemKind.SaveFailed)
            } finally {
                savingLength = false
            }
        }
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Away", "An away write failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        private const val SAVED = "away"
        private const val DRAFT = "draft"
        private const val HANDLED = "handled"
        private const val FROM_TODAY = "fromToday"

        val Factory = viewModelFactory {
            initializer { AwayViewModel(checkNotNull(this[APPLICATION_KEY]), createSavedStateHandle()) }
        }
    }
}
