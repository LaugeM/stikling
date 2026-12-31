package app.stikling.round

import app.stikling.core.care.CareLog
import app.stikling.core.care.TimelineEntry
import app.stikling.core.model.Feed
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.Subject
import app.stikling.core.model.TimelineEvent
import app.stikling.ActiveRecords
import app.stikling.core.photos.covers
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.today.GoingRound
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PutOffs
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundCard
import app.stikling.core.today.RoundDay
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import app.stikling.core.today.WateringAnswers
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive

internal enum class RoundPhase {
    Loading,

    /** The records could not be read. */
    Failed,

    /** The room of a room round is not there any more. */
    RoomGone,

    /** There are no cards to go round. */
    Empty,

    /** There are cards: the card at [RoundSnapshot.pos] shows, or the end when [RoundSnapshot.done]. */
    Round,
}

/** Everything the round screen is built from, replaced as a whole after each change. */
internal data class RoundSnapshot(
    val phase: RoundPhase = RoundPhase.Loading,
    val roomName: String? = null,
    val backPlaceName: String? = null,
    val cards: List<RoundCard> = emptyList(),
    val days: List<RoundDay> = emptyList(),
    /** Care logs of the plants on the cards, read again after every write. */
    val careLogs: List<CareLog> = emptyList(),
    /** Indexes into [cards], in the order they are shown. */
    val queue: List<Int> = emptyList(),
    val pos: Int = 0,
    val leaveOutHand: Boolean = false,
    val skippedOnly: Boolean = false,
    val busy: Boolean = false,
    /** The type of what went wrong with the last answer, or with the load, never a message. */
    val failure: String? = null,
    val today: LocalDate = LocalDate(1, 1, 1),
    /** The id of the photo each plant or cutting is shown by, for those that have one. */
    val covers: Map<String, String> = emptyMap(),
    val canLookOver: Boolean = true,
) {
    val hasHand get() = cards.any(GoingRound::needsHand)

    fun restart(leaveOut: Boolean): RoundSnapshot {
        val order = GoingRound.queue(cards, leaveOut)
        return copy(
            queue = order, pos = GoingRound.positionIn(order, GoingRound.startAt(cards, days)),
            leaveOutHand = leaveOut, skippedOnly = false,
        )
    }

    fun skipped() = copy(
        queue = GoingRound.queue(cards, leaveOutHand).filter { !days[it].any },
        pos = 0,
        skippedOnly = true,
        failure = null,
    )

    /** Only for the open visit: unlike a bare id, this distinguishes a plant from a cutting with the same id. */
    val cardKey: String? get() = index?.let { cards[it].subject.visitKey }

    fun stayOn(key: String?): RoundSnapshot {
        if (key == null) return this
        // Older activity bundles have only the id. Never guess which of two cards they meant.
        val at = queue.indices.singleOrNull { pos ->
            val subject = cards[queue[pos]].subject
            subject.visitKey == key || subject.id == key
        }
        return if (at == null) this else copy(pos = at)
    }

    /**
     * The round without the card at [index], which is the one on screen. The cards after it keep their order and the
     * place in the round stays, so the next card comes up.
     */
    fun without(index: Int): RoundSnapshot {
        val rest = cards.filterIndexed { i, _ -> i != index }
        return copy(
            phase = if (rest.isEmpty()) RoundPhase.Empty else phase,
            cards = rest,
            days = days.filterIndexed { i, _ -> i != index },
            queue = queue.filter { it != index }.map { if (it > index) it - 1 else it },
            failure = null,
        )
    }

    val done get() = phase == RoundPhase.Round && pos >= queue.size
    val index get() = if (phase == RoundPhase.Round) queue.getOrNull(pos) else null
}

private val Subject.visitKey: String
    get() = when (this) {
        is Plant -> "plant:$id"
        is Propagation -> "propagation:$id"
    }

internal data class RoundProgress(val day: String?, val skipped: Boolean, val order: List<String>?)

/** A record the round meant to change is no longer stored. */
internal class RecordGoneException : Exception()

/**
 * One visit to the round: loads the cards in the web's order, answers each tap by writing the same records the web
 * writes, and keeps what the screen shows. It holds no Android and no texts, so it is tested with the in-memory store.
 *
 * Every answer runs on its own, and a tap while one runs is ignored. [changed] is called after every change of
 * [snapshot], from whichever thread made it. [failed] gets the exception of a failed load or answer, for the log.
 */
internal class RoundSession(
    private val store: RecordStore,
    private val request: RoundRequest,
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
    private val handDay: () -> String? = { null },
    private val saveHandDay: (String?) -> Unit = {},
) {
    @Volatile
    var snapshot = RoundSnapshot()
        private set

    private val space = active.space
    private val loader = TodayLoader(store, active.person, kept)

    // Only the plant and entry that started a wait in this visit can take it back.
    private val lookedOverWaits = mutableMapOf<Pair<String, String>, String>()
    private var endHandled = false

    // Read every time, as the phone can change zone while the round is open
    private val zone get() = zones()

    private fun today() = clock.now().toLocalDateTime(zone).date

    private fun update(change: (RoundSnapshot) -> RoundSnapshot) {
        snapshot = change(snapshot)
        changed()
    }

    /**
     * Reads the cards on entry, and again when a new day has begun. [keep] is the plant or cutting the round stays on
     * when it is still there.
     */
    suspend fun load(keep: String? = null, visit: RoundProgress? = null) {
        // A new day has an end of its own, so finishing it puts its round off too
        try {
            withContext(Dispatchers.Default) {
                val day = today()
                val sameDay = visit?.takeIf { it.day == day.toString() }
                val reviewing = sameDay?.skipped == true
                endHandled = reviewing
                val loaded = loader.load(space, day, zone)
                val room = request as? RoundRequest.Room
                if (room != null && loaded.places.find(room.placeId) == null) {
                    update { it.copy(phase = RoundPhase.RoomGone, today = day, backPlaceName = null) }
                    return@withContext
                }
                val on = loaded.settings.wateringReminder
                val order = sameDay?.order
                val cards = if (on && order != null && (request == RoundRequest.Due || request == RoundRequest.Next)) {
                    GoingRound.forSavedWatering(order, loaded, day, zone, language)
                } else when (request) {
                    RoundRequest.Due -> if (on) GoingRound.forDue(loaded, day, zone, language) else emptyList()
                    RoundRequest.Next -> if (on) GoingRound.forNext(loaded, day, zone, language) else emptyList()
                    RoundRequest.Back -> {
                        val sections = TodaySections.forDay(loaded, day, zone, language = language)
                        if (sections.holding) GoingRound.forBack(sections.backRows, loaded, day, zone) else emptyList()
                    }
                    is RoundRequest.Room -> GoingRound.forPlace(request.placeId, loaded, day, zone, language).let { cards ->
                        val start = request.startSpot(loaded.places)
                        if (start == null) cards else GoingRound.startingAt(cards, start, loaded.places)
                    }
                }
                val days = GoingRound.days(cards, loaded.careLogs, readTimeline(cards, day), day, zone)
                val covers = store.covers(space, cards.map { it.subject }, zone, failed)
                update {
                    it.copy(
                        phase = if (cards.isEmpty()) RoundPhase.Empty else RoundPhase.Round,
                        roomName = room?.let { r -> loaded.places.nameOf(r.placeId) },
                        backPlaceName = room?.backPlaceName(loaded.places),
                        cards = cards,
                        days = days,
                        careLogs = loaded.careLogs,
                        today = day,
                        covers = covers,
                        canLookOver = active.canEdit,
                    ).restart(cards.any(GoingRound::needsHand) && handDay() == day.toString())
                        .let { round -> if (reviewing) round.skipped() else round }
                        .stayOn(keep)
                }
                // Recreating a screen is never an answer, even if a pull finished the round.
                if (visit != null) return@withContext
                try {
                    checkEnd()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(e)
                    update { it.copy(failure = e.javaClass.simpleName) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { it.copy(phase = RoundPhase.Failed, failure = e.javaClass.name) }
        }
    }

    /** A meter reading for the card. Picking the reading already there does nothing, and it never moves on. */
    suspend fun reading(value: Int) {
        val (card, day) = current() ?: return
        val plant = card.subject as? Plant ?: return
        act {
            if (day.reading?.value == value) return@act emptyList()
            val replacing = day.reading?.let { store.find(RecordKey(space, RecordKinds.careLogs.name, it.id)) }
            // A helper may only change their own, so theirs is logged beside the one somebody else took
            listOf(RoundWrites.reading(plant.id, value, replacing?.takeIf(::mayChange), today(), context()))
        }
    }

    private fun mayChange(log: RawRecord) = active.canEdit ||
        HelperSync.maySend(log.key.kind, log.json, active.personId.orEmpty(), CollectionRole.Helper)

    /** Watered, Topped up or Refilled, and on to the next card. Tapped again, it is taken back. */
    suspend fun water() {
        val (card, day) = current() ?: return
        val plant = card.subject as? Plant ?: return
        val form = card.form ?: return
        val watered = day.wateredId
        if (watered != null) {
            act {
                // The feed logged with the watering is taken back with it, as CareService.UndoWateringAsync does
                val logs = store.list(space, RecordKinds.careLogs.name)
                if (logs.any { it.key.id == watered && !mayChange(it) }) throw SomeoneElsesException()
                PlantCareWrites(context(), active.role ?: CollectionRole.Editor, logs).undoWatering(watered)
            }
            return
        }
        var feed: Feed? = null
        act(step = 1, needsRedraw = {
            val inputs = loader.checkWatering(space, plant, zone)
            feed = inputs.feed
            inputs.form != form
        }) {
            val products = store.list(space, RecordKinds.products.name)
            // The feed is due or not by the care logs now, not by the ones read when the round began
            val now = TodayData(careLogs = snapshot.careLogs, feeds = listOfNotNull(feed))
            RoundWrites.water(plant, form, today(), now, products, context())
        }
    }

    /**
     * Looked over, and on to the next card. A plant that is due, not watered today and not read by a meter isn't
     * ready yet, so its reminder waits instead of telling anyone to water. Tapped again, both are taken back.
     */
    suspend fun lookedOver() {
        if (!active.canEdit) return alone { error("Editor access required") }
        val (card, day) = current() ?: return
        val looked = day.lookedOverId
        if (looked != null) {
            val owner = (card.subject as? Plant)?.let { it.id to looked }
            act(committed = { owner?.let { lookedOverWaits.remove(it) } }) {
                val entry = loader.timeline(space, zone).find {
                    it.id == looked && it.subjectType == card.subjectType && it.subjectId == card.subject.id &&
                        it.event == TimelineEvent.LookedOver
                } ?: throw RecordGoneException()
                val wait = owner?.let { lookedOverWaits[it] ?: waitStartedBy(card, entry) }
                val stored = store.find(RecordKey(space, RecordKinds.timeline.name, looked)) ?: throw RecordGoneException()
                // Taking the entry back also ends the wait it started.
                RoundWrites.delete(stored, context()) + listOfNotNull(wait?.let { putOff(it, today()) })
            }
            return
        }
        var started: Pair<String, String>? = null
        act(step = 1, committed = { started?.let { (id, key) -> lookedOverWaits[card.subject.id to id] = key } }) {
            val plant = card.subject as? Plant
            val guess = card.guess
            val wait = if (plant != null && card.dueNow && guess != null && day.wateredId == null) {
                WateringAnswers.notYet(plant, guess, day.reading?.value, today())?.also {
                    loader.checkWait(space, plant, zone)
                }
            } else null
            val waiting = wait?.let { (key, until) -> putOff(key, until) }
            val entry = RoundWrites.lookedOver(card.subject, context(), waiting) as RecordWrite.New
            started = wait?.let { (key, _) -> entry.record.key.id to key }
            listOfNotNull(entry, waiting)
        }
    }

    /** Writes nothing, but looks at the day and the stored card first, as the answers do. */
    suspend fun skip() {
        if (current() == null) return
        act(step = 1) { emptyList() }
    }

    /** Photos has committed the picture already. Never log or advance a second time here. */
    suspend fun photosAdded(id: String) {
        val subject = snapshot.index?.let { snapshot.cards[it].subject }?.takeIf { it.id == id } ?: return
        alone {
            check(canWrite())
            val cover = store.covers(space, listOf(subject), zone, failed)
            if (!refreshDays()) { reloadDay(snapshot); return@alone }
            update { it.copy(covers = it.covers - id + cover) }
        }
    }

    /** Rebuild a round across midnight or a zone change. Reading a new day's page is not a tap. */
    suspend fun refreshIfNewDay() {
        val s = snapshot
        if (s.busy || s.phase == RoundPhase.Loading || s.phase == RoundPhase.Failed || s.today == today()) return
        alone { reloadDay(s) }
    }

    private suspend fun reloadDay(s: RoundSnapshot) = load(
        keep = s.cardKey,
        visit = RoundProgress(s.today.toString(), false, null),
    )

    suspend fun back() {
        if (snapshot.today != today()) { refreshIfNewDay(); return }
        if (current() == null || snapshot.pos == 0) return
        alone { move(-1) }
    }

    /** The switch lasts for this day on this device. It never edits the marks on the plant. */
    suspend fun leaveOutHand(on: Boolean) {
        if (!snapshot.hasHand || snapshot.busy) return
        alone {
            val shown = snapshot
            val (writes, next) = store.saveWrites(::canWrite, saved, ::RecordGoneException) {
                if (!refreshDays()) return@saveWrites emptyList<RecordWrite>() to null
                val restarted = snapshot.restart(on)
                val reopen = active.canEdit && endHandled && (request as? RoundRequest.Room)?.daily == true && restarted.queue.isNotEmpty()
                val writes = if (reopen) listOf(putOff(PutOffs.DAILY_ROUND, shown.today)) else emptyList()
                if (shown.today != today()) return@saveWrites emptyList<RecordWrite>() to null
                writes to restarted
            }
            if (next == null || shown.today != today()) {
                reloadDay(shown)
                return@alone
            }
            if (writes.isNotEmpty()) endHandled = false
            check(isCurrent())
            saveHandDay(if (on) next.today.toString() else null)
            update { next }
        }
    }

    /** At the end: the cards with nothing logged today, from the start. */
    suspend fun goThroughSkipped() {
        val s = snapshot
        if (!s.done || s.busy) return
        update { it.skipped() }
    }

    private fun current(): Pair<RoundCard, RoundDay>? {
        val s = snapshot
        if (s.busy) return null
        val index = s.index ?: return null
        return s.cards[index] to s.days[index]
    }

    /**
     * Runs one answer alone: the write, then the day of each card worked out again from what is saved, then
     * [step] cards on. A failure shows as the status and leaves the card where it is.
     */
    private suspend fun act(
        step: Int = 0, committed: () -> Unit = {}, needsRedraw: suspend () -> Boolean = { false },
        build: suspend () -> List<RecordWrite>,
    ) = alone {
        val shown = snapshot
        val index = shown.index ?: return@alone
        val subject = shown.cards[index].subject
        if (shown.today != today()) {
            reloadDay(shown)
            return@alone
        }
        val finish = step > 0 && shown.pos + step == shown.queue.size && dailyRoundOpen()
        var rolledOver = false
        val answered = store.saveWrites(::canWrite, saved, ::RecordGoneException) {
            // The clock can cross midnight while an already-open card waits for the pull lock.
            if (shown.today != today()) {
                rolledOver = true
                return@saveWrites emptyList<RecordWrite>() to false
            }
            // A pull can change a card or turn Watered into an undo. Show the new state and wait for another tap.
            val current = loader.currentSubject(space, subject, zone)
            if (current != subject || needsRedraw()) {
                show(index, current)
                rolledOver = shown.today != today()
                return@saveWrites emptyList<RecordWrite>() to false
            }
            rolledOver = !refreshDays()
            if (rolledOver || shown.days[index] != snapshot.days[index]) {
                return@saveWrites emptyList<RecordWrite>() to false
            }
            val writes = build()
            val all = if (finish) writes + finishDailyRound(shown.today) else writes
            rolledOver = shown.today != today()
            if (rolledOver) return@saveWrites emptyList<RecordWrite>() to false
            all to true
        }.second
        if (!answered) {
            if (rolledOver || shown.today != today()) { reloadDay(shown); return@alone }
            checkEnd()
            return@alone
        }
        if (finish) endHandled = true
        committed()
        // The answer has been saved for the old day. Don't use its move or end on the new day's queue.
        if (!refreshDays()) { reloadDay(shown); return@alone }
        if (step != 0) move(step)
    }

    private suspend fun alone(block: suspend () -> Unit) {
        if (snapshot.busy) return
        update { it.copy(busy = true, failure = null) }
        try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            update { it.copy(failure = if (e is SomeoneElsesException) SOMEONE_ELSES else e.javaClass.simpleName) }
        }
        update { it.copy(busy = false) }
    }

    /**
     * The card at [index] was changed by a pull: [current] is what is stored now, or null when it is gone. Builds that
     * card again, or takes it off the round when it has left it, and keeps the place in the round.
     */
    private suspend fun show(index: Int, current: Subject?) {
        val day = snapshot.today
        if (day != today()) return
        val loaded = loader.load(space, day, zone)
        if (day != today()) return
        val old = snapshot.cards[index]
        val room = (request as? RoundRequest.Room)?.placeId
        val movedOut = room != null && current != null && !loaded.places.isIn(current.placeId, room)
        if (current == null || !GoingRound.stillHere(current) || movedOut) {
            update { it.without(index) }
            if (snapshot.phase == RoundPhase.Round) refreshDays()
            return
        }
        val card = GoingRound.refreshed(old, current, room, loaded, day, zone, language, keepDue = request == RoundRequest.Due || request == RoundRequest.Next)
        val cover = store.covers(space, listOf(current), zone, failed)
        update {
            it.copy(
                cards = it.cards.toMutableList().also { cards -> cards[index] = card },
                covers = it.covers - current.id + cover,
            )
        }
        // Marked as needing a hand now, with those left out: the card goes, the round stays where it is
        if (snapshot.leaveOutHand && GoingRound.needsHand(card)) {
            update { it.copy(queue = it.queue.filterIndexed { at, _ -> at != it.pos }) }
        }
        refreshDays()
    }

    /** Refresh answers only for these cards' day; a different day always needs a full load of the queue. */
    private suspend fun refreshDays(): Boolean {
        val s = snapshot
        if (s.today != today()) return false
        val ids = s.cards.mapNotNull { (it.subject as? Plant)?.id }.toSet()
        val logs = loader.careLogs(space, zone).filter { it.plantId in ids }
        val entries = readTimeline(s.cards, s.today)
        if (s.today != today()) return false
        update { it.copy(careLogs = logs, days = GoingRound.days(it.cards, logs, entries, s.today, zone)) }
        return true
    }

    private fun move(step: Int) {
        update {
            it.copy(pos = (it.pos + step).coerceIn(0, it.queue.size), failure = null)
        }
    }

    // Reaching the end of the daily round finishes it for the day. An empty round isn't an end.
    private suspend fun checkEnd() {
        val s = snapshot
        if (!s.done || s.queue.isEmpty() || !dailyRoundOpen()) return
        val finished = store.saveWrites(::canWrite, saved, ::RecordGoneException) {
            if (s.today != today()) return@saveWrites emptyList<RecordWrite>() to false
            val write = finishDailyRound(s.today)
            if (s.today != today()) return@saveWrites emptyList<RecordWrite>() to false
            listOf(write) to true
        }.second
        if (finished) endHandled = true
        if (s.today != today()) reloadDay(s)
    }

    private fun dailyRoundOpen() = active.canEdit && !endHandled && (request as? RoundRequest.Room)?.daily == true

    private suspend fun finishDailyRound(day: LocalDate) = putOff(PutOffs.DAILY_ROUND, day.plus(1, DateTimeUnit.DAY))

    /**
     * The wait a Looked over from an earlier visit or another device started, when nothing in this visit remembers it.
     * The entry and the wait are saved together, so a wait saved at another moment is left alone. One that was dated ahead
     * of the clock says nothing about the moment, and has the same updatedAt as the entry instead.
     */
    private suspend fun waitStartedBy(card: RoundCard, entry: TimelineEntry): String? {
        val plant = card.subject as? Plant ?: return null
        val guess = card.guess ?: return null
        val key = PutOffs.water(plant.id, guess.lastWatered)
        val saved = existingPutOff(key) ?: return null
        val stamp = RecordStamp.read(saved.json, zone) ?: return null
        val until = (saved.data.webField("until") as? JsonPrimitive)?.content ?: return null
        val looked = store.find(RecordKey(space, RecordKinds.timeline.name, entry.id))?.let { RecordStamp.read(it.json, zone) }
        val together = (stamp.updatedAt - entry.createdAt).absoluteValue <= 5.seconds || stamp.updatedAt == looked?.updatedAt
        return key.takeIf { !saved.isDeleted() && together && until > today().toString() }
    }

    private suspend fun putOff(key: String, until: LocalDate) =
        RoundWrites.putOff(key, until, existingPutOff(key), context())

    private suspend fun existingPutOff(key: String) =
        store.find(RecordKey(space, RecordKinds.putOffs.name, PutOffs.id(key)))

    private fun canWrite() = active.canLog && isCurrent()

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    /** Today's entries on the history of the cards, as the web's `Entries.GetSinceAsync(StartOfToday)`. */
    private suspend fun readTimeline(cards: List<RoundCard>, day: LocalDate): List<TimelineEntry> {
        val subjects = cards.map { it.subjectType to it.subject.id }.toSet()
        val start = day.atStartOfDayIn(zone)
        return loader.timeline(space, zone).filter { it.occurredAt >= start && (it.subjectType to it.subjectId) in subjects }
    }
}

/** A helper tapped a watering somebody else logged. Only an editor can take that back. */
private class SomeoneElsesException : IllegalStateException()

/** The [RoundSnapshot.failure] of it. */
internal const val SOMEONE_ELSES = "someone-elses"
