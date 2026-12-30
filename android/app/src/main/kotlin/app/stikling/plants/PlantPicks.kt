package app.stikling.plants

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Restore the plants, their pot mates and any open action together or drop the entire selection. */
@Serializable
internal data class PickSnapshot(
    val plants: Map<String, String> = emptyMap(),
    val pots: Map<String, Map<String, String>> = emptyMap(),
    val batch: PlantSelection = PlantSelection(emptyMap()),
    val share: List<String>? = null,
    val lost: Boolean = false,
)

internal class PlantPicks(snapshot: PickSnapshot = PickSnapshot()) {
    val plants = mutableStateOf(snapshot.plants)
    val pots = mutableStateOf(snapshot.pots)
    val batch = mutableStateOf(snapshot.batch)
    val share = mutableStateOf(snapshot.share)
    val lost = mutableStateOf(snapshot.lost)

    fun snapshot() = PickSnapshot(plants.value, pots.value, batch.value, share.value, lost.value)
}

/** A large selection can exceed the activity's saved state budget. Keep it across rotations only. */
internal class PickCache {
    private val large = linkedMapOf<String, PickSnapshot>()

    fun save(snapshot: PickSnapshot): String {
        val json = Json.encodeToString(snapshot)
        if (json.length <= 30_000) return json
        val key = "picks:" + Uuid.random()
        large[key] = snapshot
        if (large.size > 12) large.remove(large.keys.first())
        return key
    }

    fun restore(value: String): PickSnapshot = if (value.startsWith("picks:"))
        large[value] ?: PickSnapshot(lost = true)
    else Json.decodeFromString(value)
}

private val cache = PickCache()
internal val plantPicksSaver = Saver<PlantPicks, String>(
    save = { cache.save(it.snapshot()) },
    restore = { PlantPicks(cache.restore(it)) },
)
