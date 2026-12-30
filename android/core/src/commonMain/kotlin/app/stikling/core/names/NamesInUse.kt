package app.stikling.core.names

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
        select(space, kind.name) { record ->
            val data = record.data
            val genus = data.webField("genus").string
            if (genus == null || (data.webField("deletedAt") ?: JsonNull) != JsonNull) null
            else NameInUse(genus, data.webField("species").string, data.webField("cultivar").string)
        }
    }
