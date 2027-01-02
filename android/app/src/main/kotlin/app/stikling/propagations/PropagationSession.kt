package app.stikling.propagations

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementEntries
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.propagations.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.NoteCorrections
import app.stikling.core.today.NoteShown
import app.stikling.core.today.OpenedEntry
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.edits.forRecovery
import app.stikling.edits.SheetCopy
import app.stikling.edits.showing
import app.stikling.storage.saveWrites
import app.stikling.measures.noteOnce
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

/** A record a sheet was going to change is not stored any more. */
internal class BatchGoneException : Exception()

/** The entry a sheet was going to change is not in the propagation's history any more. */
internal class EntryGoneException : Exception()

/** The propagation isn't as it was when the person chose what to do. */
internal class BatchChangedException : Exception()

/** Actual values from the guarded read, not from an asynchronous UI refresh after it. No draft is submitted again automatically. */
internal class CuttingDateChanged(val field: PropagationDate, val found: SeenCuttingDate, val removing: Boolean) : Exception()
internal class CuttingCountChanged(val found: Int) : Exception()

/** The first root, leaf or seedling a change noted, as days after the start. */
internal data class Stored(val firstRootDay: Int? = null, val firstLeafDay: Int? = null, val firstSeedlingDay: Int? = null)

/** What a pot up made, for the line on the profile afterwards. */
internal data class PottedUp(val plants: List<Pair<String, String>>, val first: Boolean, val days: Int)

/**
 * The writes of one propagation's sheets for one collection. Every write reads the records again, builds the
 * web's records with the rules in `:core` and saves them all in one go, under the pull lock, only while the same
 * sign-in and collection are still open. It holds no Android and no texts, so it is tested with the in-memory store.
 */
internal class PropagationSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val language: String,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val loader = PropagationSheetLoader(store, space, active.person, zone)
    private val potSession = app.stikling.pots.PotsSession(store, active, clock, zone, isCurrent, saved, newId)
    private val endLoader = BatchEndSheetLoader(store, space, active.person, zone)

    private fun today() = clock.now().toLocalDateTime(zone).date

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    suspend fun load(batchId: String): PropagationSheetData =
        loader.load(batchId, role, active.personId, language) ?: throw BatchGoneException()

    /** The inline picker saves the pot separately, only on Add. The library's write and retry rules still apply. */
    suspend fun createPot(batchId: String, id: String, pot: app.stikling.core.pots.LibraryPot): PotChoice {
        require(active.canEdit && isCurrent())
        load(batchId) // The propagation might have left while the name was being typed.
        potSession.save(id, pot, null, emptySet())
        return potChoice(id, checkNotNull(potSession.getPot(id)).data)
    }

    suspend fun loadEnd(batchId: String): BatchEndSheetData =
        endLoader.load(batchId, role, today()) ?: throw BatchGoneException()

    /** The batch is read again inside the lock, so a stale form cannot write over a newer count. */
    suspend fun end(batchId: String, change: BatchEndChange, remaining: Int? = null) {
        write {
            val latest = batch(batchId)
            val data = loadEnd(batchId)
            if (remaining != null && remaining != data.batch.remainingCount) throw CuttingCountChanged(data.batch.remainingCount)
            data.writes(change, latest, PropagationOutcomes(context(), role)) to Unit
        }
    }

    /** How it stands, for the menu and the marks on its page. */
    suspend fun standing(batchId: String): BatchStanding =
        endLoader.standing(batchId, role, today()) ?: throw BatchGoneException()

    /** Something from the menu. What another device did since it was opened is checked inside the lock. */
    suspend fun act(batchId: String, action: BatchAction) {
        write {
            val latest = batch(batchId)
            if (MeasurementForm.isDeleted(latest)) throw BatchGoneException()
            (BatchActionPlan.plan(action, latest, role, context()) ?: throw BatchChangedException()) to Unit
        }
    }

    suspend fun setStage(batchId: String, stage: PropagationStage): Stored = write {
        val record = batch(batchId)
        PropagationWrites.setStage(record, stage, seenToday = true, role, context()) to
            (record.data.hasNo("firstRootOn"))
    }.let { (writes, hadNoRoot) -> stored(batchId, writes, hadNoRoot) }

    private fun checkPickedDay(row: RawRecord, field: PropagationDate, opened: SeenCuttingDate?, picked: LocalDate?) {
        if (opened == null) return
        val raw = row.data.webField(field.field)
        val stored = if (raw == null || raw == kotlinx.serialization.json.JsonNull) null
            else LocalDate.parse(requireNotNull((raw as? JsonPrimitive)?.contentOrNull))
        // PickedDay.MayReplace: no conflict when the same day (or no day) was picked at both ends.
        if (stored != opened.day && stored != picked) throw CuttingDateChanged(field, SeenCuttingDate(stored), picked == null)
    }

    /** The web records a first root or leaf as a milestone, and a first seedling as the date alone. */
    suspend fun saveDate(batchId: String, date: PropagationDate, day: LocalDate, expected: SeenCuttingDate? = null): Stored = write {
        val record = batch(batchId)
        checkPickedDay(record, date, expected, day)
        val had = !record.data.hasNo(date.field)
        val writes = when (date) {
            PropagationDate.FirstGerminated -> PropagationWrites.saveDate(record, date, day, role, context())
            PropagationDate.FirstRoot ->
                PropagationWrites.recordMilestone(record, PropagationMilestone.FirstRoot, day, role, context())
            PropagationDate.FirstLeaf ->
                PropagationWrites.recordMilestone(record, PropagationMilestone.FirstLeaf, day, role, context())
        }
        writes to !had
    }.let { (writes, first) -> stored(batchId, writes, first) }

    suspend fun removeDate(batchId: String, date: PropagationDate, expected: SeenCuttingDate? = null) {
        write {
            val record = batch(batchId)
            checkPickedDay(record, date, expected, null)
            PropagationWrites.saveDate(record, date, null, role, context()) to Unit
        }
    }

    /** A locality or code from its parent line, written into its own name note, but only when it has none. False when it had one. */
    suspend fun setNameNote(batchId: String, note: String): Boolean = write {
        val writes = PropagationWrites.setNameNote(batch(batchId), note, role, context())
        writes to writes.isNotEmpty()
    }.second

    /**
     * A note with the measurements typed beside it, or an entry of measurements when there is no text. [id] is the
     * entry's, which stays the same when the sheet is sent again.
     */
    suspend fun addNote(
        batchId: String, text: String, day: LocalDate?, measures: MeasureDraft = MeasureDraft(), id: String = "",
        bringBack: BringBackChoice = BringBackChoice(), picked: List<JsonObject> = emptyList(),
    ) {
        write {
            val record = batch(batchId)
            if (MeasurementForm.isDeleted(record)) throw BatchGoneException()
            require(day == null || day <= today())
            val back = if (text.isBlank()) null else {
                val noteDay = day ?: today()
                require(bringBack.isValid(noteDay, today()))
                bringBack.resolve(noteDay, today())
            }
            val context = context()
            val kinds = if (measures.hasInput) list(RecordKinds.ownMeasureKinds.name) else emptyList()
            val entry = id.ifEmpty { context.newId() }
            val typed = "$day|$text|${measures.typed}" + back?.let { "|${bringBack.typed}" }.orEmpty()
            store.noteOnce(context, entry, typed, day ?: today()) { own ->
                fun note() = PotUpWrites(own, role).addNote(record, text, day, back, picked)
                val entries = MeasurementEntries(own, role, language == "da")
                when {
                    !measures.hasInput -> listOf(note())
                    text.isNotBlank() -> entries.withNote(note(), measures, kinds)
                    else -> entries.alone(SubjectType.Propagation, batchId, measures, kinds, day)
                }
            } to Unit
        }
    }

    suspend fun logCare(batchId: String, kind: PropagationCareKind, day: LocalDate, moisture: Int?, feedId: String?) {
        write {
            val feed = feedId?.let { store.find(RecordKey(space, RecordKinds.feeds.name, it)) ?: throw BatchGoneException() }
            listOf(
                PropagationCareWrites.log(batch(batchId), kind, day, moisture, feed,
                    list(RecordKinds.products.name), role, context()),
            ) to Unit
        }
    }

    suspend fun removeCare(entryId: String) {
        write {
            val entry = store.find(RecordKey(space, RecordKinds.propagationCareLogs.name, entryId))
                ?: throw BatchGoneException()
            PropagationCareWrites.delete(entry, role, context()) to Unit
        }
    }

    /** An entry of the history as it is stored now, or null when it is gone. */
    suspend fun entry(batchId: String, entryId: String): BatchEntry? =
        PropagationLoader(store, space, zone).entry(batchId, entryId, language == "da", active.personId, role)

    /** The same with what it is made from, for a sheet that has to be able to bring it back. */
    suspend fun openedEntry(
        batchId: String, entryId: String, copy: SheetCopy? = null, restoring: Boolean = false,
        previous: OpenedEntry? = null,
    ): OpenedBatchEntry? = store.withPullLock {
        // Read the row, the entry the person sees and its measurements from the same pull.
        val row = timeline(entryId)?.takeUnless(MeasurementForm::isDeleted)
        if (row == null) {
            if (!restoring) return@withPullLock null
            val opened = copy?.read(active, batchId, entryId, setOf(RecordKinds.timeline.name)) ?: return@withPullLock null
            val entry = PropagationLoader(store.showing(opened), space, zone)
                .entry(batchId, entryId, language == "da", active.personId, role) ?: return@withPullLock null
            val pictures = opened.row.data.webField("photoIds") as? kotlinx.serialization.json.JsonArray
            return@withPullLock OpenedBatchEntry(entry.copy(hasPhotos = !pictures.isNullOrEmpty()), opened).takeIf { entry.canCorrect }
        }
        val entry = entry(batchId, entryId) ?: return@withPullLock null
        val live = OpenedEntry.of(row, list(RecordKinds.measurements.name))
        if (!entry.canCorrect || !isCurrent()) return@withPullLock OpenedBatchEntry(entry, live)
        val opened = live.forRecovery(previous, copy, active, batchId)
        copy?.keep(active, batchId, opened)
        OpenedBatchEntry(entry, opened)
    }

    /**
     * [correct] makes the correction from the entry as it is stored now, and [was] is what the sheet showed before it was
     * changed. [opened] is the entry as it was last read, for one that was deleted meanwhile and is to come back.
     */
    suspend fun correctEntry(
        batchId: String, entryId: String, measures: MeasureDraft = MeasureDraft(),
        bringBack: (BatchEntry) -> BringBackChoice? = { null }, was: NoteShown = NoteShown(), opened: OpenedBatchEntry? = null,
        answers: EditAnswers = EditAnswers(), picked: List<JsonObject>? = null, correct: (BatchEntry) -> Pair<String?, LocalDate>,
    ) {
        write {
            if (MeasurementForm.isDeleted(batch(batchId))) throw BatchGoneException()
            val row = timeline(entryId)
            val isGone = row == null || MeasurementForm.isDeleted(row)
            val context = context()
            val now = when {
                !isGone -> entry(batchId, entryId)
                opened == null -> null
                !answers.bringBack || row == null -> opened.entry
                else -> {
                    val base = EditBase.of(row, opened.stored.row, answers, context)
                    PropagationLoader(store.showing(opened.stored.copy(row = base.row)), space, zone)
                        .entry(batchId, entryId, language == "da", active.personId, role)
                }
            } ?: throw EntryGoneException()
            require(now.canCorrect)
            val (text, day) = correct(now)
            val writes = NoteCorrections(context, role, language == "da").correct(SubjectType.Propagation, batchId, row, opened?.stored,
                text, day, bringBack(now), measures, was, list(RecordKinds.photos.name) + list(RecordKinds.measurements.name),
                list(RecordKinds.ownMeasureKinds.name), answers, picked)
            (writes ?: throw EntryGoneException()) to Unit
        }
    }

    /** What deleting the entry would take off the propagation, to say before it is done. */
    suspend fun undoneByDelete(batchId: String, entryId: String): List<PropagationMilestone> =
        removal(batchId, timeline(entryId) ?: throw EntryGoneException()).cleared

    /** One that is deleted already is left as it is. */
    suspend fun deleteEntry(batchId: String, entryId: String) {
        write {
            if (entry(batchId, entryId) == null) emptyList<RecordWrite>() to Unit
            else removal(batchId, checkNotNull(timeline(entryId))).writes to Unit
        }
    }

    private suspend fun removal(batchId: String, entry: RawRecord) = PropagationOutcomes(context(), role).deleteEntry(
        store.find(RecordKey(space, RecordKinds.propagations.name, batchId)), entry,
        list(RecordKinds.photos.name) + list(RecordKinds.measurements.name),
    )

    private suspend fun timeline(id: String) = store.find(RecordKey(space, RecordKinds.timeline.name, id))

    /** [place] is what the sheet's room picker holds. A room or spot that isn't there yet is made with the plants. */
    suspend fun potUp(batchId: String, request: PotUpRequest, place: String?, remaining: Int? = null): PottedUp = write {
        val record = batch(batchId)
        val before = loader.batch(record)
        if (remaining != null && before.remainingCount != remaining) throw CuttingCountChanged(before.remainingCount)
        // In-with-another uses only that live plant's pot, medium, mix and place. Even a stale ID
        // in a restored inactive branch must neither block a valid host nor leak into the initial child write.
        val activeRequest = if (request.intoPlantId == null) request else request.copy(
            potId = null, soilMixId = null, soilBatchId = null, medium = app.stikling.core.model.GrowingMedium.Soil, placeId = null)
        val pickedPot = activeRequest.potId
        if (pickedPot != null && store.find(RecordKey(space, RecordKinds.pots.name, pickedPot))?.isLiveForLinks() != true)
            throw BatchChangedException()
        val context = context()
        // Potting in with a plant takes its room, so nothing is made for a room that was picked before
        val resolved = if (request.intoPlantId != null) null
            else PlaceFormWrites.placeId(place, null, loader.places(), role, context)
        val writes = PotUpWrites(context, role).potUp(
            record, activeRequest.copy(placeId = resolved?.id),
            list(RecordKinds.plants.name), list(RecordKinds.photos.name),
            list(RecordKinds.propagationCareLogs.name), emptyList(),
        )
        val made = writes.filterIsInstance<RecordWrite.New>().map { it.record }
            .filter { it.key.kind == RecordKinds.plants.name }
            .map { it.key.id to loader.plantName(it, language) }
        (resolved?.writes.orEmpty() + writes) to
            PottedUp(made, before.pottedUpCount == 0, PropagationSheetLoader.daysSinceStart(before, today()))
    }.second

    private suspend fun list(kind: String) = store.list(space, kind)

    private suspend fun batch(id: String) =
        store.find(RecordKey(space, RecordKinds.propagations.name, id)) ?: throw BatchGoneException()

    /** What a stage or date change left behind, for the short line the web shows. */
    private suspend fun stored(batchId: String, writes: List<RecordWrite>, wasMissing: Boolean): Stored {
        if (writes.isEmpty() || !wasMissing) return Stored()
        val after = batch(batchId)
        return Stored(
            loader.daysTo(after, "firstRootOn"), loader.daysTo(after, "firstLeafOn"),
            loader.daysTo(after, "firstGerminatedOn"),
        )
    }

    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>) =
        store.saveWrites(isCurrent, saved, ::BatchGoneException, build)
}

/** An entry of a propagation's history as a sheet read it, and the records it is made from. */
internal data class OpenedBatchEntry(val entry: BatchEntry, val stored: OpenedEntry)

private fun kotlinx.serialization.json.JsonObject.hasNo(key: String) =
    webField(key)
        .let { it == null || it is kotlinx.serialization.json.JsonNull }
