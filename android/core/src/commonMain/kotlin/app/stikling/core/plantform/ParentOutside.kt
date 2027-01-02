package app.stikling.core.plantform

import app.stikling.core.propagations.OtherParent
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext

/** A parent that lives elsewhere is saved immediately, but the child's open form is not.
 * Retrying after Android stopped between commit and selection must not duplicate it or resurrect a removed parent. */
fun OtherParent.createForPlant(existing: RawRecord?, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
    require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection) { "role" }
    if (existing != null) {
        require(existing.key == RecordKey(ctx.space, RecordKinds.plants.name, id) && existing.isLiveForLinks()) { "record" }
        require(fields.all { (key, value) -> existing.data.webField(key) == value }) { "changed" }
        return emptyList()
    }
    return FullPlantFormWrites.create(fields, emptyList(), role, PlantFormSave.startingWith(id, ctx))
}
