package app.stikling.core.today

import app.stikling.core.model.Plant
import app.stikling.core.model.PutOff
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime

data class AnniversaryWindow(val plantId: String, val first: LocalDate)

/**
 * The caller takes the pull lock and commits this list in one transaction. Recheck only the windows that the
 * person saw (including the ones counted after the fifth name). Never hide a newly arrived anniversary.
 */
suspend fun RecordStore.dismissAnniversaries(shown: List<AnniversaryWindow>, context: WriteContext): List<RecordWrite> {
    if (shown.isEmpty()) return emptyList()
    val reader = RecordReader(context.zone)
    val today = context.now.toLocalDateTime(context.zone).date
    val offered = shown.toSet()
    val plants = findMany(context.space, RecordKinds.plants.name, shown.map { it.plantId }.distinct())
        .mapNotNull { reader.decode<Plant>(it.data) }
    val keys = shown.mapTo(mutableSetOf()) { PutOffs.id(PutOffs.anniversary(it.plantId, it.first.year)) }
    val stored = findMany(context.space, RecordKinds.putOffs.name, keys).associateBy { it.key.id }
    val putOffs = PutOffs(stored.values.mapNotNull { reader.decode<PutOff>(it.data) }, today)
    return TodayMemories.anniversaries(plants, today, putOffs, "en")
        .filter { AnniversaryWindow(it.plant.id, it.first) in offered }
        .map { RoundWrites.putOff(it.key, it.backOn, stored[PutOffs.id(it.key)], context) }
}
