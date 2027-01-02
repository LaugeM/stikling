package app.stikling.stocktake

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.shelves.StocktakeDepartureEdit
import app.stikling.core.shelves.StocktakeChanged
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.storage.saveWrites
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.shelves.StocktakeCard
import app.stikling.core.shelves.StocktakePosition
import app.stikling.core.shelves.StocktakeResultSeen
import app.stikling.core.shelves.StocktakeSeenMark
import app.stikling.core.shelves.StocktakePageLoader
import app.stikling.core.shelves.StocktakePageRules
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import java.util.UUID
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private fun StocktakeCard.todayFingerprint() = todayRows.associate {
    it.key.id to UUID.nameUUIDFromBytes(it.json.encodeToByteArray()).toString()
}

/** A tap is a request to set or clear the answer the walker saw, not a toggle at retry time. */
@Serializable
internal data class WalkAnswer(val spaceId: String, val plantId: String, val date: LocalDate, val seen: StocktakeSeenMark?,
    val choice: StocktakeAnswer, val observedRows: Map<String, String>, val position: StocktakePosition? = null) {
    constructor(card: StocktakeCard, date: LocalDate, choice: StocktakeAnswer) :
        this(card.raw.key.space.id, card.raw.key.id, date, card.seenMark, choice, card.todayFingerprint(), card.position)
    val clear get() = seen?.on == date && seen.answer == choice
}

/** The receipt belongs to one form and its exact submitted choices, not just to a plant. */
@Serializable
internal data class WalkDeparture(val receipt: String, val spaceId: String, val plantId: String, val name: String, val fromMissing: Boolean,
    val initial: PlantDeparture, val form: PlantDeparture = initial,
    val original: String, val companions: List<String>, val submittedIds: Set<String> = emptySet(),
    val resultSeen: StocktakeResultSeen? = null,
    /** Local only: the result from the refused save, shown before the next tap. The original plant stays intact. */
    val reviewed: StocktakeResultSeen? = null, val reviewedLocation: String? = null) {
    // A random form id keeps distinct departures separate. After a lost acknowledgement the same saved choices
    // must find the same history entry; newly typed words or a different price must never claim that receipt.
    val requestId: String get() = receiptFor(EditAnswers())
    fun receiptFor(answers: EditAnswers): String {
        // A different choice in a newer-version question is a different submission too.
        val picks = answers.picks.toSortedMap().map { (key, p) ->
            listOf(key, p.choice.name, p.mine.toString(), p.newer.toString())
        }
        val intent = listOf(receipt, spaceId, plantId, Json.encodeToString(form), answers.bringBack.toString(), Json.encodeToString(picks))
        return UUID.nameUUIDFromBytes(Json.encodeToString(intent).encodeToByteArray()).toString()
    }

    fun submitted(answers: EditAnswers = EditAnswers()) = copy(submittedIds = submittedIds + receiptFor(answers))

    companion object {
        fun open(card: StocktakeCard, fromMissing: Boolean, id: String = Uuid.random().toString()): WalkDeparture? {
            val form = StocktakePageRules.openGone(card, fromMissing) ?: return null
            return WalkDeparture(id, card.raw.key.space.id, card.raw.key.id, card.name, fromMissing, form,
                original = card.raw.json, companions = card.companions.map { it.json },
                resultSeen = card.seenResult)
        }
    }
}

private fun RawRecord.requireOwnId() = StocktakeDepartureEdit.checked(this)

internal typealias WalkChanged = StocktakeChanged
internal class WalkGone : Exception()
internal class WalkResultChanged(val result: StocktakeResultSeen, val location: String?) : StocktakeChanged()

internal class StocktakeSession(
    private val store: RecordStore,
    private val owner: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val current: () -> Boolean,
    private val notify: () -> Unit,
) {
    private val space = owner.space
    private val checked = object : RecordStore by store {
        override suspend fun list(space: RecordSpace, kind: String) = store.list(space, kind).onEach { it.requireOwnId() }
    }
    private fun permitted() = check(owner.canEdit && current()) { "The collection is not open for editing." }
    private fun context(first: String? = null): WriteContext {
        var next = first
        return WriteContext(space, clock.now(), zone, owner.personId) {
            next?.also { next = null } ?: Uuid.random().toString()
        }
    }

    suspend fun load(language: String) = store.withPullLock {
        permitted()
        StocktakePageLoader(checked, space, zone).load(clock.now().toLocalDateTime(zone).date, language, CollectionRole.Editor)
            .also { permitted() }
    }

    suspend fun dateStyle(): DateStyle = store.withPullLock {
        permitted()
        val latest = SettingsReader(store.latestSettings(owner.person, zone)?.data)
        (latest.choice("dates", DateStyle.entries) ?: DateStyle.DayFirst).also { permitted() }
    }

    private suspend fun card(plant: RawRecord?, entries: List<RawRecord>, day: LocalDate, photos: List<RawRecord> = emptyList()): StocktakeCard {
        if (plant == null) throw WalkGone()
        return StocktakePageLoader.build(day, "en", zone, listOf(plant.requireOwnId()), checked.list(space, "places"), photos, entries)
            .rooms.firstOrNull()?.cards?.singleOrNull() ?: throw WalkGone()
    }

    suspend fun answer(tap: WalkAnswer) = change { seen ->
        if (tap.spaceId != space.id) throw WalkChanged()
        val ctx = context()
        if (ctx.now.toLocalDateTime(zone).date != tap.date) throw WalkChanged()
        val entries = checked.list(space, "stocktakeEntries")
        for (row in entries) seen[row.key] = row
        val latest = card(store.find(RecordKey(space, "plants", tap.plantId)), entries, tap.date)
        // The user answered in this room and spot, not wherever a sync put the plant.
        // Old saved taps with no location witness must be reviewed, not replayed.
        latest.checkWalk(tap.position)
        val mark = latest.mark
        (if (tap.clear && mark?.on != tap.date || !tap.clear && mark?.on == tap.date && mark.answer == tap.choice) {
            emptyList()
        } else {
            if (latest.seenMark != tap.seen || latest.todayFingerprint() != tap.observedRows) throw WalkChanged()
            StocktakePageRules.answer(latest, tap.choice, tap.date, entries, CollectionRole.Editor, ctx)
        }) to Unit
    }

    suspend fun depart(draft: WalkDeparture, answers: EditAnswers = EditAnswers()): Boolean =
        change(restore = RecordKey(space, RecordKinds.plants.name, draft.plantId).takeIf { answers.bringBack }) { seen ->
            // A saved sheet carries the collection it was opened in. Never re-key its recovery
            // source into another collection, even when both contain a plant with the same id.
            if (draft.spaceId != space.id) throw WalkChanged()
            val request = draft.receiptFor(answers)
            for (id in draft.submittedIds + request) {
                val receipt = store.find(RecordKey(space, RecordKinds.timeline.name, id))?.requireOwnId() ?: continue
                check(guid((receipt.data.webField("subjectId") as? JsonPrimitive)?.contentOrNull) == draft.plantId &&
                    (receipt.data.webField("subjectType") as? JsonPrimitive)?.contentOrNull == "Plant") { "Unexpected receipt." }
                if (id != request) throw WalkChanged()
                return@change emptyList<RecordWrite>() to true
            }
            fun source(json: String) = RawRecord.read(space, RecordKinds.plants.name, json).requireOwnId()
            val opened = source(draft.original)
            require(opened.key.id == draft.plantId)
            val plants = checked.list(space, RecordKinds.plants.name)
            seen[opened.key] = null // also compare absence when explicitly recovering a stripped/missing plant
            for (row in plants) seen[row.key] = row
            val ctx = context(request)
            val latest = plants.find { it.key == opened.key }
            val entries = checked.list(space, "stocktakeEntries")
            val photos = store.forSubject(space, "photos", opened.key.id).onEach { it.requireOwnId() }
            val day = ctx.now.toLocalDateTime(zone).date
            // A live walkable plant has to match its current room, answer and photo. A deleted or departed
            // plant is handled by the normal edit conflict, not by accepting a new room for its tombstone.
            val resultRow = if (latest == null || latest.isDeleted() || latest.data.isDeletedByNameOnly()) null else
                try { card(latest, entries, day, photos) } catch (_: WalkGone) { null }
            val witness = draft.reviewed ?: draft.resultSeen
            if (resultRow != null && resultRow.seenResult != witness) throw WalkResultChanged(resultRow.seenResult, resultRow.location)
            if (resultRow == null) card(opened, entries, day, photos).checkResult(witness)
            val result = StocktakeDepartureEdit.plan(opened, draft.companions.map(::source), draft.form,
                plants, answers, CollectionRole.Editor, ctx, reviewedPosition = draft.reviewed?.position)
            result.writes to result.left
        }

    private suspend fun <T> change(restore: RecordKey? = null, make: suspend (MutableMap<RecordKey, RawRecord?>) -> Pair<List<RecordWrite>, T>): T {
        val originals = linkedMapOf<RecordKey, RawRecord?>()
        val (_, result) = store.saveWrites(checkCurrent = ::permitted, gone = ::WalkGone,
            // saveWrites normally uses saveLocal; here the active account and every expected version must also
            // be checked inside the commit. This is the ordinary local sync queue with no restore batch receipt.
            persist = { rows -> store.saveRestore(rows, originals, checkActive = ::permitted) }) {
            // A writer that does not take the pull lock can still move a version between the plan and
            // materialisation. Compare the transaction to the rows the plan used, not to that later read.
            val seen = mutableMapOf<RecordKey, RawRecord?>()
            val outcome = make(seen)
            for (w in outcome.first) {
                val key = when (w) {
                    is RecordWrite.New -> w.record.key
                    is RecordWrite.Edit -> w.key
                }
                check(key.space == space)
                val old = when (key) {
                    in originals -> originals[key]
                    in seen -> seen[key]
                    else -> store.find(key)?.requireOwnId()
                }
                if (w is RecordWrite.New) {
                    check(key !in originals && (old == null || key == restore && (old.isDeleted() || old.data.isDeletedByNameOnly())))
                } else check(old != null)
                originals[key] = old
            }
            outcome
        }
        notify() // Also acknowledges the first successful commit after an uncertain retry; never inside the lock.
        return result
    }
}
