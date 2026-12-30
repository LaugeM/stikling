package app.stikling.core.watering

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.photos.covers
import app.stikling.core.propagations.PropagationCareWrites
import app.stikling.core.settings.*
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.*

sealed interface WaterTap {
    data object Dry : WaterTap
    data object Damp : WaterTap
    data class Reading(val value: Int) : WaterTap
    data object Water : WaterTap
    data object Undo : WaterTap
}

/** The web pass on already stored records. The app calls [plan] under the same pull lock as the batch write. */
class WaterPassRecords(
    private val store: RecordStore, private val space: RecordSpace, private val person: RecordSpace,
    private val personId: String?, private val role: CollectionRole, kept: ReadRecords, private val language: String,
    private val clock: Clock = Clock.System, private val zoneOf: () -> TimeZone = TimeZone::currentSystemDefault,
) {
    private val loader = TodayLoader(store, person, kept)
    private fun context(space: RecordSpace) = WriteContext(space, clock.now(), zoneOf(), personId) { Uuid.random().toString() }
    fun day() = clock.now().toLocalDateTime(zoneOf()).date
    fun mayEdit(raw: RawRecord?) = raw != null && HelperSync.maySend(raw.key.kind, raw.json, personId.orEmpty(), role)

    suspend fun read(): WaterBook {
        require(role == CollectionRole.Editor || role == CollectionRole.Helper && personId != null)
        val ctx = context(space)
        val day = ctx.now.toLocalDateTime(ctx.zone).date
        val data = loader.load(space, day, ctx.zone)
        val pass = WateringPass(data, day, language)
        val due = TodaySections.forDay(data, day, ctx.zone, ctx.now, language).shown().waterNow.map { it.plant.id }.distinct()
        val options = data.feeds.filter { !it.isDeleted && it.products.isNotEmpty() }.sortedWith(compareBy(displayNameOrder(language)) { it.name.orEmpty() })
        fun List<RawRecord>.byId() = associateBy { it.key.id }
        // An unknown personal preference does not make the collection unwaterable. A save is still strictly checked.
        val check = try { SyncedSettingsLoader(store, space, ctx.copy(space = person)).waterCheck() }
        catch (_: IllegalArgumentException) { null } ?: if (data.careLogs.any { it.kind == CareKind.MoistureReading }) WaterCheck.Meter else WaterCheck.Soil
        val covers = store.covers(space, data.activePlants + data.activeCuttings, ctx.zone) { }
        return WaterBook(day, data, pass, due, options, check, store.list(space, "plants").byId(),
            store.list(space, "careLogs").byId(), store.list(space, "propagationCareLogs").byId(), covers)
    }

    /** After a local answer, reread only the records that transaction touched. A pull still gets a full refresh. */
    suspend fun after(book: WaterBook, writes: List<RecordWrite>): WaterBook {
        if (day() != book.day) return read()
        if (writes.isEmpty()) return book
        val keys = writes.map { when (it) {
            is RecordWrite.New -> it.record.key
            is RecordWrite.Edit -> it.key
        } }.toSet()
        check(keys.all { it.space == space })
        val changed = keys.mapNotNull { store.find(it) }
        val reader = RecordReader(zoneOf())
        val plants = keys.filter { it.kind == "careLogs" }.mapTo(mutableSetOf()) { it.id }
        val cuttings = keys.filter { it.kind == "propagationCareLogs" }.mapTo(mutableSetOf()) { it.id }
        val plantLogs = changed.filter { it.key.kind == "careLogs" }
        val cuttingLogs = changed.filter { it.key.kind == "propagationCareLogs" }
        val data = book.data.copy(
            careLogs = if (plants.isEmpty()) book.data.careLogs else book.data.careLogs.filterNot { it.id in plants } +
                plantLogs.mapNotNull { reader.decode<CareLog>(it.data) },
            propagationCareLogs = if (cuttings.isEmpty()) book.data.propagationCareLogs else book.data.propagationCareLogs.filterNot { it.id in cuttings } +
                cuttingLogs.mapNotNull { reader.decode<PropagationCareLog>(it.data) },
            putOffs = if (keys.none { it.kind == "putOffs" }) book.data.putOffs else PutOffs(
                store.list(space, "putOffs").mapNotNull { reader.decode<PutOff>(it.data) }, book.day),
        )
        return book.copy(data = data, pass = WateringPass(data, book.day, language),
            logs = if (plants.isEmpty()) book.logs else book.logs - plants + plantLogs.associateBy { it.key.id },
            cuttingLogs = if (cuttings.isEmpty()) book.cuttingLogs else book.cuttingLogs - cuttings + cuttingLogs.associateBy { it.key.id })
    }

    /** Returns false if the shown card is stale. An empty successful plan is a check by feel or an unchanged reading. */
    suspend fun plan(book: WaterBook, card: WaterCard, visit: WaterVisit, tap: WaterTap): Pair<List<RecordWrite>, Boolean> {
        require(role == CollectionRole.Editor || role == CollectionRole.Helper && personId != null)
        val ctx = context(space)
        val day = ctx.now.toLocalDateTime(ctx.zone).date
        val skip = emptyList<RecordWrite>() to false
        if (day != book.day) return skip
        val id = card.subject.id
        val now = loader.currentSubject(space, card.subject, ctx.zone)
        if (now == null || now != card.subject) return skip
        val reader = RecordReader(ctx.zone)
        if (visit.due == null) {
            // Moving a spot to another room can move this card without changing the plant or cutting itself.
            val expected = book.data.places.roomOf(now.placeId)?.id ?: EMPTY_ID
            val actual = now.placeId?.let { place ->
                Places(store.list(space, "places").mapNotNull { reader.decode<Place>(it.data, keepMerges = true) }).roomOf(place)?.id
            } ?: EMPTY_ID
            if (actual != expected || actual !in visit.rooms) return skip
        } else if (now !is Plant || id !in visit.due) return skip
        val all = store.mentioning(space, card.kind, id).filter {
            guid(it.data.webField(if (card.row != null) "plantId" else "propagationId").string) == id
        }
        fun find(id: String?) = all.find { it.key.id == id }
        if (now is Propagation) {
            val batch = store.find(RecordKey(space, "propagations", id)) ?: return skip
            val logs = all.mapNotNull { reader.decode<PropagationCareLog>(it.data) }
            val live = WateringPass(TodayData(propagations = listOf(now), propagationCareLogs = logs), day).cutting(now)
            if (card.cutting != live || !now.isActive || now.medium !in listOf(GrowingMedium.Soil, GrowingMedium.OrchidBark))
                return skip
            fun log(kind: PropagationCareKind, value: Int? = null) =
                PropagationCareWrites.log(batch, kind, day, value, null, emptyList(), role, ctx)
            val writes = when {
                tap == WaterTap.Undo && live.doneTodayId != null -> PropagationCareWrites.delete(checkNotNull(find(live.doneTodayId)), role, ctx)
                live.doneTodayId != null -> emptyList()
                tap == WaterTap.Water -> listOf(log(PropagationCareKind.Watered))
                tap is WaterTap.Reading && live.reading?.value != tap.value -> {
                    val before = find(live.reading?.id)
                    listOf(if (before == null) log(PropagationCareKind.MoistureReading, tap.value)
                        else PropagationCareWrites.correctReading(before, id, tap.value, role, ctx))
                }
                else -> emptyList()
            }
            return writes to true
        }
        val plant = now as Plant
        if (!plant.inCollection) return skip
        val row = checkNotNull(card.row)
        val logs = all.mapNotNull { reader.decode<CareLog>(it.data) }
        val refs = listOfNotNull(plant.innerPotId, plant.outerPotId).distinct()
        val pots = refs.mapNotNull { store.find(RecordKey(space, "pots", it))?.let { raw -> reader.decode<Pot>(raw.data) } }.associateBy { it.id }
        val chosen = visit.choices.feed(row, book.options)
        val feeds = listOfNotNull(plant.wateringFeedId, chosen?.id).distinct().mapNotNull {
            store.find(RecordKey(space, "feeds", it))?.let { raw -> reader.decode<Feed>(raw.data) }
        }
        val key = PutOffs.water(id, WateringGuess.waterings(plant.care(), logs).lastOrNull())
        val storedWait = store.find(RecordKey(space, "putOffs", PutOffs.id(key)))
        val waits = listOfNotNull(storedWait?.let { reader.decode<PutOff>(it.data) })
        val data = TodayData(plants = listOf(plant), potsById = pots, careLogs = logs, feeds = feeds, putOffs = PutOffs(waits, day))
        val fresh = WateringPass(data, day).row(plant)
        if (row != fresh || visit.choices.feed(fresh, feeds) != chosen) return skip
        fun wait(until: LocalDate) = RoundWrites.putOff(key, until, storedWait, ctx)
        val writes = when {
            tap == WaterTap.Undo && row.doneTodayId != null -> PlantCareWrites(ctx, role, all).undoWatering(checkNotNull(row.doneTodayId))
            row.doneTodayId != null -> emptyList()
            tap == WaterTap.Water -> RoundWrites.waterWithFeed(id, row.form, day, chosen, if (chosen == null) emptyList() else store.list(space, "products"), ctx)
            row.form != WateringForm.TopWatered -> emptyList()
            tap is WaterTap.Reading && row.reading?.value != tap.value -> buildList {
                val before = find(row.reading?.id)
                require(before == null || mayEdit(before))
                add(RoundWrites.reading(id, tap.value, before, day, ctx))
                if (role == CollectionRole.Editor && row.stillDamp && tap.value <= row.waterAt) add(wait(day))
            }
            tap == WaterTap.Dry && role == CollectionRole.Editor && row.stillDamp -> listOf(wait(day))
            tap == WaterTap.Damp && role == CollectionRole.Editor && !row.stillDamp -> {
                loader.checkWait(space, plant, ctx.zone)
                val guess = WateringRound(loader.load(space, day, ctx.zone), day, ctx.zone).guessFor(plant)
                listOfNotNull(WateringAnswers.notYet(plant, guess, null, day)?.let { wait(it.second) })
            }
            else -> emptyList()
        }
        return writes to true
    }
}
