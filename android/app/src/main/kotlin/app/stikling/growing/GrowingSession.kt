package app.stikling.growing

import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditAnswers
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.flowering.FloweringWrites
import app.stikling.core.flowering.UsualStart
import app.stikling.core.flowering.floweringMark
import app.stikling.core.leaves.Leaf
import app.stikling.core.leaves.LeafEdits
import app.stikling.core.leaves.LeafForm
import app.stikling.core.leaves.LeafLog
import app.stikling.core.leaves.LeafTrend
import app.stikling.core.leaves.LoggedLeaf
import app.stikling.core.model.RecordReader
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.shelves.LeafWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.FloweringNow
import app.stikling.core.today.FloweringPeriod
import app.stikling.core.today.Flowerings
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.photos.PhotoTarget
import app.stikling.storage.recordsForWrites
import app.stikling.storage.saveWrites
import java.util.UUID
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The plant, propagation, mark or leaf that a write is about is not here any more. */
internal class GrowingGoneException : Exception()

/** The person can't change these records, or can't any more. */
internal class GrowingRefusedException : Exception()

/** The flowerings and the leaves of one plant or propagation, as they were on [today]. */
internal class GrowingRead(
    val today: LocalDate,
    /** Oldest first. */
    val flowerings: List<FloweringPeriod>,
    /** Newest first. */
    val leaves: List<LoggedLeaf>,
    /** The stored leaves as JSON by id, for the form to open one as it is now. */
    val leafRows: Map<String, String>,
    /** The first photo of each leaf that has one, by the leaf's id. */
    val photos: Map<String, String>,
) {
    val now: FloweringNow? = FloweringNow.of(flowerings, today)
    val usual: UsualStart? = UsualStart.of(flowerings, today)
    val trend: LeafTrend = LeafTrend.of(leaves.map { it.leaf })
}

/** Saves the photos that wait for a form together with its records. The text is the id of the subject. It is `Photos.saveWith`. */
internal typealias SaveLeafPhotos =
    suspend (PhotoTarget, String, suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit

/**
 * Reads and writes the flowerings and the leaves of one collection. Every write reads its records again under the pull
 * lock, and saves all it changes in one transaction. It holds no texts, so it is tested with the in-memory store.
 */
internal class GrowingSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val saveWithPhotos: SaveLeafPhotos? = null,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    suspend fun read(type: SubjectType, subjectId: String): GrowingRead {
        val today = clock.now().toLocalDateTime(zone).date
        val subject = find(kind(type), subjectId)
        val flowerings = if (type == SubjectType.Plant) flowerings(subjectId, today) else emptyList()
        val rows = store.listReadable(space, RecordKinds.leaves.name)
        val all = rows.mapNotNull { Leaf.read(it, zone) }
        val leaves = if (type == SubjectType.Plant) subject?.let { LeafLog.ofPlant(it, all) }.orEmpty() else LeafLog.ofPropagation(subjectId, all)
        val shown = leaves.map { it.leaf.id }.toSet()
        return GrowingRead(today, flowerings, leaves, rows.filter { it.key.id in shown }.associate { it.key.id to it.json }, photos(leaves))
    }

    private suspend fun flowerings(plantId: String, today: LocalDate): List<FloweringPeriod> {
        val reader = RecordReader(zone)
        return Flowerings.of(store.listReadable(space, RecordKinds.floweringMarks.name).mapNotNull(reader::floweringMark), plantId, today)
    }

    private suspend fun photos(leaves: List<LoggedLeaf>): Map<String, String> {
        val lines = store.findReadable(space, RecordKinds.timeline.name, leaves.mapNotNull { it.leaf.timelineEntryId }.distinct())
            .filterNot { it.isDeleted() }.associate { it.key.id to LeafLog.photos(it) }
        val here = store.findReadable(space, RecordKinds.photos.name, lines.values.flatten().distinct())
            .filterNot { it.isDeleted() }.map { it.key.id }.toSet()
        return buildMap {
            for ((leaf) in leaves) lines[leaf.timelineEntryId]?.firstOrNull { it in here }?.let { put(leaf.id, it) }
        }
    }

    /** Marks a stage. [token] is the opening of the form, so a second save of the same one makes no other mark. */
    suspend fun mark(plantId: String, stage: FlowerStage, day: LocalDate, token: String) {
        once(RecordKinds.timeline, token) { FloweringWrites(it, role).mark(subject(SubjectType.Plant, plantId), stage, day) }
    }

    /** Confirms that the plant is still at [stage] today. */
    suspend fun still(plantId: String, stage: FlowerStage, lastMark: String) {
        write { context ->
            val plant = subject(SubjectType.Plant, plantId)
            val day = context.now.toLocalDateTime(zone).date
            val current = FloweringNow.of(flowerings(plantId, day), day)
            // A second tap, or an answer that arrived from another device, must not start a new flowering.
            if (current?.stale != true || current.stage.name != stage.name || current.period.marks.last().id != lastMark) emptyList()
            else listOf(FloweringWrites(context, role).still(plant, stage))
        }
    }

    /** Adds a flowering that is over, or that began some time ago, with as much as is known of each date. */
    suspend fun addPast(plantId: String, buds: String?, flower: String, until: String?, token: String) {
        once(RecordKinds.floweringMarks, token) { context ->
            // The batch shares one creation stamp. For marks with the same loose date both stores return
            // equal-time marks by id. Allocate the same receipt ids, in stage order, before making the marks.
            val count = 1 + listOfNotNull(buds, until).size
            val ids = List(count) { context.newId() }.sorted().iterator()
            FloweringWrites(context.copy(newId = ids::next), role).addPast(subject(SubjectType.Plant, plantId), buds, flower, until)
        }
    }

    /** Removes one mark and the line it wrote in the history. One that is gone already is fine. */
    suspend fun removeMark(markId: String) {
        write { context ->
            val mark = find(RecordKinds.floweringMarks, markId) ?: return@write emptyList()
            FloweringWrites(context, role).remove(mark, line(mark))
        }
    }

    /** Logs a leaf with the photos that wait for [photos], or none without it. */
    suspend fun addLeaf(type: SubjectType, subjectId: String, form: LeafForm, token: String, photos: PhotoTarget? = null) {
        val save = saveWithPhotos
        val first = RecordKey(space, RecordKinds.timeline.name, idOf(token, 0))
        if (photos == null || save == null) {
            once(RecordKinds.timeline, token) { LeafEdits(it, role).add(subject(type, subjectId), form, emptyList()) }
            return
        }
        var changed = false
        save(photos, subjectId) { stored, added ->
            allowed()
            if (stored.find(first) != null) emptyList()
            else {
                changed = true
                stored.recordsForWrites(LeafEdits(context(token), role).add(subject(type, subjectId), form, added), ::GrowingGoneException)
            }
        }
        if (changed) saved()
    }

    /** Saves the form over a leaf. [opened] is the leaf as the form read it, as JSON. */
    suspend fun editLeaf(opened: String, form: LeafForm, answers: EditAnswers = EditAnswers()) {
        val was = RawRecord.read(space, RecordKinds.leaves.name, opened)
        write { context ->
            val stored = store.find(was.key)
            // One deleted on another device names no line any more, but the one the form opened does
            val lines = (listOfNotNull(stored, was).flatMap { line(it) }).distinctBy { it.key }
            LeafEdits(context, role).edit(stored, was, form, lines, answers)
        }
    }

    /** Removes a leaf. Its photos stay in the history. One that is gone already is fine. */
    suspend fun removeLeaf(leafId: String) {
        write { context ->
            val leaf = find(RecordKinds.leaves, leafId) ?: return@write emptyList()
            LeafWrites(context, role).removeLeaf(leaf, line(leaf))
        }
    }

    /** Nothing new goes on a plant or propagation that was deleted while its form was open. */
    private suspend fun subject(type: SubjectType, id: String) = find(kind(type), id) ?: throw GrowingGoneException()

    private suspend fun find(kind: RecordKind, id: String) = store.find(RecordKey(space, kind.name, id))?.takeUnless { it.isDeleted() }

    /** The history line that [row] wrote, also when it was deleted since. */
    private suspend fun line(row: RawRecord): List<RawRecord> {
        val id = guid((row.data.webField("timelineEntryId") as? JsonPrimitive)?.contentOrNull) ?: return emptyList()
        return listOfNotNull(store.find(RecordKey(space, RecordKinds.timeline.name, id)))
    }

    private fun kind(type: SubjectType) = if (type == SubjectType.Propagation) RecordKinds.propagations else RecordKinds.plants

    /** The first record a form with this token makes has [first] as its kind, and when that is stored the form was saved. */
    private suspend fun once(first: RecordKind, token: String, build: suspend (WriteContext) -> List<RecordWrite>) = write(token) {
        if (store.find(RecordKey(space, first.name, idOf(token, 0))) != null) emptyList() else build(it)
    }

    private suspend fun write(token: String? = null, build: suspend (WriteContext) -> List<RecordWrite>) {
        store.saveWrites(isCurrent, saved, ::GrowingGoneException) {
            allowed()
            build(context(token)) to Unit
        }
    }

    private fun allowed() {
        if (!active.canEdit) throw GrowingRefusedException()
    }

    private fun context(token: String?): WriteContext {
        var next = 0
        return WriteContext(space, clock.now(), zone, active.personId, if (token == null) newId else ({ idOf(token, next++) }))
    }

    private fun idOf(token: String, n: Int) = UUID.nameUUIDFromBytes("$token|$n".toByteArray()).toString()
}
