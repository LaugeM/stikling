package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementEntries
import app.stikling.core.measurements.MeasurementForm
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
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.mentioning
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WateringForms
import app.stikling.core.today.WriteContext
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
    data object Deletion : JustSaved
    data object Undone : JustSaved
    /** That it left, or that it is back. */
    data object Status : JustSaved
    /** Something from the menu with more about the plant. */
    data class Action(val action: PlantAction) : JustSaved
}

/** [Changed] and [BatchChanged] are an action that no longer fits, because the plant or the propagation was changed after the person opened it. */
internal enum class SaveProblem { Refused, Gone, PlantGone, Failed, Changed, BatchChanged, BatchGone }

/** The plant isn't as it was when the person chose what to do. */
internal class PlantChangedException : Exception("The plant was changed in the meantime.")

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
)

/**
 * One plant's page: it reads what the page shows and writes notes and care as the web does. It holds no Android and
 * no texts, so it is tested with the in-memory store. A tap while a write runs is ignored.
 */
internal class PlantPageSession(
    private val store: RecordStore,
    private val clock: Clock,
    private val zone: TimeZone,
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
) {
    @Volatile
    var state = PlantPageState(today = today(), signedIn = active.login != null)
        private set

    private val space = active.space
    // With no account everything is the person's own
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val reader = PlantReader(store, space, zone)
    private val key = RecordKey(space, RecordKinds.plants.name, plantId)
    private val reading = Mutex()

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
                val page = reader.page(plantId, language, active.personId, role, today())
                val stored = if (page == null) null else store.find(key)
                val departure = stored?.let { PlantDeparture.read(plantAsRead(it).data) }
                // The others in its pot name it
                val standing = stored?.let { PlantStanding.read(it, store.mentioning(space, RecordKinds.plants.name, plantId), zone) }
                update { it.copy(phase = if (page == null) PlantPagePhase.Gone else PlantPagePhase.Ready, page = page, today = today(), departure = departure, standing = standing) }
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
        bringBack: BringBackChoice = BringBackChoice(),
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
            fun note() = log.addNote(listOf(plantId), text, log.moment(day), back)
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

    suspend fun logCare(entry: PlantCareEntry) = write { context ->
        val writes = careWrites(context).logMany(listOf(plantId), entry).writes
        writes to if (entry.ownKindId == null && (entry.kind == CareKind.Watered || entry.kind == CareKind.ToppedUp)) watering(writes)
            else JustSaved.Care
    }

    suspend fun logReservoir(level: Int, day: LocalDate, notes: String?) = write { context ->
        careWrites(context).logReservoir(plantId, level, language == "da", day, notes) to JustSaved.Care
    }

    /** [correct] makes the correction from the entry as it is stored now. */
    suspend fun correctCare(logId: String, correct: (DiaryCare) -> PlantCareEntry) = write { context ->
        val (now) = stored<DiaryCare>(logId)
        listOf(careWrites(context).update(logId, correct(now))) to JustSaved.Correction
    }

    /** The same for a note and the day it is from, and its measurements. */
    suspend fun correctNote(
        entryId: String, measures: MeasureDraft = MeasureDraft(), bringBack: (DiaryNote) -> BringBackChoice? = { null },
        correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
    ) = write { context ->
        val (now, on) = stored<DiaryNote>(entryId)
        val (text, day) = correct(now, on)
        val entry = entry(entryId)
        val entries = MeasurementEntries(context, role, language == "da")
        val measurements = list(RecordKinds.measurements)
        val kinds = list(RecordKinds.ownMeasureKinds)
        val keeps = entries.keeps(entryId, measures, measurements, kinds)
        val corrected = PlantLogWrites(context, role)
            .correctEntry(plantId, entry, text, day, photosAndMeasurements(), keeps, bringBack = bringBack(now))
        corrected + entries.correct(entry, corrected, measures, measurements, kinds) to JustSaved.Correction
    }

    suspend fun delete(entry: DiaryEntry) = write { context ->
        when (entry) {
            is DiaryCare -> careWrites(context).delete(entry.id)
            is DiaryNote -> PlantLogWrites(context, role).deleteEntry(plantId, entry(entry.id),
                photosAndMeasurements() + list(RecordKinds.plants))
        } to JustSaved.Deletion
    }

    /** Marks how the plant left, or that it is back, with the plants in its pot: [changes] are the fields to set. */
    suspend fun setStatus(changes: JsonObject) = write { context ->
        val plants = list(RecordKinds.plants)
        val plant = plants.firstOrNull { it.key == key }?.takeUnless(MeasurementForm::isDeleted) ?: throw RecordGoneException()
        // One that was potted with another, or moved elsewhere, in the meantime can't leave from here
        val standing = checkNotNull(PlantStanding.read(plant, emptyList(), zone)) { "The plant can't be read." }
        if (!standing.isGone && !standing.inCollection) throw PlantChangedException()
        FullPlantFormWrites.setStatus(plant, changes, plants, role, context) to JustSaved.Status
    }

    /** One thing from the menu, planned from the records as they are now. */
    suspend fun act(action: PlantAction) = write { context ->
        val now = PlantFormRecords.read(store, space, active.person, zone)
        when (val outcome = PlantActionPlan.plan(action, plantId, now, role, context, language == "da", potName)) {
            is PlantActionOutcome.Save -> outcome.writes to JustSaved.Action(action)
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

    private suspend fun list(kind: RecordKind): List<RawRecord> = store.list(space, kind.name)

    private suspend fun careWrites(context: WriteContext) = PlantCareWrites(context, role,
        listOf(RecordKinds.plants, RecordKinds.feeds, RecordKinds.products, RecordKinds.ownCareKinds).flatMap { list(it) } + careLogs())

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
        val problem = try {
            withContext(Dispatchers.Default) {
                store.withPullLock {
                    val (writes, what) = plan(WriteContext(space, clock.now(), zone, active.personId, newId))
                    save(writes)
                    done = what
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            when (e) {
                is IllegalArgumentException -> SaveProblem.Refused
                is RecordGoneException -> SaveProblem.Gone
                is PlantChangedException -> SaveProblem.Changed
                else -> SaveProblem.Failed
            }
        }
        load()
        val refusal = if (problem == SaveProblem.Changed) Uuid.random().toString() else null
        update { it.copy(busy = false, saved = done, problem = problem, refusal = refusal, writes = it.writes + if (problem == null) 1 else 0) }
        return problem == null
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
