package app.stikling.plants

import app.stikling.core.storage.RecordKey
import app.stikling.core.plants.PlantBatch
import app.stikling.core.plants.planBatch
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class PlantSelection(
    val versions: Map<String, String>, val quick: Boolean = false, val move: Boolean = false, val inside: Boolean = false,
    val companions: Map<String, String> = emptyMap(),
)

/** Restore the plants, their pot mates and any open action together or drop the entire selection. */
@Serializable
internal data class PickSnapshot(
    val plants: Map<String, String> = emptyMap(),
    val pots: Map<String, Map<String, String>> = emptyMap(),
    val batch: PlantSelection = PlantSelection(emptyMap()),
    val share: List<String>? = null,
    val lost: Boolean = false,
    val labels: List<String>? = null,
)

/** A large selection can exceed the activity's saved state budget. Keep it across rotations only. */
internal class PickCache {
    private val large = linkedMapOf<String, PickSnapshot>()

    fun save(snapshot: PickSnapshot): String {
        // State snapshots just wrap the same immutable parts until an actual selection changes.
        large.entries.firstOrNull { (_, old) -> old.plants === snapshot.plants && old.pots === snapshot.pots &&
            old.batch === snapshot.batch && old.share === snapshot.share && old.labels === snapshot.labels && old.lost == snapshot.lost
        }?.let { return it.key }
        // Stop counting as soon as the raw strings alone exceed the budget; don't encode thousands
        // of ids (often kept both in the selection and in the open action) on the UI thread.
        var left = 30_000
        fun fits(text: String): Boolean { left -= text.length; return left >= 0 }
        fun fitsMap(map: Map<String, String>) = map.all { fits(it.key) && fits(it.value) }
        if (fitsMap(snapshot.plants) && snapshot.pots.all { fits(it.key) && fitsMap(it.value) } &&
            fitsMap(snapshot.batch.versions) && fitsMap(snapshot.batch.companions) && snapshot.share.orEmpty().all(::fits) &&
            snapshot.labels.orEmpty().all(::fits)) {
            val json = Json.encodeToString(snapshot)
            if (json.length <= 30_000) return json
        }
        val key = "picks:" + Uuid.random()
        large[key] = snapshot
        if (large.size > 12) large.remove(large.keys.first())
        return key
    }

    fun restore(value: String): PickSnapshot = if (value.startsWith("picks:"))
        large[value] ?: PickSnapshot(lost = true)
    else Json.decodeFromString(value)
}

internal fun batchTags(picked: List<String>, typed: String) =
    (picked + typed.split(',', '\n').map { it.trim() }.filter { it.isNotBlank() }).distinct()

internal fun WriteContext.withFirstId(id: String): WriteContext {
    var first = true
    return copy(newId = { if (first) id.also { first = false } else newId() })
}

// A record id is local to a kind and a collection. Wait for any in-flight save before checking it.
internal suspend fun RecordStore.batchSaved(key: RecordKey) = withPullLock { find(key) != null }

/** Shared entry point of the action sheet and its offline transaction tests. */
internal suspend fun RecordStore.saveSelectedPlants(
    context: () -> WriteContext, person: RecordSpace, role: CollectionRole, versions: Map<String, String>,
    action: PlantBatch, danish: Boolean, quick: Boolean = false, firstId: String? = null,
    isCurrent: () -> Boolean, saved: () -> Unit,
) = saveWrites(isCurrent = isCurrent, saved = saved) {
    // All checks and writes stay under the pull lock, but planning a large group need not block the UI.
    val plan = withContext(Dispatchers.Default) {
        val ctx = context()
        planBatch(firstId?.let(ctx::withFirstId) ?: ctx, person, role, versions, action, danish, quick)
    }
    plan.writes to plan
}
