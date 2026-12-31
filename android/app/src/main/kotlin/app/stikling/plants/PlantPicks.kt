package app.stikling.plants

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver

internal class PlantPicks(snapshot: PickSnapshot = PickSnapshot()) {
    val plants = mutableStateOf(snapshot.plants)
    val pots = mutableStateOf(snapshot.pots)
    val batch = mutableStateOf(snapshot.batch)
    val share = mutableStateOf(snapshot.share)
    val lost = mutableStateOf(snapshot.lost)
    val labels = mutableStateOf(snapshot.labels)

    fun snapshot() = PickSnapshot(plants.value, pots.value, batch.value, share.value, lost.value, labels.value)
}

private val cache = PickCache()
internal val plantPicksSaver = Saver<PlantPicks, String>(
    save = { cache.save(it.snapshot()) },
    restore = { PlantPicks(cache.restore(it)) },
)
