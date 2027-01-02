package app.stikling.plants

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.edits.NotLoggedResult
import app.stikling.edits.changeNotLogged
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.CareKind
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.PlantDescribeFacts
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.describe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.today.NoteShown
import app.stikling.core.today.PlantCareEntry
import app.stikling.edits.FormQuestion
import app.stikling.edits.SheetCopy
import app.stikling.propagations.potName
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

/** Keeps one plant's page while the phone is turned. The work is in [PlantPageSession]. */
internal class PlantPageViewModel(
    private val app: StiklingApplication,
    val plantId: String,
    private val active: ActiveRecords,
    private val language: String,
    val copy: SheetCopy, private val restoredSheet: String?,
    private val clock: Clock = Clock.System,
) : ViewModel(), PlantPageActions {
    private var observedZone = TimeZone.currentSystemDefault()
    private val mutableState = MutableStateFlow(PlantPageState(today = clock.now().toLocalDateTime(observedZone).date))
    val state: StateFlow<PlantPageState> = mutableState.asStateFlow()

    private var session: PlantPageSession? = null
    private var loading: Job? = null

    /** Reads the page again, for a new revision of the collection or after an error. */
    fun refresh() {
        observedZone = TimeZone.currentSystemDefault()
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                session().load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                mutableState.value = mutableState.value.copy(phase = PlantPagePhase.Failed)
            }
        }
    }

    /** Refresh only on a day or zone change, not on every system minute tick. */
    fun timePassed() {
        val zone = TimeZone.currentSystemDefault()
        if (zone != observedZone || clock.now().toLocalDateTime(zone).date != state.value.today) refresh()
    }

    private suspend fun session() = session ?: PlantPageSession(
        app.records.open(), clock, observedZone, language, plantId, active,
        isCurrent = { app.sync.state.value.active == active },
        saved = { app.sync.localWrite(active) },
        changed = ::publish, failed = ::log,
        potName = { potName(it, inches = false, app.resources) }, question = question,
        sheetCopy = copy, restoredSheet = restoredSheet, currentZone = { TimeZone.currentSystemDefault() },
    ).also { session = it }

    // Changes come from the thread that made them, so the newest state is set one at a time
    @Synchronized
    private fun publish() {
        mutableState.value = session?.state ?: return
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("PlantPage", "The plant page failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }

    // A write starts on the main thread and takes the session before it first waits, so a second tap finds it busy
    private fun write(action: suspend PlantPageSession.() -> Unit) {
        val page = session ?: return
        viewModelScope.launch { page.action() }
    }

    fun left() { session?.left() }

    override val addCareKind = app.careKindAdder(active, language, clock)
    override val question = FormQuestion()
    override suspend fun changeNotLogged(opened: NotLoggedStretch, wanted: NotLoggedStretch) =
        app.changeNotLogged(active, plantId, opened, wanted).also { if (it == NotLoggedResult.Saved) refresh() }

    override suspend fun describe() = withContext(Dispatchers.IO) {
        PlantReader(app.records.open(), active.space, observedZone).describe(plantId, language)
    }

    override fun retry() = refresh()
    override fun messageSeen() { session?.messageSeen() }
    override fun water(kind: CareKind) = write { water(kind) }
    override fun undoWatering(logId: String) = write { undoWatering(logId) }
    override fun addNote(text: String, day: LocalDate, measures: MeasureDraft, id: String, bringBack: BringBackChoice, picked: List<JsonObject>) =
        write { addNote(text, day, measures, id, bringBack, picked) }
    override fun checkName(day: LocalDate, how: String?, photoId: String?, opening: String) = write { checkName(day, how, photoId, opening) }
    override fun logCare(entry: PlantCareEntry, opening: String) = write { logCare(entry, opening) }
    override fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String) = write { logReservoir(level, day, notes, opening) }
    override fun correcting(entryId: String?) = write { correcting(entryId) }
    override fun correctCare(logId: String, was: (DiaryCare) -> PlantCareEntry, correct: (DiaryCare) -> PlantCareEntry) =
        write { correctCare(logId, was, correct) }
    override fun correctNote(
        entryId: String, measures: MeasureDraft, bringBack: (DiaryNote) -> BringBackChoice?, was: NoteShown, picked: List<JsonObject>?,
        correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
    ) = write { correctNote(entryId, measures, bringBack, was, picked, correct) }
    override fun delete(entry: DiaryEntry) = write { delete(entry) }
    override fun setStatus(changes: JsonObject) = write { setStatus(changes) }
    override fun leaving(open: Boolean) = write { leaving(open) }
    override fun leave(form: PlantDeparture) = write { leave(form) }
    override suspend fun nameNote(note: String) = session().act(PlantAction.NameNote(note))
    override fun act(action: PlantAction) = write { act(action) }
    override fun offers() = write { readOffers() }
}

/** What the page can ask for. */
internal interface PlantPageActions {
    val addCareKind: AddCareKind? get() = null
    suspend fun changeNotLogged(opened: NotLoggedStretch, wanted: NotLoggedStretch): NotLoggedResult = NotLoggedResult.Denied
    suspend fun describe(): PlantDescribeFacts? = null
    fun retry()
    fun messageSeen()
    fun water(kind: CareKind)
    fun undoWatering(logId: String)
    fun addNote(text: String, day: LocalDate, measures: MeasureDraft, id: String, bringBack: BringBackChoice, picked: List<JsonObject> = emptyList())
    /** A check of an unsure name, kept as a new row. The name itself is not changed. */
    fun checkName(day: LocalDate, how: String?, photoId: String?, opening: String) {}
    fun logCare(entry: PlantCareEntry, opening: String)
    fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String)
    /** What a correction asks before it is saved over something newer. */
    val question: FormQuestion
    /** The sheet that corrects an entry was opened, or closed when null. */
    fun correcting(entryId: String?)
    /**
     * [correct] gets the entry as it is stored when the correction is saved, which can be later than what the page shows.
     * [was] is the same with what the sheet showed before it was changed.
     */
    fun correctCare(logId: String, was: (DiaryCare) -> PlantCareEntry, correct: (DiaryCare) -> PlantCareEntry)
    /** The same for a note, which comes with its day. [bringBack] is null to leave the day it comes back. */
    fun correctNote(
        entryId: String, measures: MeasureDraft, bringBack: (DiaryNote) -> BringBackChoice?, was: NoteShown, picked: List<JsonObject>?,
        correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
    )
    fun delete(entry: DiaryEntry)
    fun setStatus(changes: JsonObject)
    /** The sheet for how the plant left was opened or closed. */
    fun leaving(open: Boolean)
    /** Saves what that sheet says. */
    fun leave(form: PlantDeparture)
    /** Writes a locality or code into its own name note, for the offer to send its history. False when it wasn't saved. */
    suspend fun nameNote(note: String): Boolean = false
    fun act(action: PlantAction)
    /** Reads what the sheets have to pick from. */
    fun offers()
}
