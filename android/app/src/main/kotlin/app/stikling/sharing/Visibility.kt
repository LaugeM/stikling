package app.stikling.sharing

import app.stikling.ActiveRecords
import app.stikling.core.model.Promise
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.plants.PlantReader
import app.stikling.core.propagations.Progress
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.PropagationOutcomes
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.HistoryWrites
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import app.stikling.today.SubjectNames
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

internal data class PublicItem(
    val row: RawRecord, val name: String, val propagation: Boolean, val genus: String?,
    val tags: List<String>, val swap: Boolean, val photos: List<RawRecord>,
) {
    val hidden = row.hidden()
    val photoIds = photos.filterNot { it.hidden() }.map { it.key.id }
}

internal fun RawRecord.hidden() = (data.webField("hiddenFromPublicPage") as? JsonPrimitive)?.booleanOrNull == true

// ExampleFamily in Core is internal to Today. The server never lists these four examples.
private val examples = setOf(
    "7db60cf3-d06e-457c-a97c-ff19251aa1a5", "12144010-7f4f-46b1-a1d8-375e6e9f8b84",
    "dcb06f2f-8458-4ffe-bcb0-98dcecfaa774", "3a2b6072-d59d-48ef-a2b8-9a0509697dd4",
)

internal suspend fun publicItems(store: RecordStore, active: ActiveRecords, language: String, names: SubjectNames): List<PublicItem> {
    val space = active.space
    val zone = TimeZone.currentSystemDefault()
    val reader = RecordReader(zone)
    val held = store.list(space, "promises").mapNotNull { reader.decode<Promise>(it.data) }
        .filter { it.isReserved }.groupBy { it.of to it.subjectId }
    val plants = store.list(space, "plants").associateBy { it.key.id }
    val batches = store.list(space, "propagations").associateBy { it.key.id }
    val photos = store.list(space, "photos").associateBy { it.key.id }
    fun pictures(ids: List<String>, cover: String?) = ids.sortedBy { it != cover }.map { photos.getValue(it) }
    val items = mutableListOf<PublicItem>()
    for (plant in PlantReader(store, space, zone).load(language).rows) {
        val p = plant.plant
        if (!plant.active || p.id in examples) continue
        val row = plants.getValue(p.id)
        items += PublicItem(row, names.plant(p).text, false, p.genus?.trim(), p.tags,
            (row.data.webField("spare") as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true &&
                held[PromiseOf.Plant to p.id].isNullOrEmpty(),
            pictures(plant.pictures.map { it.id }, plant.cover?.id))
    }
    val today = Clock.System.now().toLocalDateTime(zone).date
    for (batch in PropagationLoader(store, space, zone).load(today, language).filter(Progress.Active)) {
        if (batch.id in examples) continue
        items += PublicItem(batches.getValue(batch.id), batch.displayName, true, batch.propagation.genus?.trim(),
            emptyList(), batch.spareAvailable > held[PromiseOf.Propagation to batch.id].orEmpty().sumOf { it.count ?: 1 }, pictures(batch.photos.map { it.id }, batch.cover?.id))
    }
    return items.sortedBy { it.name.lowercase() }
}

internal suspend fun setVisibility(
    store: RecordStore, active: ActiveRecords, current: () -> Boolean, saved: () -> Unit, row: RawRecord, visible: Boolean,
) {
    require(active.canEdit && active.space == row.key.space && !row.isDeleted())
    val role = CollectionRole.Editor
    store.saveWrites(current, saved) {
        check(store.find(row.key) == row)
        val ctx = WriteContext(active.space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) {
            Uuid.random().toString()
        }
        val writes = when (row.key.kind) {
            "plants" -> PlantActionWrites.setHiddenFromPublicPage(row, !visible, role, ctx)
            "propagations" -> PropagationOutcomes(ctx, role).setHiddenFromPublicPage(row, !visible)
            "photos" -> HistoryWrites(ctx, role).setPhotoHiddenFromPublicPage(row, !visible)
            else -> error("Unknown record")
        }
        writes to Unit
    }
}
