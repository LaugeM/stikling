package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.core.edits.createFromSheet
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementEntries
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.names.NameWrites
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.plantAsRead
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantActionOutcome
import app.stikling.core.plantform.PlantActionPlan
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plantform.PlantOffers
import app.stikling.core.plantform.PlantStanding
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.plants.PlantPage
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.plants.correction
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.mentioning
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.NoteCorrections
import app.stikling.core.today.NoteShown
import app.stikling.core.today.OpenedEntry
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WateringForms
import app.stikling.core.today.WriteContext
import app.stikling.core.today.correctedCare
import app.stikling.edits.FormQuestion
import app.stikling.edits.forRecovery
import app.stikling.edits.SheetCopy
import app.stikling.edits.showing
import app.stikling.measures.noteOnce
import app.stikling.round.RecordGoneException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class PlantPagePhase { Loading, Failed, Gone, Ready }

/** What was just saved, for the line at the bottom of the page. */
internal sealed interface JustSaved {
    /** [withFeed] is the feed that went in with the watering because it was due. */
    data class Watering(val logId: String, val withFeed: String?) : JustSaved
    data object Care : JustSaved
    data object Note : JustSaved
    /** Measurements with no note. */
    data object Measured : JustSaved
    data object Correction : JustSaved
    /** A check of the name. [evidenceLeftOff] says its photo was gone, so the check was saved without it. */
    data class NameCheck(val evidenceLeftOff: Boolean) : JustSaved
    data object Deletion : JustSaved
    data object Undone : JustSaved
    /** That it left, or that it is back. */
    data object Status : JustSaved
    /** Something from the menu with more about the plant. */
    data class Action(val action: PlantAction, val singleChild: String? = null) : JustSaved
}

/** [Changed] and [BatchChanged] are an action that no longer fits, because the plant or the propagation was changed after the person opened it. [NameChanged] is a check of a name that is sure now. */
internal enum class SaveProblem { Refused, Gone, PlantGone, Failed, Changed, BatchChanged, BatchGone, NameChanged }

/** The plant isn't as it was when the person chose what to do. */
internal class PlantChangedException : Exception("The plant was changed in the meantime.")

/** The name is sure now, so a check of it is not saved. */
internal class NameChangedException : Exception("The name is not unsure any more.")

/** What the open sheet has to pick from. It is read when one opens. */
internal sealed interface OffersState {
    data object None : OffersState
    data object Failed : OffersState
    data class Ready(val offers: PlantOffers) : OffersState
}

internal data class PlantPageState(
    val phase: PlantPagePhase = PlantPagePhase.Loading,
    val page: PlantPage? = null,
    val today: LocalDate,
    /** How it left, for the sheet that changes it. Null when this version can't read the plant well enough to change it. */
    val departure: PlantDeparture? = null,
    /** How it stands, for the marks and the menu. Null as for [departure]. */
    val standing: PlantStanding? = null,
    val offers: OffersState = OffersState.None,
    /** Whether there is an account, which a public page needs. */
    val signedIn: Boolean = false,
    val busy: Boolean = false,
    val saved: JustSaved? = null,
    val problem: SaveProblem? = null,
    /** Another one for each save that was refused because the plant was changed, and null when that isn't the [problem]. */
    val refusal: String? = null,
    /** Writes that went through, so an open form knows when to close. */
    val writes: Int = 0,
    /** The entry that is being corrected, as it was last read. It stays when the entry is deleted elsewhere. */
    val correcting: CorrectedEntry? = null,
    /** The checks of the name, read with the page. Null until they are read. */
    val nameChecks: NameCheckHistory? = null,
)

/** An entry in a sheet, the day it is on, and what it is made from if it was deleted and is to come back. */
internal data class CorrectedEntry(val entry: DiaryEntry, val day: LocalDate, val opened: OpenedEntry)

/**
 * One plant's page: it reads what the page shows and writes notes and care as the web does. It holds no Android and
 * no texts, so it is tested with the in-memory store. A tap while a write runs is ignored.
 */
internal class PlantPageSession(
    private val store: RecordStore,
    private val clock: Clock,
    zoneAtOpening: TimeZone,
    private val language: String,
    private val plantId: String,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val changed: () -> Unit = {},
    private val failed: (Exception) -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
    /** A pot's name as the history has it, in centimetres. */
    private val potName: (PotChoice) -> String = { it.name.orEmpty() },
    /** What the open sheet asks before a correction is saved over something newer. */
    private val question: FormQuestion = FormQuestion(),
    private val sheetCopy: SheetCopy? = null,
    restoredSheet: String? = null,
    private val currentZone: () -> TimeZone = { zoneAtOpening },
) {
    private val zone: TimeZone get() = currentZone()

    @Volatile
    var state = PlantPageState(today = today(), signedIn = active.login != null)
        private set

    private val space = active.space
    // With no account everything is the person's own
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val reader get() = PlantReader(store, space, zone)
    private val key = RecordKey(space, RecordKinds.plants.name, plantId)
    private val reading = Mutex()

    @Volatile
    private var correctingId: String? = restoredSheet?.takeIf { it.startsWith("correct:") }?.substringAfter(':')
    private var restoringDeparture = restoredSheet == "gone" && active.canEdit

    /** The plant as it was last read here, and as it was when the sheet for how it left opened, in case it is deleted meanwhile. */
    @Volatile
    private var row: RawRecord? = null

    @Volatile
    private var leavingRow: RawRecord? = null

    private fun today() = clock.now().toLocalDateTime(zone).date

    @Synchronized
    private fun update(change: (PlantPageState) -> PlantPageState) {
        state = change(state)
        changed()
    }

    /** Reads the page. What is already on screen stays there if it can't be read again. */
    suspend fun load() = reading.withLock {
        try {
            withContext(Dispatchers.Default) {
                val correcting = correctingId
                if (correcting != null || restoringDeparture || leavingRow != null) store.withPullLock { readPage(correcting) }
                else readPage(null)
            }
            // An open sheet follows what a sync brought
            if (state.offers is OffersState.Ready) readOffers()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.page == null) it.copy(phase = PlantPagePhase.Failed) else it }
        }
    }

    private suspend fun readPage(entryId: String?) {
        val current = reader.page(plantId, language, active.personId, role, today())
        if (restoringDeparture) {
            leavingRow = sheetCopy?.read(active, plantId, plantId, setOf(key.kind))?.row
            restoringDeparture = false
        }
        val page = current ?: leavingRow?.takeIf { state.page == null }?.let {
            PlantReader(store.showing(OpenedEntry(it)), space, zone).page(plantId, language, active.personId, role, today())
        }
        val stored = if (current == null) leavingRow else store.find(key)?.takeUnless(MeasurementForm::isDeleted)
        if (stored != null) row = stored
        // Keep the latest live fields, while the form keeps its own original answers.
        if (current != null && stored != null && leavingRow != null && isCurrent()) {
            leavingRow = stored
            sheetCopy?.keep(active, plantId, OpenedEntry(stored))
        }
        // The page stays while the sheet is open, so saving can ask whether the plant comes back
        if (page == null && leavingRow != null && state.page != null) return
        val departure = stored?.let { PlantDeparture.read(plantAsRead(it).data) }
        // The others in its pot name it
        val standing = stored?.let { PlantStanding.read(it, store.mentioning(space, RecordKinds.plants.name, plantId), zone) }
        val correcting = entryId?.let { id ->
            val previous = state.correcting?.takeIf { it.entry.id == id }
            val live = page?.let { corrected(it, id) }
            if (live != null && live.entry.canChange && isCurrent()) {
                val source = live.opened.forRecovery(previous?.opened, sheetCopy, active, plantId)
                sheetCopy?.keep(active, plantId, source)
                return@let live.copy(opened = source)
            }
            live ?: if (previous != null) previous.takeIf {
                store.find(it.opened.row.key)?.let(MeasurementForm::isDeleted) != false
            } else page?.let { recover(id) }
        }
        val checks = page?.let { NameChecks.history(store, space, plantId, it.row.plant.nameQualifier, zone) }
        update { it.copy(phase = if (page == null) PlantPagePhase.Gone else PlantPagePhase.Ready, page = page, today = today(), departure = departure, standing = standing, correcting = correcting, nameChecks = checks) }
    }

    /** The sheet that corrects this entry is open, or none is. The entry is kept as it was, in case it is deleted meanwhile. */
    suspend fun correcting(entryId: String?) {
        reading.withLock {
            if (entryId == correctingId) return
            correctingId = entryId
            if (entryId == null) {
                // A refresh that started before the close must finish before we clear both copies.
                update { it.copy(correcting = null) }
                sheetCopy?.clear()
                return
            }
        }
        load()
    }

    /** The sheet for how the plant left is open, or it isn't. */
    suspend fun leaving(open: Boolean) {
        reading.withLock {
            if (open == (leavingRow != null)) return
            leavingRow = if (open) row else null
            if (open) {
                leavingRow?.let { if (isCurrent()) sheetCopy?.keep(active, plantId, OpenedEntry(it)) }
            } else sheetCopy?.clear()
        }
        if (!open) load()
    }

    private suspend fun recover(id: String): CorrectedEntry? {
        val opened = sheetCopy?.read(active, plantId, id, setOf(RecordKinds.careLogs.name, RecordKinds.timeline.name)) ?: return null
        if (store.find(opened.row.key)?.let { !MeasurementForm.isDeleted(it) } == true) return null
        val entry = reader.correction(plantId, opened, active.personId, role, language == "da") ?: return null
        return CorrectedEntry(entry, entry.at.toLocalDateTime(zone).date, opened)
    }

    /** Null when the entry isn't there any more. */
    private suspend fun corrected(page: PlantPage, id: String): CorrectedEntry? {
        val (day, entry) = page.diary.firstNotNullOfOrNull { on -> on.entries.find { it.id == id }?.let { on.day to it } } ?: return null
        val kind = if (entry is DiaryCare) RecordKinds.careLogs else RecordKinds.timeline
        val row = store.find(RecordKey(space, kind.name, id))?.takeUnless(MeasurementForm::isDeleted) ?: return null
        val measurements = if (entry is DiaryNote) list(RecordKinds.measurements) else emptyList()
        return CorrectedEntry(entry, day, OpenedEntry.of(row, measurements))
    }

    /** Reads what the sheets have to pick from. What is there already stays if it can't be read again. */
    suspend fun readOffers() {
        val offers = try {
            withContext(Dispatchers.Default) { PlantOffers.read(store, space, active.person, zone, plantId, language, today()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            null
        }
        update { it.copy(offers = if (offers != null) OffersState.Ready(offers) else it.offers as? OffersState.Ready ?: OffersState.Failed) }
    }

    /** The page was left. When the plant was deleted here, that is forgotten, or the page would close again if the plant came back. */
    fun left() {
        if (state.saved == JustSaved.Action(PlantAction.Delete)) update { it.copy(phase = PlantPagePhase.Loading, saved = null) }
    }

    fun messageSeen() = update { it.copy(saved = null, problem = null, refusal = null) }

    /** A note, its measurements, or both. [id] is the entry's, which stays the same when the sheet is sent again. */
    suspend fun addNote(
        text: String, day: LocalDate, measures: MeasureDraft = MeasureDraft(), id: String = "",
        bringBack: BringBackChoice = BringBackChoice(), picked: List<JsonObject> = emptyList(),
    ) = write { context ->
        require(day <= today())
        val back = if (text.isBlank()) null else {
            require(bringBack.isValid(day, today()))
            bringBack.resolve(day, today())
        }
        // Another device can have deleted it while the sheet was open
        val plant = store.find(key)
        if (plant == null || MeasurementForm.isDeleted(plant)) throw RecordGoneException()
        val kinds = if (measures.hasInput) list(RecordKinds.ownMeasureKinds) else emptyList()
        val typed = "$day|$text|${measures.typed}" + back?.let { "|${bringBack.typed}" }.orEmpty()
        val writes = store.noteOnce(context, id.ifEmpty { context.newId() }, typed, day) { own ->
            val log = PlantLogWrites(own, role)
            fun note() = log.addNote(listOf(plantId), text, log.moment(day), back, picked)
            val entries = MeasurementEntries(own, role, language == "da")
            when {
                !measures.hasInput -> note()
                text.isBlank() -> entries.alone(SubjectType.Plant, plantId, measures, kinds, day)
                else -> entries.withNote(note().single() as RecordWrite.New, measures, kinds)
            }
        }
        writes to if (measures.hasInput && text.isBlank()) JustSaved.Measured else JustSaved.Note
    }

    /**
     * The one tap: a watering today, of the [kind] the button said. One that is there already isn't logged again. A
     * plant that left or gets its water another way since the page was read is refused, and the page is read again.
     */
    suspend fun water(kind: CareKind) = write { context ->
        val page = reader.page(plantId, language, active.personId, role, today()) ?: throw RecordGoneException()
        require(page.row.active && kind == WateringForms.doneKind(page.form))
        val done = page.diary.firstOrNull { it.day == today() }?.entries.orEmpty()
            .any { it is DiaryCare && it.isWatering && it.kind == kind }
        if (done) return@write emptyList<RecordWrite>() to null
        val writes = careWrites(context).logMany(listOf(plantId), PlantCareEntry(today(), kind)).writes
        writes to watering(writes)
    }

    suspend fun logCare(entry: PlantCareEntry, opening: String = newId()) = write { context ->
        val writes = store.createFromSheet(context, RecordKinds.careLogs, opening) { own ->
            careWrites(own).logMany(listOf(plantId), entry).writes
        }
        writes to if (entry.ownKindId == null && (entry.kind == CareKind.Watered || entry.kind == CareKind.ToppedUp)) {
            if (writes.isNotEmpty()) watering(writes) else wateringReceipt(context, entry.kind, opening)
        } else JustSaved.Care
    }

    suspend fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String = newId()) = write { context ->
        store.createFromSheet(context, RecordKinds.careLogs, opening) { own ->
            careWrites(own).logReservoir(plantId, level, language == "da", day, notes)
        } to JustSaved.Care
    }

    /** A check of an unsure name, kept as a new row. The name itself is not changed. */
    suspend fun checkName(day: LocalDate, how: String?, photoId: String?, opening: String = newId()) = write { context ->
        require(active.canEdit)
        val writes = store.createFromSheet(context, RecordKinds.nameChecks, opening) { own ->
            val plants = list(RecordKinds.plants)
            val plant = plants.firstOrNull { it.key == key && !it.isDeleted() } ?: throw RecordGoneException()
            // The name can have become sure since the page was read.
            if (!NameChecks.needsChecking(RecordReader(zone).decode<Plant>(plant.data)?.nameQualifier)) throw NameChangedException()
            listOf(NameWrites.appendCheck(plants, list(RecordKinds.photos), plantId, day, how, photoId, own, role))
        }
        val record = (writes.firstOrNull() as? RecordWrite.New)?.record
            ?: store.find(RecordKey(space, RecordKinds.nameChecks.name, opening))
        val kept = (record?.data?.webField("photoId") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        writes to JustSaved.NameCheck(photoId != null && kept == null)
    }

    /**
     * [correct] makes the correction from the entry as it is stored now. [was] is the same with what the sheet showed
     * before it was changed, and without it the correction is saved over whatever is stored.
     */
    suspend fun correctCare(
        logId: String, was: ((DiaryCare) -> PlantCareEntry)? = null, correct: (DiaryCare) -> PlantCareEntry,
    ) = write { context ->
        val row = store.find(RecordKey(space, RecordKinds.careLogs.name, logId))
        val (now, base) = if (row == null || MeasurementForm.isDeleted(row)) {
            if (role == CollectionRole.Helper && row != null)
                require(HelperSync.maySend(row.key.kind, row.json, active.personId.orEmpty(), role))
            val kept = keptWhenDeleted<DiaryCare>(logId)
            val base = EditBase.of(row, kept.opened.row, question.answers, context)
            // A local deletion can still hold newer fields. Merge against the row that will come back.
            val entry = reader.correction(plantId, OpenedEntry(base.row), active.personId, role, language == "da")
            (entry as? DiaryCare ?: throw RecordGoneException()) to base
        } else stored<DiaryCare>(logId).first to EditBase.of(row, row, question.answers, context)
        val newer = CareForm.of(now, language == "da").entry(today())
        val care = if (was == null) correct(now) else correctedCare(was(now), correct(now), newer, question.answers)
        base.writes(listOf(careWrites(context, base.row).update(logId, care)), context) to JustSaved.Correction
    }

    /** The same for a note and the day it is from, and its measurements. */
    suspend fun correctNote(
        entryId: String, measures: MeasureDraft = MeasureDraft(), bringBack: (DiaryNote) -> BringBackChoice? = { null },
        was: NoteShown = NoteShown(), picked: List<JsonObject>? = null, correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
    ) = write { context ->
        val row = store.find(RecordKey(space, RecordKinds.timeline.name, entryId))
        val isGone = row == null || MeasurementForm.isDeleted(row)
        if (isGone && role == CollectionRole.Helper && row != null)
            require(HelperSync.maySend(row.key.kind, row.json, active.personId.orEmpty(), role))
        val kept = if (isGone) keptWhenDeleted<DiaryNote>(entryId) else null
        val (now, on) = when {
            kept == null -> stored<DiaryNote>(entryId)
            !question.answers.bringBack || row == null -> (kept.entry as DiaryNote) to kept.day
            else -> {
                val base = EditBase.of(row, kept.opened.row, question.answers, context)
                val entry = reader.correction(plantId, kept.opened.copy(row = base.row), active.personId, role, language == "da")
                    as? DiaryNote ?: throw RecordGoneException()
                entry to entry.at.toLocalDateTime(zone).date
            }
        }
        val (text, day) = correct(now, on)
        val writes = NoteCorrections(context, role, language == "da").correct(SubjectType.Plant, plantId, row, kept?.opened, text, day,
            bringBack(now), measures, was, photosAndMeasurements(), list(RecordKinds.ownMeasureKinds), question.answers, picked)
        (writes ?: throw RecordGoneException()) to JustSaved.Correction
    }

    /** What the sheet had of an entry that is deleted now, for a plant that is still here. */
    private suspend inline fun <reified T : DiaryEntry> keptWhenDeleted(id: String): CorrectedEntry {
        val plant = store.find(key)
        if (plant == null || MeasurementForm.isDeleted(plant)) throw RecordGoneException()
        return state.correcting?.takeIf { it.entry.id == id && it.entry is T } ?: throw RecordGoneException()
    }

    suspend fun delete(entry: DiaryEntry) = write { context ->
        when (entry) {
            is DiaryCare -> careWrites(context).delete(entry.id)
            is DiaryNote -> PlantLogWrites(context, role).deleteEntry(plantId, entry(entry.id),
                photosAndMeasurements() + list(RecordKinds.plants))
        } to JustSaved.Deletion
    }

    /** Marks how the plant left, or that it is back, with the plants in its pot: [changes] are the fields to set. */
    suspend fun setStatus(changes: JsonObject): Boolean = mark(opened = null) { changes }

    /** What the sheet for how it left says, put together with what is stored now. */
    suspend fun leave(form: PlantDeparture): Boolean = mark(leavingRow) { plant ->
        form.changesOnto(requireNotNull(PlantDeparture.read(plantAsRead(plant).data)) { "The plant can't be read." }, question.answers)
    }

    /** [opened] is the plant that can come back if it was deleted meanwhile. */
    private suspend fun mark(opened: RawRecord?, changes: (RawRecord) -> JsonObject): Boolean = write { context ->
        val plants = list(RecordKinds.plants)
        val found = plants.firstOrNull { it.key == key }
        val base = opened?.let { EditBase.of(found, it, question.answers, context) }
        val plant = base?.row ?: found?.takeUnless(MeasurementForm::isDeleted) ?: throw RecordGoneException()
        // One that was potted with another, or moved elsewhere, in the meantime can't leave from here
        val standing = checkNotNull(PlantStanding.read(plant, emptyList(), zone)) { "The plant can't be read." }
        if (!standing.isGone && !standing.inCollection) throw PlantChangedException()
        val writes = FullPlantFormWrites.setStatus(plant, changes(plant), plants, role, context)
        (base?.writes(writes, context) ?: writes) to JustSaved.Status
    }

    /** One thing from the menu, planned from the records as they are now. */
    suspend fun act(action: PlantAction) = write { context ->
        val now = PlantFormRecords.read(store, space, active.person, zone)
        when (val outcome = PlantActionPlan.plan(action, plantId, now, role, context, language == "da", potName)) {
            is PlantActionOutcome.Save -> {
                val child = if (action is PlantAction.SplitOff && action.count == 1)
                    outcome.writes.filterIsInstance<RecordWrite.New>().single { it.record.key.kind == RecordKinds.plants.name }.record.key.id
                else null
                outcome.writes to JustSaved.Action(action, child)
            }
            PlantActionOutcome.Changed -> throw PlantChangedException()
            PlantActionOutcome.Gone -> throw RecordGoneException()
        }
    }

    /** Takes back the watering just logged, and the feed that went in with it. */
    suspend fun undoWatering(logId: String) = write { context -> careWrites(context).undoWatering(logId) to JustSaved.Undone }

    private fun watering(writes: List<RecordWrite>): JustSaved {
        val logs = writes.filterIsInstance<RecordWrite.New>().map { it.record }.filter { it.key.kind == RecordKinds.careLogs.name }
        return JustSaved.Watering(logs.first().key.id, logs.firstNotNullOfOrNull {
            (it.data["feedName"] as? JsonPrimitive)?.contentOrNull
        })
    }

    /** Recover the receipt from the unchanged, already saved event, with no writes.
     * The same planner used by Undo also checks the rights to all of its entries, including an attached feed.
     */
    private suspend fun wateringReceipt(context: WriteContext, kind: CareKind, opening: String): JustSaved {
        val key = RecordKey(space, RecordKinds.careLogs.name, requireNotNull(guid(opening)))
        val row = store.find(key) ?: return JustSaved.Care
        fun field(name: String) = (row.data.webField(name) as? JsonPrimitive)?.contentOrNull
        if (row.isDeleted() || guid(field("plantId")) != guid(plantId) || field("ownKindId") != null ||
            !kind.name.equals(field("kind"), ignoreCase = true)) return JustSaved.Care

        val undo = try {
            careWrites(context).undoWatering(key.id)
        } catch (_: IllegalArgumentException) {
            // A helper cannot undo another person's watering or its attached feed.
            return JustSaved.Care
        }
        if (undo.none { it is RecordWrite.Edit && it.key == key }) return JustSaved.Care

        var withFeed: String? = field("feedName")
        if (withFeed == null) for (edit in undo.filterIsInstance<RecordWrite.Edit>()) {
            val attached = store.find(edit.key) ?: continue
            withFeed = (attached.data.webField("feedName") as? JsonPrimitive)?.contentOrNull
            if (withFeed != null) break
        }
        return JustSaved.Watering(key.id, withFeed)
    }

    private suspend fun list(kind: RecordKind): List<RawRecord> = store.list(space, kind.name)

    /** [corrected] is read instead of the log that is stored, for one that comes back. */
    private suspend fun careWrites(context: WriteContext, corrected: RawRecord? = null) = PlantCareWrites(context, role,
        listOf(RecordKinds.plants, RecordKinds.feeds, RecordKinds.products, RecordKinds.ownCareKinds).flatMap { list(it) } +
            careLogs().filter { it.key != corrected?.key } + listOfNotNull(corrected))

    // A feed that comes with the watering is only worked out when every care log can be read
    private suspend fun careLogs(): List<RawRecord> {
        val plant = store.find(RecordKey(space, RecordKinds.plants.name, plantId))
        val feeds = plant?.let(::plantAsRead)?.data?.get("wateringFeedId").let { it != null && it !is JsonNull }
        return if (feeds) list(RecordKinds.careLogs) else store.mentioning(space, RecordKinds.careLogs.name, plantId)
    }

    private suspend inline fun <reified T : DiaryEntry> stored(id: String): Pair<T, LocalDate> {
        val page = reader.page(plantId, language, active.personId, role, today()) ?: throw RecordGoneException()
        for (day in page.diary) for (entry in day.entries) if (entry.id == id && entry is T) return entry to day.day
        throw RecordGoneException()
    }

    private suspend fun entry(id: String) =
        store.mentioning(space, RecordKinds.timeline.name, id).firstOrNull { it.key.id == id } ?: throw RecordGoneException()

    private suspend fun photosAndMeasurements() = list(RecordKinds.photos) + list(RecordKinds.measurements)

    /**
     * Plans the writes from the records as they are now, under the lock the pulls take, and saves them. True when it
     * went through. What was typed stays with the caller until then.
     */
    private suspend fun write(plan: suspend (WriteContext) -> Pair<List<RecordWrite>, JustSaved?>): Boolean {
        synchronized(this) {
            if (state.busy) return false
            state = state.copy(busy = true, saved = null, problem = null, refusal = null)
        }
        changed()
        var done: JustSaved? = null
        var went = false
        val problem = try {
            withContext(Dispatchers.Default) {
                store.withPullLock {
                    val (writes, what) = plan(WriteContext(space, clock.now(), zone, active.personId, newId))
                    save(writes)
                    done = what
                }
            }
            went = true
            question.clear()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Asking isn't a problem
            if (e is AskFirst) question.ask(e.question) else failed(e)
            when (e) {
                is AskFirst -> null
                is IllegalArgumentException, is EditsDontFit -> SaveProblem.Refused
                is RecordGoneException -> SaveProblem.Gone
                is PlantChangedException -> SaveProblem.Changed
                is NameChangedException -> SaveProblem.NameChanged
                else -> SaveProblem.Failed
            }
        }
        if (problem != null) question.hide()
        load()
        val refusal = if (problem == SaveProblem.Changed) Uuid.random().toString() else null
        update { it.copy(busy = false, saved = done, problem = problem, refusal = refusal, writes = it.writes + if (went) 1 else 0) }
        return went
    }

    private suspend fun save(writes: List<RecordWrite>) {
        // All in one write, so an entry never goes without its photos. A plan can change the same record twice, and then
        // the second change goes on top of the first.
        val changed = linkedMapOf<RecordKey, RawRecord>()
        for (write in writes) when (write) {
            is RecordWrite.New -> changed[write.record.key] = write.record
            is RecordWrite.Edit -> changed[write.key] = (changed[write.key] ?: store.find(write.key) ?: throw RecordGoneException()).editToSave(write.edits)
        }
        val records = changed.values.toList()
        check(active.canLog && isCurrent())
        if (records.isEmpty()) return
        store.saveLocal(records)
        saved()
    }
}
