package app.stikling.core.tour

import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.model.DotNetEnum
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

class TourClockException : IllegalStateException()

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

data class BundledShot(val full: ByteArray, val thumbnail: ByteArray, val width: Int, val height: Int) {
    internal fun bytes(size: PhotoSize) = if (size == PhotoSize.Full) full else thumbnail
}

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

// The web saves photos before profiles. One profile alone could be an unrelated plant with the same id.
private suspend fun RecordStore.exampleProfiles(space: RecordSpace): List<RawRecord>? {
    val family = findMany(space, "plants", ColeusFamily.plants) +
        findMany(space, "propagations", ColeusFamily.propagations)
    if (family.size != 1) return family
    suspend fun matches(kind: String, owners: Map<String, String>) =
        findMany(space, kind, owners.keys).any { it.data.subjectId() == owners[it.key.id] && it.belongsToFamily() }
    return family.takeIf { matches("photos", ColeusFamily.photos.associate { it.id to it.subject }) ||
        matches("timeline", ColeusFamily.notes) }
}

suspend fun RecordStore.hasExample(space: RecordSpace) = exampleProfiles(space)?.any { it.isLiveForLinks() } == true

/** The caller pauses sync using the same gate as a received copy. */
class ExampleTour(private val store: RecordStore, private val media: MediaStore, private val space: RecordSpace) {
    // A stripped server copy has no subject. If a local copy still names one, it must belong to this family.
    private fun RawRecord.exampleTombstone() = data.isDeletedToAll() &&
        (key.kind !in listOf("photos", "timeline") || data.webField("subjectId") == null || belongsToFamily())

    // Removal is an edit. Reload only answers this deletion, so even an offline reload
    // must lose to later edits elsewhere. The next wire tick is 100 nanoseconds.
    private fun RawRecord.nextStamp(zone: TimeZone, now: Instant? = null): JsonPrimitive {
        val previous = data.entries.filter { it.key.isWebField("updatedAt") }
            .mapNotNull { timestamp(it.value.string, zone) }.maxOrNull() ?: SyncRules.adoptedAt
        val next = SyncRules.nextUpdatedAt(previous, now ?: previous)
        if (next <= previous) throw TourClockException()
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
                    val family = checkNotNull(store.exampleProfiles(space))
                    val bundled = ColeusFamily.photos.map { it.id }
                    val images = mutableSetOf<String>()
                    val targets = family.filterTo(mutableListOf()) { it.isLiveForLinks() }
                    check(targets.isNotEmpty())
                    for (kind in listOf("timeline", "careLogs", "propagationCareLogs", "photos")) {
                        for (row in store.list(space, kind)) {
                            if (!row.isLiveForLinks()) {
                                if (kind == "photos" && row.key.id in bundled && row.exampleTombstone()) images.add(row.key.id)
                                continue
                            }
                            if (!row.belongsToFamily()) continue
                            targets.add(row)
                            if (kind == "photos") images.add(row.key.id)
                        }
                    }
                    val deleted = targets.map { row ->
                        val stamp = row.nextStamp(zone, now)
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

    private fun replay(family: List<RawRecord>): TourRoute? {
        val live = family.mapNotNull { if (it.isLiveForLinks()) it.key.id else null }
        if (live.isEmpty()) return null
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
        store.withPullLock { guard(); replay(checkNotNull(store.exampleProfiles(space))) }?.let { return it }
        val shots = ColeusFamily.photos.associateWith { guard(); read(it) }
        var written = false
        try {
            return media.withSpaceLock(space) {
                store.withPullLock {
                    guard()
                    val family = checkNotNull(store.exampleProfiles(space))
                    replay(family)?.let { return@withPullLock it }
                    check(family.all { it.exampleTombstone() })
                    val photos = shots.keys.associate { it.id to store.find(RecordKey(space, "photos", it.id)) }
                    val omitted = mutableSetOf<String>()
                    val reuse = mutableMapOf<String, Set<PhotoSize>>()
                    for ((photo, shot) in shots) {
                        val old = photos[photo.id]
                        if (old != null) {
                            // A photo may have been moved to a different plant. Never link it back.
                            val survives = old.isLiveForLinks() && old.belongsToFamily() &&
                                old.data.subjectId() == photo.subject
                            val restore = family.isNotEmpty() && old.exampleTombstone()
                            if (!survives && !restore) omitted.add(photo.id)
                            continue
                        }
                        val here = PhotoSize.entries.filterTo(mutableSetOf()) { media.hasPhoto(space, photo.id, it) }
                        if (here.isEmpty()) continue
                        if (here.all { media.photo(space, photo.id, it).contentEquals(shot.bytes(it)) }) reuse[photo.id] = here
                        else omitted.add(photo.id)
                    }
                    val rows = ColeusFamily.records(space, now, zone, person, words, omitted) {
                        shots.getValue(it).let { s -> s.width to s.height }
                    }
                    val originals = rows.associate { row ->
                        row.key to if (row.key.kind == "photos") photos[row.key.id] else store.find(row.key)
                    }
                    // Ordinary profile deletion leaves notes and pictures live. Keep their edits and upload marks.
                    val fresh = rows.mapNotNull { row ->
                        val previous = originals[row.key] ?: return@mapNotNull row
                        if (family.isEmpty() || !previous.exampleTombstone()) return@mapNotNull null
                        row.editToSave(row.data.setEdits("updatedAt", previous.nextStamp(zone)))
                    }
                    val writePhotos = fresh.filter { it.key.kind == "photos" }.map { it.key.id }
                    withContext(NonCancellable) {
                        media.duringRestore(space) { batch ->
                            for ((photo, shot) in shots) {
                                if (photo.id !in writePhotos) continue
                                guard()
                                val here = reuse[photo.id]
                                if (here == null) media.putPhoto(space, photo.id, shot.full, shot.thumbnail)
                                else {
                                    for (size in PhotoSize.entries) if (size !in here)
                                        media.putFetchedPhoto(space, photo.id, size, shot.bytes(size))
                                    media.queuePhotoUpload(space, photo.id)
                                }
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
