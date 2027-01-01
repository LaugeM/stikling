package app.stikling.core.names

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonNull

/** The names on the plants and propagations in [space], which a search puts first. */
suspend fun RecordStore.namesInUse(space: RecordSpace): List<NameInUse> =
    listOf(RecordKinds.plants, RecordKinds.propagations).flatMap { kind ->
        select(space, kind.name) { it.nameInUse() }
    }

internal fun RawRecord.nameInUse(): NameInUse? {
    val genus = data.webField("genus").string ?: return null
    if ((data.webField("deletedAt") ?: JsonNull) != JsonNull) return null
    return NameInUse(genus, data.webField("species").string, data.webField("cultivar").string)
}
