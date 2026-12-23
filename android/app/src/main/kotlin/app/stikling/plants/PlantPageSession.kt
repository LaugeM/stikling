package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.core.care.CareKind
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.plants.PlantPage
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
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
    data object Correction : JustSaved
    data object Deletion : JustSaved
    data object Undone : JustSaved
    /** That it left, or that it is back. */
    data object Status : JustSaved
}

internal enum class SaveProblem { Refused, Gone, PlantGone, Failed }

internal data class PlantPageState(
    val phase: PlantPagePhase = PlantPagePhase.Loading,
    val page: PlantPage? = null,
    val today: LocalDate,
    /** How it left, for the sheet that changes it. Null when this version can't read the plant well enough to change it. */
    val departure: PlantDeparture? = null,
    val busy: Boolean = false,
    val saved: JustSaved? = null,
    val problem: SaveProblem? = null,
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
) {
    @Volatile
    var state = PlantPageState(today = today())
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
            val page = withContext(Dispatchers.Default) { reader.page(plantId, language, active.personId, role, today()) }
            val departure = if (page == null) null else store.find(key)?.let { PlantDeparture.read(it.data) }
            update { it.copy(phase = if (page == null) PlantPagePhase.Gone else PlantPagePhase.Ready, page = page, today = today(), departure = departure) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { if (it.page == null) it.copy(phase = PlantPagePhase.Failed) else it }
        }
    }

    fun messageSeen() = update { it.copy(saved = null, problem = null) }

    suspend fun addNote(text: String, day: LocalDate) = write { context ->
        val log = PlantLogWrites(context, role)
        require(day <= today())
        log.addNote(listOf(plantId), text, log.moment(day)) to JustSaved.Note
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

    suspend fun correctCare(logId: String, entry: PlantCareEntry) = write { context ->
        listOf(careWrites(context).update(logId, entry)) to JustSaved.Correction
    }

    suspend fun correctNote(entryId: String, text: String?, day: LocalDate) = write { context ->
        PlantLogWrites(context, role).correctEntry(plantId, entry(entryId), text, day, photosAndMeasurements()) to JustSaved.Correction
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
        val plant = plants.firstOrNull { it.key == key } ?: throw RecordGoneException()
        FullPlantFormWrites.setStatus(plant, changes, plants, role, context) to JustSaved.Status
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
        val feeds = plant?.data?.get("wateringFeedId").let { it != null && it !is JsonNull }
        return if (feeds) list(RecordKinds.careLogs) else store.mentioning(space, RecordKinds.careLogs.name, plantId)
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
            state = state.copy(busy = true, saved = null, problem = null)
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
                else -> SaveProblem.Failed
            }
        }
        load()
        update { it.copy(busy = false, saved = done, problem = problem, writes = it.writes + if (problem == null) 1 else 0) }
        return problem == null
    }

    private suspend fun save(writes: List<RecordWrite>) {
        // All in one write, so an entry never goes without its photos
        val records = writes.map {
            when (it) {
                is RecordWrite.New -> it.record
                is RecordWrite.Edit -> (store.find(it.key) ?: throw RecordGoneException()).edit(it.edits)
            }
        }
        check(active.canLog && isCurrent())
        if (records.isEmpty()) return
        store.saveLocal(records)
        saved()
    }
}
