package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.core.care.TimelineActivity
import app.stikling.core.care.WateringForm
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.Plant
import app.stikling.core.photos.covers
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.care.AwayTime
import app.stikling.core.today.GoingRound
import app.stikling.core.today.OnePlant
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.WateringForms
import app.stikling.core.today.dataAsRead
import app.stikling.core.today.WriteContext
import app.stikling.plants.SaveProblem
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class OnePlantPhase {
    Loading,

    /** The records could not be read. */
    Failed,

    /** Away or quiet time, when there is nothing to look at. */
    Away,

    /** There is no plant to pick, and none was shown in this visit. */
    None,

    /** Every plant was shown in this visit. */
    All,

    /** A plant is shown. */
    Plant,
}

/** Everything the Just one plant screen is built from, replaced as a whole after each change. */
internal data class OnePlantSnapshot(
    val phase: OnePlantPhase = OnePlantPhase.Loading,
    val plant: Plant? = null,
    /** The room or spot the plant is in. */
    val place: String? = null,
    val form: WateringForm? = null,
    val lookedOver: Boolean = false,
    val watered: Boolean = false,
    /** Looked over is offered: it is an editor's, since the server takes only notes from a helper. */
    val canLookOver: Boolean = false,
    val busy: Boolean = false,
    /** The type of what went wrong with the last answer, or with the load, never a message. */
    val failure: String? = null,
    /** Why the last note wasn't saved. */
    val noteProblem: SaveProblem? = null,
    /** A note on this plant was saved in this visit. */
    val noted: Boolean = false,
    /** The id of the photo the plant is shown by, or null when it has none. */
    val photoId: String? = null,
    val today: LocalDate = LocalDate(1, 1, 1),
)

/** The plant a note was for is deleted. */
private class PlantGoneException : Exception()

/**
 * One visit to Just one plant, as the web's page: the plant to look at comes from [OnePlant], Looked over and Water
 * write what the web writes, and One more picks another without ever repeating a plant. It holds no Android and no
 * texts, so it is tested with the in-memory store. A tap while an answer runs is ignored.
 */
internal class OnePlantSession(
    private val store: RecordStore,
    private val clock: Clock,
    private val zones: () -> TimeZone,
    private val language: String,
    private val newId: () -> String = { Uuid.random().toString() },
    private val failed: (Exception) -> Unit = {},
    private val changed: () -> Unit = {},
    private val active: ActiveRecords = ActiveRecords(),
    private val isCurrent: () -> Boolean = { true },
    private val saved: () -> Unit = {},
    /** The visit Android stopped, to go on with. */
    private val earlier: OnePlantVisit? = null,
    private val kept: ReadRecords = ReadRecords(),
) {
    @Volatile
    var snapshot = OnePlantSnapshot()
        private set

    private val space = active.space
    private val loader = TodayLoader(store, active.person, kept)
    private var data = TodayData()

    // The plants shown in this visit. They are only kept for the visit, never as a record.
    @Volatile
    private var seen = earlier?.seen.orEmpty()

    @Volatile
    private var answers = earlier?.answers ?: OnePlantAnswers()

    // Read every time, as the phone can change zone while the page is open
    private val zone get() = zones()

    private fun today() = clock.now().toLocalDateTime(zone).date

    // A photo can arrive while an answer runs, so changes are made one at a time
    @Synchronized
    private fun update(change: (OnePlantSnapshot) -> OnePlantSnapshot) {
        snapshot = change(snapshot).copy(today = today())
        changed()
    }

    /** What to save in case Android stops the app. */
    @Synchronized
    fun visit(): OnePlantVisit? = with(snapshot) {
        if (phase == OnePlantPhase.Loading || phase == OnePlantPhase.Failed) earlier
        else OnePlantVisit(plant?.id, seen, lookedOver, watered, today(), answers)
    }

    suspend fun load() {
        try {
            withContext(Dispatchers.Default) { readAndPick(earlier) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { it.copy(phase = OnePlantPhase.Failed, failure = e.javaClass.name) }
        }
    }

    /** Picks another plant. Looks over made in this visit count, so a plant just seen goes to the back. */
    suspend fun oneMore() = alone { readAndPick() }

    /** Looked over. It can't be taken back here, and the plant stays on screen. */
    suspend fun lookedOver() = onPlant { plant ->
        check(active.canRound)
        if (snapshot.lookedOver) return@onPlant
        if (isDeleted(RecordKinds.timeline.name, answers.lookedOver)) answers = answers.copy(lookedOver = newId())
        if (!isStored(RecordKinds.timeline.name, answers.lookedOver)) {
            write(listOf(RoundWrites.lookedOver(plant, context().copy(newId = { answers.lookedOver }))))
        }
        update { it.copy(lookedOver = true) }
    }

    /** The watering the plant's own way of watering logs, as the web's Today does. */
    suspend fun water() = onPlant { plant ->
        if (snapshot.watered) return@onPlant
        val form = checkNotNull(snapshot.form)
        loader.checkWatering(space, plant, zone)
        val products = store.list(space, RecordKinds.products.name)
        // The feed is due or not by the care logs now, not by the ones read when the page opened
        val now = data.copy(careLogs = loader.careLogs(space, zone))
        if (isDeleted(RecordKinds.careLogs.name, answers.watered)) answers = answers.copy(watered = newId())
        if (!isStored(RecordKinds.careLogs.name, answers.watered)) {
            // The watering is the first record, and a feed along with it gets an id of its own
            val ids = generateSequence(answers.watered) { newId() }.iterator()
            write(RoundWrites.water(plant, form, today(), now, products, context().copy(newId = ids::next)))
        }
        update { it.copy(watered = true) }
    }

    private suspend fun isStored(kind: String, id: String) = store.find(RecordKey(space, kind, id))?.isDeleted() == false

    /** Deleted on another device since. What is saved now gets a new id, so that deletion can't take it too. */
    private suspend fun isDeleted(kind: String, id: String) = store.find(RecordKey(space, kind, id))?.isDeleted() == true

    /**
     * A note on the plant it was written about. It doesn't depend on anything else about the plant, so a plant a pull
     * has changed still gets it. The same note sent again is already saved. True when it is.
     */
    suspend fun addNote(note: OnePlantNote): Boolean {
        var done = false
        alone(note = true) {
            saveNote(note)
            done = true
        }
        return done
    }

    private suspend fun saveNote(note: OnePlantNote) {
        store.withPullLock {
            val plant = store.find(RecordKey(space, RecordKinds.plants.name, note.plantId))
            if (plant == null || plant.isDeleted()) throw PlantGoneException()
            val day = note.day ?: today()
            require(day <= today())
            require(note.bringBack.isValid(day, today()))
            val back = note.bringBack.resolve(day, today())
            // With no account everything is the person's own
            val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
            fun entry(context: WriteContext) = with(PlantLogWrites(context, role)) {
                addNote(listOf(note.plantId), note.text, moment(day), back)
            }
            val writes = entry(context().copy(newId = { note.id }))
            val before = store.find(RecordKey(space, RecordKinds.timeline.name, note.id))
            when {
                before == null -> write(writes)
                // Changed after it was saved and before the app was stopped, so it is a note of its own. The id comes
                // from what it says, so that one is also only saved once.
                // No day means today, and one written as today keeps being that after midnight
                before.dataAsRead()["text"] != (writes.single() as RecordWrite.New).record.data["text"] ||
                    before.day("occurredAt") != (note.day ?: before.day("createdAt")) ||
                    (before.dataAsRead()["comesBackOn"] as? JsonPrimitive)?.contentOrNull != before.day("createdAt")?.let { made ->
                        note.bringBack.resolve(note.day ?: made, made)?.toString()
                    } -> {
                    val typed = "${note.id}|${note.day}|${note.text}" + back?.let { "|${note.bringBack.typed}" }.orEmpty()
                    val own = UUID.nameUUIDFromBytes(typed.encodeToByteArray()).toString()
                    if (!isStored(RecordKinds.timeline.name, own)) write(entry(context().copy(newId = { own })))
                }
            }
        }
        update { it.copy(noted = it.plant?.id == note.plantId) }
    }

    /** Reads again which photo the plant on screen is shown by. Another device may have picked one, or it was just added. */
    suspend fun refreshPhoto() {
        val plant = snapshot.plant ?: return
        val photoId = withContext(Dispatchers.Default) { photoOf(plant) }
        update { if (it.plant?.id == plant.id) it.copy(photoId = photoId) else it }
    }

    private suspend fun photoOf(plant: Plant) = store.covers(space, listOf(plant), zone, failed)[plant.id]

    // Read again for every plant, as a sync may have deleted one or started away time since the last
    private suspend fun readAndPick(earlier: OnePlantVisit? = null) {
        data = loader.load(space, today(), zone)
        if (AwayTime.current(data.stretches, today()) != null) {
            update { it.copy(phase = OnePlantPhase.Away, plant = null) }
            return
        }
        // The plant that was on screen, also when a note or photo on it now means it wouldn't be picked
        val plant = data.plants.find { it.id == earlier?.plantId }?.takeIf(GoingRound::stillHere)
        if (earlier == null || plant == null) return pick()
        val sameDay = earlier.day == today()
        if (!sameDay) answers = OnePlantAnswers()
        show(plant, lookedOver = sameDay && earlier.lookedOver, watered = sameDay && earlier.watered)
    }

    private suspend fun pick() {
        val last = TimelineActivity.lastBefore(loader.timeline(space, zone), clock.now() + 1.days)
        val plant = OnePlant.pick(data.plants, last, data.stretches, today(), zone, language, seen)
        if (plant == null) {
            update { it.copy(phase = if (seen.isEmpty()) OnePlantPhase.None else OnePlantPhase.All, plant = null) }
            return
        }
        seen += plant.id
        answers = OnePlantAnswers()
        show(plant)
    }

    private suspend fun show(plant: Plant, lookedOver: Boolean = false, watered: Boolean = false) {
        val photoId = photoOf(plant)
        update {
            it.copy(
                phase = OnePlantPhase.Plant, plant = plant, place = data.places.nameOf(plant.placeId),
                form = WateringForms.of(plant, data.potsById), lookedOver = lookedOver, watered = watered,
                canLookOver = active.canRound, failure = null, noteProblem = null,
                noted = it.noted && it.plant?.id == plant.id, photoId = photoId,
            )
        }
    }

    /**
     * Runs one answer for the plant on screen, under the lock the pulls take, after reading the plant again. A plant a
     * pull has changed is shown as it is now and the tap is not applied. One that has gone is replaced by another.
     */
    private suspend fun onPlant(block: suspend (Plant) -> Unit) {
        val plant = snapshot.plant ?: return
        alone {
            store.withPullLock {
                val current = loader.currentSubject(space, plant, zone)
                // The first photo on a plant sets its cover, which changes nothing the page shows but the photo
                if (current is Plant && current.copy(updatedAt = plant.updatedAt, createdAt = plant.createdAt) == plant) {
                    block(current)
                } else {
                    data = loader.load(space, today(), zone)
                    // What was logged here is still logged, so it isn't offered again
                    if (current is Plant && GoingRound.stillHere(current)) show(current, snapshot.lookedOver, snapshot.watered)
                    else pick()
                }
            }
        }
    }

    /** Runs [block] alone: a tap while it runs is ignored, and a failure shows as the status. */
    private suspend fun alone(note: Boolean = false, block: suspend () -> Unit) {
        if (snapshot.busy) return
        update { it.copy(busy = true, failure = null, noteProblem = null, noted = it.noted && !note) }
        try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { it.copy(failure = e.javaClass.simpleName, noteProblem = if (note) problem(e) else null) }
        }
        update { it.copy(busy = false) }
    }

    private fun problem(e: Exception) = when (e) {
        is IllegalArgumentException -> SaveProblem.Refused
        is PlantGoneException -> SaveProblem.PlantGone
        else -> SaveProblem.Failed
    }

    private fun RawRecord.day(field: String) = (dataAsRead()[field] as? JsonPrimitive)?.contentOrNull
        ?.let { Instant.parseOrNull(it) }?.toLocalDateTime(zone)?.date

    private fun RawRecord.isDeleted() = MeasurementForm.isDeleted(this)

    private suspend fun write(writes: List<RecordWrite>) {
        val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
        check(active.canLog && isCurrent())
        if (created.isNotEmpty()) {
            store.saveLocal(created)
            saved()
        }
        for (edit in writes.filterIsInstance<RecordWrite.Edit>()) {
            check(isCurrent())
            store.edit(edit.key, edit.edits) ?: throw RecordGoneException()
            saved()
        }
    }

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)
}
