package app.stikling.core.tour

import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.media.hasAnyPhoto
import app.stikling.core.model.DotNetEnum
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

enum class TourStop { Today, Plant, Cutting, Watering, Data, Closing }

enum class TourRoute(plant: Boolean, cutting: Boolean) {
    Full(true, true), PlantOnly(true, false), CuttingOnly(false, true), NoProfiles(false, false);

    val stops = TourStop.entries.filter { stop ->
        when (stop) {
            TourStop.Plant -> plant
            TourStop.Cutting -> cutting
            else -> true
        }
    }
}

data class BundledShot(val full: ByteArray, val thumbnail: ByteArray, val width: Int, val height: Int)

/** The caller pauses sync using the same gate as a received copy. */
class ExampleTour(private val store: RecordStore, private val media: MediaStore, private val space: RecordSpace) {
    private suspend fun profiles() =
        store.findMany(space, "plants", ColeusFamily.plants) +
            store.findMany(space, "propagations", ColeusFamily.propagations)

    private fun RawRecord.belongsToFamily(): Boolean {
        fun id(field: String) = data.webField(field).string?.let(::guid)
        return when (key.kind) {
            "careLogs" -> id("plantId") in ColeusFamily.plants
            "propagationCareLogs" -> id("propagationId") in ColeusFamily.propagations
            else -> {
                val subject = id("subjectId")
                val type = data.webField("subjectType")
                    ?: return subject in ColeusFamily.plants
                when ((type as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, SubjectType.entries, ignoreCase = true) }) {
                    SubjectType.Plant -> subject in ColeusFamily.plants
                    SubjectType.Propagation -> subject in ColeusFamily.propagations
                    else -> false
                }
            }
        }
    }

    // A stripped server copy has no subject. If a local copy still names one, it must belong to this family.
    private fun RawRecord.exampleTombstone() = data.isDeletedToAll() &&
        (key.kind !in listOf("photos", "timeline") || data.webField("subjectId") == null || belongsToFamily())

    // A very slow clock makes the usual edit rule fall back to local time. Refuse the
    // whole batch if that would leave any previous spelling of updatedAt ahead.
    private fun RawRecord.nextStamp(now: Instant, zone: TimeZone): JsonPrimitive {
        val next = nextUpdatedPast(data, now, zone)
        for ((key, value) in data) {
            if (key.isWebField("updatedAt")) timestamp(value.string, zone)?.let { check(next > it) }
        }
        return JsonPrimitive(RecordStamp.text(next))
    }

    /** Only follow the subject of an entry. Parent and related ids can point to the example from real plants. */
    suspend fun remove(now: Instant, zone: TimeZone, checkAccess: () -> Unit, committed: () -> Unit) {
        val caller = currentCoroutineContext()
        fun guard() { caller.ensureActive(); checkAccess() }
        var written = false
        try {
            media.withSpaceLock(space) {
                store.withPullLock {
                    guard()
                    val family = profiles()
                    check(family.size >= 2 && family.any { it.isLiveForLinks() })
                    val bundled = ColeusFamily.photos.map { it.id }
                    val images = mutableSetOf<String>()
                    val targets = family.filterTo(mutableListOf()) { it.isLiveForLinks() }
                    for (kind in listOf("timeline", "careLogs", "propagationCareLogs", "photos")) {
                        for (row in store.list(space, kind)) {
                            if (!row.isLiveForLinks()) {
                                if (kind == "photos" && row.key.id in bundled) {
                                    check(row.exampleTombstone())
                                    images.add(row.key.id)
                                }
                                continue
                            }
                            if (!row.belongsToFamily()) {
                                check(kind != "photos" || row.key.id !in bundled)
                                continue
                            }
                            targets.add(row)
                            if (kind == "photos") images.add(row.key.id)
                        }
                    }
                    val deleted = targets.map { row ->
                        val stamp = row.nextStamp(now, zone)
                        row.editToSave(row.data.setEdits("updatedAt", stamp) + row.data.setEdits("deletedAt", stamp))
                    }
                    withContext(NonCancellable) {
                        media.duringRestore(space) { batch ->
                            for (id in images) { guard(); media.removePhoto(space, id) }
                            media.flushRestore(space)
                            store.saveRestore(deleted, targets.associateBy { it.key }, batch, ::guard)
                            written = true
                        }
                    }
                }
            }
        } finally {
            if (written) committed()
        }
    }

    private suspend fun replay(): TourRoute? {
        // A lone matching id might be a collision. A deleted relative still identifies the family.
        val family = profiles()
        val live = family.filter { it.isLiveForLinks() }.map { it.key.id }
        if (family.size < 2 || live.isEmpty()) return null
        val plant = ColeusFamily.mother in live
        val cutting = ColeusFamily.current in live
        return when {
            plant && cutting -> TourRoute.Full
            plant -> TourRoute.PlantOnly
            cutting -> TourRoute.CuttingOnly
            else -> TourRoute.NoProfiles
        }
    }

    /** [committed] is sent once, outside both locks, even if a committed batch still needs media recovery. */
    suspend fun start(
        now: Instant, zone: TimeZone, person: String?, words: ExampleWords,
        read: suspend (ExamplePhoto) -> BundledShot, checkAccess: () -> Unit, committed: () -> Unit,
    ): TourRoute {
        val caller = currentCoroutineContext()
        fun guard() { caller.ensureActive(); checkAccess() }
        guard()
        store.withPullLock { guard(); replay() }?.let { return it }
        val shots = ColeusFamily.photos.associateWith { guard(); read(it) }
        val rows = ColeusFamily.records(space, now, zone, person, words) { shots.getValue(it).let { s -> s.width to s.height } }
        var written = false
        try {
            return media.withSpaceLock(space) {
                store.withPullLock {
                    guard()
                    replay()?.let { return@withPullLock it }
                    val originals = rows.associate { it.key to store.find(it.key) }
                    val existing = originals.values.filterNotNull()
                    // A server tombstone can contain just the id and dates. Require the family together
                    // and never replace a live row or bytes without a matching deleted photo.
                    check(existing.all { it.exampleTombstone() })
                    check(shots.keys.none { originals[RecordKey(space, "photos", it.id)] == null && media.hasAnyPhoto(space, it.id) })
                    val fresh = if (existing.isEmpty()) rows else {
                        check(existing.count { it.key.kind == "plants" || it.key.kind == "propagations" } >= 2)
                        rows.map { row ->
                            // A missing row may still be on its way from another device. Keep the seed's epoch.
                            val previous = originals[row.key] ?: return@map row
                            row.editToSave(row.data.setEdits("updatedAt", previous.nextStamp(now, zone)))
                        }
                    }
                    withContext(NonCancellable) {
                        media.duringRestore(space) { batch ->
                            for ((photo, shot) in shots) {
                                guard()
                                media.putPhoto(space, photo.id, shot.full, shot.thumbnail)
                            }
                            media.flushRestore(space)
                            store.saveRestore(fresh, originals, batch, ::guard)
                            written = true
                        }
                    }
                    TourRoute.Full
                }
            }
        } finally {
            if (written) committed()
        }
    }
}
