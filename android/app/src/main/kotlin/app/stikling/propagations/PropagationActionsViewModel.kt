package app.stikling.propagations

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.*
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.MainSpaces
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.today.NoteShown
import app.stikling.edits.FormQuestion
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.plantform.FormSubmission
import app.stikling.rooms.PlaceEntry
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Correct and Delete are for one entry of the history. */
internal enum class SheetKind { Stage, Note, Care, Correct, Delete }

internal enum class PotMode { Each, OnePot, Into }

internal enum class ActionError { Save, Refused, Changed, NeedName, Gone, EntryGone }

internal enum class MomentKind { Root, Leaf, Seedling }

internal data class Moment(val kind: MomentKind, val day: Int)

/** A split result: the propagation it came from and the new one it made. */
internal data class CreatedBatch(val from: String, val id: String)

/** The line the profile shows after something worth telling, as the web does. */
internal data class Notice(
    val batchId: String,
    val moment: Moment? = null,
    val potted: PottedUp? = null,
    val action: BatchUnitAction? = null,
    val count: Int = 0,
    /** Distinguishes two actual saves even when their notices have the same words. */
    val id: String = Uuid.random().toString(),
)

internal class NoteInput {
    var picked by mutableStateOf(emptyList<JsonObject>())
    var text by mutableStateOf("")
    var earlier by mutableStateOf(false)
    var day by mutableStateOf<LocalDate?>(null)
    var measure by mutableStateOf(MeasureDraft())
    var bringBack by mutableStateOf(BringBackChoice())
    /** The id the entry gets, kept with the text so a note sent twice is saved once. */
    var id = Uuid.random().toString()
}

/** What was changed in an entry that is being corrected. A field that is null is as it is stored. */
internal class CorrectInput {
    var picked by mutableStateOf<List<JsonObject>?>(null)
    var text by mutableStateOf<String?>(null)
    var day by mutableStateOf<LocalDate?>(null)
    var measure by mutableStateOf(MeasureDraft())
    var bringBack by mutableStateOf<BringBackChoice?>(null)

    /** What the sheet showed of those fields before they were changed. */
    var shown by mutableStateOf(NoteShown())

    /** The sheet shows [entry] with these changes in it now. */
    fun change(
        entry: BatchEntry, text: String? = this.text, day: LocalDate? = this.day, bringBack: BringBackChoice? = this.bringBack,
        measure: MeasureDraft = this.measure, picked: List<JsonObject>? = this.picked,
    ) {
        this.day = day
        this.bringBack = bringBack
        this.measure = measure
        // The line of an entry of measurements is written by the app
        val stored = entry.text.takeUnless { entry.isMeasured }.orEmpty()
        // A text that is changed only now was the one that is stored until now
        val words = text ?: stored
        val names = picked ?: entry.mentions
        val editingText = words != stored || names != entry.mentions
        val isKnown = editingText == (this.text != null)
        // The text and its targets form one edit, even when two plants have the same display name.
        this.text = words.takeIf { editingText }
        this.picked = names.takeIf { editingText }
        // A note without text doesn't come back, so changing the text can take that day away
        shown = NoteShown(
            this.text?.let { shown.text ?: stored }, day?.let { shown.day ?: entry.day },
            if (!editingText && bringBack == null) null else shown.bringBack ?: BringBackChoice.of(entry.comesBackOn),
            // An entry needs a text or a measurement, so another change can need what the sheet shows of them
            if (editingText || !isChanged) null else shown.untouchedText ?: stored,
            if (!isChanged) null else shown.mentions.takeIf { isKnown } ?: entry.mentions,
            if (!isChanged) null else shown.measures ?: entry.measures.associate { it.key to it.value.content },
        )
    }

    /** Opening the measurement boxes changes nothing. */
    val isChanged get() = text != null || day != null || measure.isChanged || bringBack != null
}

/** A note or a correction that isn't saved, for when Android stops the app. */
@Serializable
private data class SavedInput(
    val batchId: String, val space: String, val person: String?, val text: String? = null, val earlier: Boolean = false,
    val day: LocalDate? = null, val measure: MeasureDraft = MeasureDraft(), val id: String = "",
    /** The entry being corrected, or null for a new note. */
    val entryId: String? = null,
    val bringBack: BringBackChoice? = null,
    val shown: NoteShown = NoteShown(), val picked: List<JsonObject>? = null,
    val copyToken: String? = null, val owner: String? = null, val copyOnly: Boolean = false,
    val action: CuttingActionDraft? = null,
)

internal class StageInput {
    var help by mutableStateOf(false)
    var editing by mutableStateOf<PropagationDate?>(null)
    var draft by mutableStateOf<LocalDate?>(null)
        private set
    var begun: LocalDate? = null
        private set
    var observed: SeenCuttingDate? = null
        private set

    var changedElsewhere by mutableStateOf(false)
        private set

    val isChanged get() = editing != null && (draft != begun || changedElsewhere)

    fun conflict(field: PropagationDate, found: SeenCuttingDate) {
        if (editing == field) { observed = found; changedElsewhere = true }
    }

    fun edit(date: PropagationDate, day: LocalDate, stored: LocalDate? = day) {
        changedElsewhere = false
        observed = SeenCuttingDate(stored)
        begun = day
        draft = day
        editing = date
    }

    fun pick(day: LocalDate) {
        draft = day
    }
}

internal class CareInput {
    var feedId by mutableStateOf<String?>(null)
    var anotherDay by mutableStateOf(false)
    var day by mutableStateOf<LocalDate?>(null)
}

internal class PotUpInput(start: PotUpStart, today: LocalDate, var remaining: Int? = null) {
    var mode by mutableStateOf(PotMode.Each)
    var count by mutableStateOf("1")
    var nickname by mutableStateOf(start.nickname.orEmpty())
    var changeMedium by mutableStateOf(false)
    var medium by mutableStateOf(start.medium)
        private set
    private var mediumChosen = start.mediumChosen
    var soilMixId by mutableStateOf(start.soilMixId)
    var soilBatchId by mutableStateOf(start.soilBatchId)
    var potId by mutableStateOf<String?>(null)
        private set
    var date by mutableStateOf(today)

    var room by mutableStateOf(PlaceEntry(start.place))
    val place get() = room.place
    var newPot by mutableStateOf<CuttingPotDraft?>(null)
    var intoPlantId by mutableStateOf<String?>(null)
    private val opened = filled()

    /** True when something was typed or picked that closing the sheet would lose. */
    val isChanged get() = filled() != opened || room.draft.isNotBlank() || newPot != null

    private fun filled() = listOf(mode, count, nickname, medium, soilMixId, soilBatchId, potId, date, place, intoPlantId)

    fun pickMedium(value: GrowingMedium) {
        medium = value
        mediumChosen = true
    }

    fun pickPot(pot: PotChoice?) {
        newPot = null
        potId = pot?.id
        medium = PotUpSheetRules.mediumAfterPicking(pot?.selfWatering == true, medium, mediumChosen)
    }

    /** One left can't go in one pot together, so it is a pot of its own. */
    fun saveDraft() = CuttingUpDraft(mode, count, nickname, changeMedium, medium, mediumChosen, soilMixId, soilBatchId,
        potId, date, room, intoPlantId, remaining, newPot)

    fun restore(d: CuttingUpDraft) {
        mode = d.mode; count = d.count; nickname = d.nickname; changeMedium = d.changeMedium; medium = d.medium
        mediumChosen = d.mediumChosen; soilMixId = d.soilMixId; soilBatchId = d.soilBatchId; potId = d.potId
        date = d.date; room = d.room; intoPlantId = d.intoPlantId; remaining = d.remaining; newPot = d.newPot
    }

    fun effectiveMode(remaining: Int) = if (mode == PotMode.OnePot && remaining < 2) PotMode.Each else mode

    fun countIn(remaining: Int) = count.trim().toIntOrNull()?.takeIf { it in 1..remaining }
}

/** One of the three ways a batch ends. The id for a split is made when the form opens and kept on a retry. */
internal class EndInput(
    val action: BatchUnitAction,
    data: BatchEndSheetData,
    today: LocalDate,
    val newId: String,
    private val danish: Boolean,
) {
    var count by mutableStateOf("1")
    var reason by mutableStateOf<OutcomeFailure?>(null)
    var note by mutableStateOf("")
    var recipient by mutableStateOf("")
    var sold by mutableStateOf(false)
    var price by mutableStateOf("")
    var stage by mutableStateOf(data.defaultSplitStage)
    var day by mutableStateOf(today)

    private val opened = filled()

    /** True when something was typed or picked that closing the sheet would lose. */
    val isChanged get() = filled() != opened

    private fun filled() = listOf(count, reason, note, recipient, sold, price, stage, day)

    var remaining = data.batch.remainingCount
        private set

    fun countFound(stored: Int) { remaining = stored }

    fun saveDraft() = CuttingEndDraft(action, newId, count, reason, note, recipient, sold, price, stage, day, remaining)

    fun restore(d: CuttingEndDraft) {
        count = d.count; reason = d.reason; note = d.note; recipient = d.recipient; sold = d.sold; price = d.price
        stage = d.stage; day = d.day; remaining = d.remaining
    }

    fun countOrNull() = count.trim().toIntOrNull()

    /** The price as the rules read it. Empty means no price. */
    fun priceOrNull() = BatchEndRules.typedPrice(price, danish)
}

/** One open sheet and what has been typed in it. It belongs to the collection it was opened in. */
internal class SheetState(val kind: SheetKind, val batchId: String, owner: ActiveRecords, private val resources: android.content.res.Resources, val entryId: String? = null) {
    var owner by mutableStateOf(owner)
        private set
    var readOnly by mutableStateOf(false)
        private set

    fun refuse(active: ActiveRecords = owner) {
        if (isChanged) pending = actionDraft()
        owner = active
        readOnly = true
        session = null
        if (kind == SheetKind.Care || kind == SheetKind.Stage) {
            data = null; endData = null; potUp = null; end = null
        }
        entry = null
        openedEntry = null
        question.clear()
        error = ActionError.Refused
    }

    var session: PropagationSession? = null
    var data by mutableStateOf<PropagationSheetData?>(null)
    var loadFailed by mutableStateOf(false)
    var error by mutableStateOf<ActionError?>(null)
    val note = NoteInput()
    val submission = FormSubmission()
    var foundDate by mutableStateOf<CuttingDateChanged?>(null)
    var foundCount by mutableStateOf<Int?>(null)
    val stage = StageInput()
    val care = CareInput()
    val correct = CorrectInput()

    /** The entry being corrected or deleted, as it was last read. Null once it is gone. */
    var entry by mutableStateOf<BatchEntry?>(null)

    /** The entry being corrected with what it is made from. It stays when the entry is deleted elsewhere. */
    var openedEntry: OpenedBatchEntry? = null
    var copy: SheetCopy? = null
    val readingEntry = Mutex()

    /** What a correction asks before it is saved over something newer. */
    val question = FormQuestion()

    /** What deleting [entry] takes off the propagation, once that is worked out. */
    var cleared by mutableStateOf<List<PropagationMilestone>?>(null)

    /** Set while the Stage sheet shows Pot up. */
    var potUp by mutableStateOf<PotUpInput?>(null)

    /** Set while the Stage sheet shows one of the ending forms, with the choices it was opened from. */
    var end by mutableStateOf<EndInput?>(null)
    var endData by mutableStateOf<BatchEndSheetData?>(null)

    /** Set when the ending choices could not be read, while the rest of the sheet was. */
    var endFailed by mutableStateOf(false)

    /** Kept through a second stop, even if the collection has not finished being read again yet. */
    var pending by mutableStateOf<CuttingActionDraft?>(null)

    private var lastNames: Map<String, String> = emptyMap()
    private var lastInches = false
    fun rememberDraftLabels(snapshot: CuttingActionDraft? = actionDraft()) {
        if (snapshot != null) { lastNames = snapshot.names; lastInches = snapshot.inches }
    }

    fun actionDraft(): CuttingActionDraft? = pending ?: if (kind == SheetKind.Stage || kind == SheetKind.Care)
        CuttingActionDraft(kind, stage.editing, stage.begun, stage.observed, stage.draft, care.feedId, care.anotherDay, care.day,
            potUp?.saveDraft(), end?.saveDraft(), changedDay = stage.changedElsewhere, names = lastNames, inches = lastInches,
            removalConflict = foundDate?.removing == true, countConflict = foundCount).withNames(data, resources) else null

    /** True when something was typed or picked that closing the sheet would lose. */
    val isChanged get() = pending != null || note.text.isNotBlank() || note.day != null || note.measure.hasInput || care.feedId != null || care.day != null ||
        correct.isChanged || stage.isChanged || end?.isChanged == true || potUp?.isChanged == true
}

/**
 * Holds the open sheet through a turn of the phone. The writing is in [PropagationSession]; this connects it
 * to the screen. One save runs at a time, so a second tap does nothing.
 */
internal class PropagationActionsViewModel(
    application: Application, private val savedState: SavedStateHandle = SavedStateHandle(),
) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System

    private var currentSheet by mutableStateOf<SheetState?>(null)
    var sheet: SheetState?
        get() = currentSheet
        private set(value) {
            currentSheet?.let { old ->
                old.copy?.let { copy -> app.appScope.launch { old.readingEntry.withLock { copy.clear() } } }
            }
            currentSheet = value
        }
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set

    /** The batch whose given-away units offer to send whoever got them its history, and null when that is closed. */
    var passOn by mutableStateOf<String?>(null)
        private set

    // A save runs on its own job under the view model's scope, so a test can wait for the save itself rather
    // than for the sheet it closes.
    private val saves = SupervisorJob(viewModelScope.coroutineContext[Job])
    private val saveScope = CoroutineScope(viewModelScope.coroutineContext + saves)

    /** True while a save is still being written. */
    internal val hasActiveSave: Boolean get() = saves.children.any { it.isActive }

    /** The propagation a split made and the one it came from, held once for the route to open and then cleared. */
    var createdBatch by mutableStateOf<CreatedBatch?>(null)
        private set

    // Kept until the same person has the same collection open again
    private var restoring by mutableStateOf(runCatching {
        val saved = savedState.get<Bundle>("openNote")
        val raw = saved?.getString(NOTE) ?: savedState.get<String>(NOTE)
        val text = if (raw != null && raw.startsWith("@")) {
            val person = checkNotNull(saved?.getString("person"))
            val folder = SheetCopy.folder(app.noBackupFilesDir, RecordSpace(RecordOwner.Person, person))
            SheetCopy(folder, raw.drop(1).substringBefore(':')).readText("draft", raw)
        } else raw
        text?.let { Json.decodeFromString<SavedInput>(it) }
    }.getOrNull())

    val hasOpenSheet get() = sheet != null || restoring != null

    private fun unsaved(): SavedInput? = restoring ?: sheet?.takeIf { it.isChanged }?.let {
        val space = it.owner.space.id
        val person = it.owner.personId
        when (it.kind) {
            SheetKind.Note -> SavedInput(it.batchId, space, person, it.note.text, it.note.earlier, it.note.day, it.note.measure, it.note.id,
                bringBack = it.note.bringBack, picked = it.note.picked)
            SheetKind.Correct -> SavedInput(it.batchId, space, person, it.correct.text, day = it.correct.day,
                measure = it.correct.measure, entryId = it.entryId, bringBack = it.correct.bringBack, shown = it.correct.shown, picked = it.correct.picked,
                copyToken = it.copy?.token, owner = it.owner.sheetOwner, copyOnly = it.readOnly)
            SheetKind.Stage, SheetKind.Care -> SavedInput(it.batchId, space, person, action = it.actionDraft(),
                copyToken = it.copy?.token, owner = it.owner.sheetOwner, copyOnly = it.readOnly)
            SheetKind.Delete -> null
        }
    }

    // A page can be discarded before its sheet is drawn, so its guard cannot always call close.
    // Only the same visit to the same batch can claim a saved sheet.
    var visit by mutableStateOf(savedState.get<String>("visit"))
        private set

    fun visit(page: String, batch: String?) {
        // The offer belongs to the profile it was made on and doesn't open again by itself later
        if (passOn != null && passOn != batch) passOn = null
        if (visit != page || (sheet?.batchId ?: restoring?.batchId)?.let { it != batch } == true) {
            restoring = null
            sheet = null
            notice = null
            passOn = null
            createdBatch = null
            visit = page
            savedState["visit"] = page
        }
    }

    fun createdBatchOpened() {
        createdBatch = null
    }

    init {
        savedState.remove<String>(NOTE)
        savedState.setSavedStateProvider("openNote") {
            Bundle().apply {
                unsaved()?.let { input ->
                    val text = Json.encodeToString(input)
                    val owner = sheet?.owner?.person ?: RecordSpace(RecordOwner.Person,
                        input.person ?: MainSpaces.person.id)
                    val copy = input.copyToken?.let { SheetCopy(SheetCopy.folder(app.noBackupFilesDir, owner), it) }
                    putString("person", owner.id)
                    // A long original can crowd out a short edit when storage is full.
                    // Without the comparison values the edit can only be copied.
                    putString(NOTE, if (copy == null) text else copy.saveText("draft", text)
                        ?: copy.saveText("draft", Json.encodeToString(input.copy(shown = NoteShown(), copyOnly = true))))
                }
            }
        }
        viewModelScope.launch {
            combine(app.sync.state, app.collectionView) { status, view -> status.active to view.space }.collect { (active, space) ->
                val saved = restoring ?: return@collect
                if (active == null || active.space != space || space.id != saved.space || active.personId != saved.person) return@collect
                saved.action?.let {
                    if (it.kind == SheetKind.Stage || it.kind == SheetKind.Care) begin(it.kind, saved.batchId, space, null, null, saved)
                    return@collect
                }
                if (saved.entryId != null) {
                    begin(SheetKind.Correct, saved.batchId, space, saved.entryId, null, saved)
                    return@collect
                }
                begin(SheetKind.Note, saved.batchId, space, null, null, saved)
                sheet?.note?.let {
                    it.text = saved.text.orEmpty()
                    it.picked = saved.picked.orEmpty()
                    it.earlier = saved.earlier
                    it.day = saved.day
                    it.measure = saved.measure
                    it.bringBack = saved.bringBack ?: BringBackChoice()
                    if (saved.id.isNotEmpty()) it.id = saved.id
                }
            }
        }
        // Watched here, since the screen isn't drawn while another collection is being opened
        viewModelScope.launch {
            app.collectionView.collect { view ->
                if (sheet?.let { it.owner.space != view.space } == true) sheet = null
            }
        }
        viewModelScope.launch {
            app.sync.state.collect { status ->
                val active = status.active ?: return@collect
                val open = sheet ?: return@collect
                if (open.owner != active) {
                    if (open.owner.space == active.space && open.owner.personId == active.personId &&
                        open.owner.login != null && active.login != null && open.isChanged &&
                        (open.kind != SheetKind.Delete)) {
                        open.refuse(active)
                        return@collect
                    }
                    sheet = null
                    notice = null
                    passOn = null
                }
            }
        }
    }

    fun today(): LocalDate = clock.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    fun open(kind: SheetKind, batchId: String, space: RecordSpace, entryId: String? = null, entry: BatchEntry? = null) =
        begin(kind, batchId, space, entryId, entry, null)

    private fun begin(
        kind: SheetKind, batchId: String, space: RecordSpace, entryId: String?, entry: BatchEntry?, saved: SavedInput?,
    ) {
        if (busy) return
        val owner = app.sync.state.value.active?.takeIf { it.space == space } ?: return
        if (saved != null && (owner.personId != saved.person || owner.space.id != saved.space)) return
        restoring = null
        notice = null
        createdBatch = null
        // Another sheet in its place closes the offer to send its history
        passOn = null
        val opened = SheetState(kind, batchId, owner, app.resources, entryId)
        if (kind == SheetKind.Stage || kind == SheetKind.Care) {
            opened.pending = saved?.action
            opened.rememberDraftLabels(saved?.action)
            opened.copy = SheetCopy(SheetCopy.folder(app.noBackupFilesDir, owner.person), saved?.copyToken ?: Uuid.random().toString())
        }
        if (kind != SheetKind.Correct) opened.entry = entry
        if (kind == SheetKind.Correct) {
            val folder = SheetCopy.folder(app.noBackupFilesDir, owner.person)
            opened.copy = SheetCopy(folder, saved?.copyToken ?: Uuid.random().toString())
            // The first read can already find a deletion. Install the draft before starting it.
            if (saved != null) {
                opened.correct.text = saved.text
                opened.correct.day = saved.day
                opened.correct.measure = saved.measure
                opened.correct.bringBack = saved.bringBack
                opened.correct.shown = saved.shown
                opened.correct.picked = saved.picked
            }
        }
        sheet = opened
        if (saved != null && (saved.copyOnly || !owner.canLog || kind == SheetKind.Stage && !owner.canEdit || !owner.canEdit && saved.measure.isChanged ||
                saved.owner != null && owner.sheetOwner != saved.owner)) opened.refuse()
        else load(opened)
    }

    fun close() {
        if (!busy) sheet = null
    }

    fun dismissNotice() {
        notice = null
    }

    /** The offer to send its history was closed. */
    fun dismissPassOn() {
        passOn = null
    }

    /** The link on a propagation that has given units away. */
    fun showPassOn(batchId: String) {
        if (busy) return
        sheet = null
        notice = null
        passOn = batchId
    }

    /** A locality or code from its parent line, written into its name, once the link has been made. */
    suspend fun nameNote(owner: ActiveRecords, batchId: String, note: String): Boolean {
        // The offer was opened in this collection. Another one may be open when the link has been made.
        if (app.sync.state.value.active != owner) return false
        val session = session(owner)
        return withContext(Dispatchers.Default) { session.setNameNote(batchId, note) }
    }

    fun reload() {
        sheet?.let(::load)
    }

    private fun load(open: SheetState) {
        if (open.readOnly) return
        viewModelScope.launch {
            val session = try {
                (open.session ?: session(open.owner).also { open.session = it }).also {
                    val data = withContext(Dispatchers.Default) { it.load(open.batchId) }
                    if (open.readOnly || sheet !== open) return@launch
                    // Before the choices are shown, so a sheet about an entry is never shown without it
                    open.entryId?.let { entryId ->
                        open.readingEntry.withLock { if (sheet === open) loadEntry(open, it, entryId) }
                    }
                    if (open.error == ActionError.Gone) open.error = null
                    // Keep the old selected name even when a refresh just removed the library row.
                    if (open.isChanged) open.rememberDraftLabels()
                    open.data = data
                    val draft = open.pending
                    if (draft != null) {
                        if (draft.editing != null && draft.begun != null && draft.day != null) {
                            open.stage.edit(draft.editing, draft.begun, draft.observed?.day)
                            open.stage.pick(draft.day)
                            if (draft.changedDay && draft.observed != null) {
                                open.stage.conflict(draft.editing, draft.observed)
                                open.foundDate = CuttingDateChanged(draft.editing, draft.observed, draft.removalConflict)
                                open.error = ActionError.Changed
                            }
                        }
                        if (draft.countConflict != null) {
                            open.foundCount = draft.countConflict
                            open.error = ActionError.Changed
                        }
                        open.care.feedId = draft.feedId; open.care.anotherDay = draft.earlier; open.care.day = draft.careDay
                        draft.pot?.let { pot -> open.potUp = PotUpInput(data.start, today(), pot.remaining).apply { restore(pot) } }
                        if (draft.end == null) open.pending = null
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchGoneException) {
                gone(open)
                return@launch
            } catch (error: Exception) {
                log(error)
                // Choices read before stay, since the writes read the records again anyway
                open.loadFailed = open.data == null
                return@launch
            }
            open.loadFailed = false
            if (open.kind != SheetKind.Stage) return@launch
            try {
                val latestEnd = withContext(Dispatchers.Default) { session.loadEnd(open.batchId) }
                if (sheet !== open || open.readOnly) return@launch
                open.endData = latestEnd
                open.pending?.end?.let { d ->
                    open.end = EndInput(d.action, checkNotNull(open.endData), today(), d.newId,
                        app.getString(R.string.today_language) == "da").apply { restore(d) }
                    open.pending = null
                }
                open.endFailed = false
                // A form whose action is no longer offered closes, as the web does. A save under way closes it itself,
                // and has to find it open to say what it did.
                val end = open.end
                if (!busy && end != null && end.action !in open.endData!!.unitActions && sheet === open) {
                    if (end.isChanged) { open.refuse(); open.error = ActionError.Changed } else sheet = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchGoneException) {
                gone(open)
            } catch (error: Exception) {
                log(error)
                open.endFailed = true
            }
        }
    }

    private suspend fun loadEntry(open: SheetState, session: PropagationSession, entryId: String) {
        val previous = open.openedEntry?.stored
        val restoring = open.correct.isChanged && previous == null
        val opened = if (open.kind != SheetKind.Correct) null else
            withContext(Dispatchers.Default) {
                session.openedEntry(open.batchId, entryId, open.copy, restoring, previous)
            }
        val entry = if (open.kind == SheetKind.Correct) opened?.entry else
            withContext(Dispatchers.Default) { session.entry(open.batchId, entryId) }
        // A save under way says itself how it went
        if (busy || sheet !== open || open.readOnly) return
        val allowed = entry != null && if (open.kind == SheetKind.Correct) entry.canCorrect else entry.canChange
        if (entry == null && open.kind == SheetKind.Correct) {
            // Saving asks whether it is to come back with what was typed
            if (open.openedEntry == null || !open.correct.isChanged) entryGone(open)
            else open.entry = open.openedEntry?.entry
        } else if (!allowed) {
            if (open.kind == SheetKind.Correct && open.isChanged) open.refuse() else sheet = null
        } else {
            // One that was brought back
            if (open.error == ActionError.EntryGone) open.error = null
            open.openedEntry = opened
            open.entry = entry
            if (open.kind == SheetKind.Delete) {
                open.cleared = withContext(Dispatchers.Default) { session.undoneByDelete(open.batchId, entryId) }
            }
        }
    }

    /** The source might be missing. Keep the draft until the person discards it or sync supplies the entry. */
    private fun entryGone(open: SheetState) {
        open.entry = null
        open.openedEntry = null
        open.question.clear()
        open.error = ActionError.EntryGone
    }

    /** The batch is gone: clear every form so only the message is shown, and keep it. */
    private fun gone(open: SheetState) {
        if (open.isChanged) open.pending = open.actionDraft()
        open.entry = null
        open.data = null
        open.endData = null
        open.end = null
        open.potUp = null
        open.error = ActionError.Gone
    }

    private suspend fun session(owner: ActiveRecords): PropagationSession {
        val store = app.records.open()
        return PropagationSession(
            store, owner, clock, TimeZone.currentSystemDefault(), app.getString(R.string.today_language),
            isCurrent = { app.sync.state.value.active == owner },
            saved = { app.sync.localWrite(owner) },
        )
    }

    fun setStage(stage: PropagationStage) = act({ setStage(it, stage) }) { open, stored ->
        sheet = null
        // A first root is the only thing setting a stage notes by itself
        stored.firstRootDay?.let {
            val seed = open.data?.batch?.type == PropagationType.Seed
            notice = Notice(open.batchId, Moment(if (seed) MomentKind.Seedling else MomentKind.Root, it))
        }
    }

    fun saveDate(date: PropagationDate) {
        val day = sheet?.stage?.draft ?: return
        val expected = sheet?.stage?.observed
        act({ saveDate(it, date, day, expected) }) { open, stored ->
            open.stage.editing = null
            val moment = when (date) {
                PropagationDate.FirstRoot -> stored.firstRootDay?.let { Moment(MomentKind.Root, it) }
                PropagationDate.FirstLeaf -> stored.firstLeafDay?.let { Moment(MomentKind.Leaf, it) }
                PropagationDate.FirstGerminated -> stored.firstSeedlingDay?.let { Moment(MomentKind.Seedling, it) }
            }
            if (moment != null) notice = Notice(open.batchId, moment)
            load(open)
        }
    }

    fun removeDate(date: PropagationDate) {
        val expected = sheet?.stage?.observed
        act({ removeDate(it, date, expected) }) { open, _ ->
            open.stage.editing = null
            notice = null
            load(open)
        }
    }

    fun addNote() {
        val input = sheet?.note ?: return
        val text = input.text
        val measure = if (sheet?.owner?.canEdit == true) input.measure else MeasureDraft()
        if (text.isBlank() && !measure.hasInput) return
        val day = input.day.takeIf { input.earlier }
        val id = input.id
        val bringBack = input.bringBack
        val picked = input.picked
        act({ addNote(it, text, day, measure, id, bringBack, picked) }) { _, _ -> sheet = null }
    }

    fun logCare(kind: PropagationCareKind, moisture: Int? = null) {
        val input = sheet?.care ?: return
        val day = input.day ?: today()
        val feed = input.feedId.takeIf { PropagationCareWrites.takesFeed(kind) }
        act({ logCare(it, kind, day, moisture, feed) }) { _, _ -> sheet = null }
    }

    fun removeCare(entryId: String) = act({ removeCare(entryId) }) { open, _ -> load(open) }

    fun correctEntry() {
        val open = sheet ?: return
        val entryId = open.entryId ?: return
        // Read here, so what is typed after the button doesn't go along
        val text = open.correct.text
        val day = open.correct.day
        val measure = if (open.owner.canEdit) open.correct.measure else MeasureDraft()
        // The day the sheet shows, also when the entry has got another day elsewhere
        val bringBack = open.correct.bringBack?.let { choice ->
            BringBackChoice.of((day ?: open.entry?.day)?.let { choice.resolve(it, today()) })
        }
        val shown = open.correct.shown
        val picked = open.correct.picked
        val opened = open.openedEntry
        val answers = open.question.answers
        act({
            correctEntry(it, entryId, measure, { now -> bringBack ?: BringBackChoice.of(now.comesBackOn) }, shown, opened, answers, picked) { now ->
                (text ?: now.text) to (day ?: checkNotNull(now.day))
            }
        }) { _, _ -> sheet = null }
    }

    fun deleteEntry() {
        val entryId = sheet?.entryId ?: return
        act({ deleteEntry(it, entryId) }) { _, _ -> sheet = null }
    }

    fun startPotUp() {
        val open = sheet ?: return
        val data = open.data ?: return
        if (busy) return
        open.error = null
        open.potUp = PotUpInput(data.start, today(), data.batch.remainingCount)
    }

    fun backFromPotUp() {
        if (busy) return
        sheet?.let {
            if (it.error != ActionError.Gone) it.error = null
            it.potUp = null
        }
    }

    fun createPot(input: PotUpInput, draft: CuttingPotDraft, pot: app.stikling.core.pots.LibraryPot) {
        if (sheet?.potUp !== input || input.newPot != draft || input.mode == PotMode.Into) return
        act({ createPot(it, draft.id, pot) }) { open, saved ->
            val data = open.data
            if (data != null && open.potUp === input) {
                open.data = data.copy(pots = (data.pots.filterNot { it.id == saved.id } + saved))
                input.pickPot(saved)
            }
        }
    }

    fun potUp() {
        val open = sheet ?: return
        val input = open.potUp ?: return
        val batch = open.data?.batch ?: return
        val mode = input.effectiveMode(batch.remainingCount)
        val count = input.countIn(batch.remainingCount) ?: return
        // A hidden unfinished pot must be explicitly discarded; neither this button nor a retry silently saves it.
        if (input.newPot != null) return
        val into = input.intoPlantId.takeIf { mode == PotMode.Into }
        if (mode == PotMode.Into && into == null) return
        // The web asks for a name also when they go in with a plant
        if (input.nickname.isBlank() && batch.genus.isNullOrBlank() &&
            batch.nameQualifier != NameQualifier.Unknown
        ) {
            open.error = ActionError.NeedName
            return
        }
        val ownPot = mode != PotMode.Into
        val soil = ownPot && input.medium == GrowingMedium.Soil
        val request = PotUpRequest(
            count = count, date = input.date, nickname = input.nickname, medium = input.medium.takeIf { ownPot } ?: GrowingMedium.Soil,
            potId = input.potId.takeIf { ownPot },
            soilMixId = input.soilMixId.takeIf { soil }, onePot = mode == PotMode.OnePot, intoPlantId = into,
            soilBatchId = input.soilBatchId.takeIf { soil },
        )
        val place = input.place.takeIf { ownPot }
        val expected = input.remaining
        act({ potUp(it, request, place, expected) }) { opened, made ->
            sheet = null
            notice = Notice(opened.batchId, potted = made)
        }
    }

    fun startEnd(action: BatchUnitAction) {
        val open = sheet ?: return
        val data = open.endData ?: return
        if (busy) return
        open.error = null
        open.end = EndInput(action, data, today(), Uuid.random().toString(),
            danish = app.getString(R.string.today_language) == "da")
    }

    fun backFromEnd() {
        if (busy) return
        sheet?.let {
            if (it.error != ActionError.Gone) it.error = null
            it.end = null
        }
    }

    fun saveEnd() {
        val open = sheet ?: return
        val input = open.end ?: return
        val data = open.endData ?: return
        val count = input.countOrNull() ?: return
        val price = input.priceOrNull()
        if (!data.unitSaveEnabled(input.action, count, busy, input.sold, price)) return
        if (!data.dateFits(input.day)) return
        val change = when (input.action) {
            BatchUnitAction.Failed -> BatchEndChange.Failed(count, input.reason, input.note, input.day)
            BatchUnitAction.GiveAway -> BatchEndChange.Given(count, input.recipient, input.sold, price, input.day)
            BatchUnitAction.Split -> BatchEndChange.Split(count, input.stage, input.day, input.newId,
                app.getString(R.string.today_language))
        }
        val expected = input.remaining
        act({ end(it, change, expected) }) { open, _ ->
            sheet = null
            when (input.action) {
                // A split opens the propagation it made; the others show a line on the profile
                BatchUnitAction.Split -> createdBatch = CreatedBatch(from = open.batchId, id = input.newId)
                BatchUnitAction.Failed, BatchUnitAction.GiveAway ->
                    notice = Notice(open.batchId, action = input.action, count = count)
            }
            // Offers to send whoever got it its history, where links are available
            if (input.action == BatchUnitAction.GiveAway) passOn = open.batchId
        }
    }

    private fun <T> act(work: suspend PropagationSession.(String) -> T, then: (SheetState, T) -> Unit) {
        val open = sheet ?: return
        val session = open.session ?: return
        if (busy || open.readOnly || open.error == ActionError.Gone) return
        busy = true
        val submission = open.submission
        submission.phase = FormSubmission.Phase.Writing
        open.foundDate = null
        open.foundCount = null
        open.error = null
        saveScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { session.work(open.batchId) }
                submission.phase = FormSubmission.Phase.Saved
                if (sheet === open) then(open, result)
                // A changed date or a removed line leaves the sheet open for more
                if (sheet === open) submission.phase = FormSubmission.Phase.Editing
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchGoneException) {
                open.question.clear()
                gone(open)
            } catch (_: EntryGoneException) {
                entryGone(open)
            } catch (changed: CuttingDateChanged) {
                if (sheet === open && !open.readOnly) {
                    open.stage.conflict(changed.field, changed.found)
                    open.foundDate = changed
                    open.error = ActionError.Changed
                    load(open)
                }
            } catch (changed: CuttingCountChanged) {
                if (sheet === open && !open.readOnly) {
                    open.potUp?.remaining = changed.found
                    open.end?.countFound(changed.found)
                    open.foundCount = changed.found
                    open.error = ActionError.Changed
                    load(open)
                }
            } catch (_: BatchChangedException) {
                open.error = ActionError.Changed
                load(open)
            } catch (asked: AskFirst) {
                open.question.ask(asked.question)
            } catch (_: EditsDontFit) {
                open.question.hide()
                open.error = ActionError.Refused
            } catch (_: IllegalArgumentException) {
                open.question.hide()
                open.error = ActionError.Refused
            } catch (error: Exception) {
                log(error)
                open.question.hide()
                open.error = ActionError.Save
            } finally {
                if (submission.phase == FormSubmission.Phase.Writing) submission.phase = FormSubmission.Phase.Editing
                busy = false
            }
        }
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Propagation", "A sheet failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        private const val NOTE = "note"

        val Factory = viewModelFactory {
            initializer { PropagationActionsViewModel(checkNotNull(this[APPLICATION_KEY]), createSavedStateHandle()) }
        }
    }
}
