package app.stikling.core.tour

import app.stikling.core.media.MediaStore
import app.stikling.core.media.hasAnyPhoto
import app.stikling.core.storage.*
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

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

/** The caller pauses sync using the same gate as a received copy. No network, backup import, or destructive action. */
class ExampleTour(private val store: RecordStore, private val media: MediaStore, private val space: RecordSpace) {
    private suspend fun replay(): TourRoute? {
        val mother = store.find(RecordKey(space, "plants", ColeusFamily.mother))
        val current = store.find(RecordKey(space, "propagations", ColeusFamily.current))
        val plant = mother?.isLiveForLinks() == true
        val cutting = current?.isLiveForLinks() == true
        if (plant && cutting) return TourRoute.Full

        // A lone matching id might be a collision. A deleted relative still identifies the family.
        val family = listOfNotNull(mother, current,
            store.find(RecordKey(space, "plants", ColeusFamily.young)),
            store.find(RecordKey(space, "propagations", ColeusFamily.first)))
        if (family.size < 2 || family.none { it.isLiveForLinks() }) return null
        return when {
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
                    // Never reinitialise part of a family, including a tombstone, an orphan image or an edited note.
                    val originals = rows.associate { it.key to store.find(it.key) }
                    check(originals.values.all { it == null } && shots.keys.none { media.hasAnyPhoto(space, it.id) })
                    withContext(NonCancellable) {
                        media.duringRestore(space) { batch ->
                            for ((photo, shot) in shots) {
                                guard()
                                media.putPhoto(space, photo.id, shot.full, shot.thumbnail)
                            }
                            media.flushRestore(space)
                            store.saveRestore(rows, originals, batch, ::guard)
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
