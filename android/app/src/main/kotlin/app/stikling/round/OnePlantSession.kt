package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.core.care.TimelineActivity
import app.stikling.core.care.WateringForm
import app.stikling.core.model.Plant
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.care.AwayTime
import app.stikling.core.today.GoingRound
import app.stikling.core.today.OnePlant
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.WateringForms
import app.stikling.core.today.WriteContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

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
)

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
    private val kept: ReadRecords = ReadRecords(),
) {
    @Volatile
    var snapshot = OnePlantSnapshot()
        private set

    private val space = active.space
    private val loader = TodayLoader(store, active.person, kept)
    private var data = TodayData()

    // The plants shown in this visit, held here and nowhere else
    private val seen = mutableSetOf<String>()

    // Read every time, as the phone can change zone while the page is open
    private val zone get() = zones()

    private fun today() = clock.now().toLocalDateTime(zone).date

    private fun update(change: (OnePlantSnapshot) -> OnePlantSnapshot) {
        snapshot = change(snapshot)
        changed()
    }

    suspend fun load() {
        try {
            withContext(Dispatchers.Default) { readAndPick() }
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
        write(listOf(RoundWrites.lookedOver(plant, context())))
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
        write(RoundWrites.water(plant, form, today(), now, products, context()))
        update { it.copy(watered = true) }
    }

    // Read again for every plant, as a sync may have deleted one or started away time since the last
    private suspend fun readAndPick() {
        data = loader.load(space, today(), zone)
        if (AwayTime.current(data.stretches, today()) != null) {
            update { it.copy(phase = OnePlantPhase.Away, plant = null) }
        } else {
            pick()
        }
    }

    private suspend fun pick() {
        val last = TimelineActivity.lastBefore(loader.timeline(space, zone), clock.now() + 1.days)
        val plant = OnePlant.pick(data.plants, last, data.stretches, today(), zone, language, seen)
        if (plant == null) {
            update { it.copy(phase = if (seen.isEmpty()) OnePlantPhase.None else OnePlantPhase.All, plant = null) }
            return
        }
        seen += plant.id
        show(plant)
    }

    private fun show(plant: Plant) = update {
        it.copy(
            phase = OnePlantPhase.Plant, plant = plant, place = data.places.nameOf(plant.placeId),
            form = WateringForms.of(plant, data.potsById), lookedOver = false, watered = false,
            canLookOver = active.canRound, failure = null,
        )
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
                if (current != plant) {
                    data = loader.load(space, today(), zone)
                    if (current is Plant && GoingRound.stillHere(current)) show(current) else pick()
                } else {
                    block(plant)
                }
            }
        }
    }

    /** Runs [block] alone: a tap while it runs is ignored, and a failure shows as the status. */
    private suspend fun alone(block: suspend () -> Unit) {
        if (snapshot.busy) return
        update { it.copy(busy = true, failure = null) }
        try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { it.copy(failure = e.javaClass.simpleName) }
        }
        update { it.copy(busy = false) }
    }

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
