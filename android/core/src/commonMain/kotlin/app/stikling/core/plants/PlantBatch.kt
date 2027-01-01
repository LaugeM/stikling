package app.stikling.core.plants

import app.stikling.core.fields.OwnFieldWrites
import app.stikling.core.model.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.plantform.plantAsRead
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

sealed interface PlantBatch {
    data class Care(val entry: PlantCareEntry) : PlantBatch
    data class Note(val text: String) : PlantBatch
    data class Tags(val names: List<String>) : PlantBatch
    data class Field(val id: String?, val value: String?) : PlantBatch
    data class Spare(val mark: String?) : PlantBatch
    data class Move(val place: String, val typed: Boolean = false) : PlantBatch
    data class Status(val status: PlantStatus, val pots: String, val companions: Map<String, String> = emptyMap()) : PlantBatch
    data object Quarantine : PlantBatch
    data object Checked : PlantBatch
}

class SelectionChanged(val current: Map<String, String>, val action: PlantBatch) : Exception()
class SelectionGone : Exception()

/** Map equality ignores member order, but the web reads the last spelling of each field.
 * Keep a compact fingerprint of the ordered input, including records without an updatedAt. */
internal fun JsonObject.listVersion() = sha256(toString().encodeToByteArray()).toHexString()
val PlantRow.listVersion get() = data.listVersion()
val PlantRow.innerPot get() = guid(data.text("innerPotId")) != null
val PlantRow.outerPot get() = guid(data.text("outerPotId")) != null

/** Remember even an empty pot when its host is picked, not when a later sync redraws the action sheet. */
fun PlantList.companionsWhenPicked(ids: Set<String>): Map<String, Map<String, String>> {
    val byHost = rows.filter { it.plant.pottedWithPlantId in ids }.groupBy { it.plant.pottedWithPlantId }
    return ids.associateWith { host -> byHost[host].orEmpty().associate { it.plant.id to it.listVersion } }
}

data class BatchResult(val writes: List<RecordWrite>, val changed: Int, val cameInside: Map<String, String> = emptyMap(),
                       val spare: SpareReceipt? = null)

/** Ineligible plants are skipped, not reported as already marked. */
data class SpareReceipt(val mark: String?, val changed: Int, val already: Int)

/** Caller holds the pull lock through planning and saving. No writes escape when one plant fails. */
suspend fun RecordStore.planBatch(
    context: WriteContext, person: RecordSpace, role: CollectionRole, versions: Map<String, String>,
    action: PlantBatch, danish: Boolean, quick: Boolean = false,
): BatchResult {
    require(versions.isNotEmpty())
    require(role == CollectionRole.Editor || role == CollectionRole.Helper && quick && versions.size == 1 &&
        (action is PlantBatch.Care || action is PlantBatch.Note))
    val space = context.space
    require(space.owner == RecordOwner.Collection)
    val plants = list(space, "plants")
    val byId = plants.associateBy { it.key.id }
    val chosen = versions.keys.map { id ->
        byId[id]?.takeUnless { it.data.isDeleted() || it.data.webField("livesElsewhere") == JsonPrimitive(true) }
            ?: throw SelectionGone()
    }
    val current = chosen.associate { it.key.id to it.data.listVersion() }
    val companions = if (action is PlantBatch.Status) plants.filter {
        !it.data.isDeleted() && it.key.id !in versions && guid(it.data.text("pottedWithPlantId")) in versions
    } else emptyList()
    val checked = if (action is PlantBatch.Status)
        action.copy(companions = companions.associate { it.key.id to it.data.listVersion() }) else action
    if (versions != current || checked != action) throw SelectionChanged(current, checked)
    val ids = versions.keys.toList()
    val today = context.now.toLocalDateTime(context.zone).date
    var cameIn = emptyList<String>()
    val writes = when (action) {
        is PlantBatch.Care -> {
            val more = listOf("careLogs", "feeds", "products", "ownCareKinds").flatMap { list(space, it) }
            PlantCareWrites(context, role, chosen + more).logMany(ids, action.entry).writes
        }
        is PlantBatch.Note -> PlantLogWrites(context, role).addNote(ids, action.text)
        is PlantBatch.Spare -> PlantActionWrites.setSpare(chosen, action.mark, role, context)
        is PlantBatch.Tags -> PlantActionWrites.addTags(chosen, action.names, role, context)
        is PlantBatch.Field -> if (action.id == null) PlantActionWrites.setRaised(chosen, action.value, role, context)
            else OwnFieldWrites(list(space, "ownFields"), chosen, context, role, danish)
                .setValue(action.id, ids, action.value).writes
        is PlantBatch.Status -> {
            val changes = buildJsonObject {
                put("status", action.status.name)
                put("potsTaken", action.pots)
            }
            // Match PlantService.SetStatusAsync: once a companion follows its host, it cannot
            // take another pot or receive another history line just because it was also selected.
            val others = (companions + chosen).groupBy { guid(it.data.text("pottedWithPlantId")) }
            val done = mutableSetOf<String>()
            // Which pot left must not depend on tap order or on which id sorts first in the local store.
            val hostsFirst = chosen.sortedBy { guid(it.data.text("pottedWithPlantId")) in versions }
            buildList {
                for (plant in hostsFirst) {
                    val id = plant.key.id
                    if (!done.add(id) ||
                        app.stikling.core.plantform.PlantRow(plantAsRead(plant).data).statusNumber == action.status.ordinal) continue
                    val changesForPot = FullPlantFormWrites.setStatus(plant, changes,
                        others[id].orEmpty().filter { it.key.id !in done }, role, context)
                    addAll(changesForPot)
                    changesForPot.filterIsInstance<RecordWrite.Edit>().forEach { done.add(it.key.id) }
                }
            }
        }
        is PlantBatch.Move, PlantBatch.Quarantine -> {
            val reader = RecordReader(context.zone)
            val stored = list(space, "places").mapNotNull { reader.decode<Place>(it.data, keepMerges = true) }
            val directory = Places(stored)
            val added = if (action is PlantBatch.Move && action.typed)
                PlaceFormWrites.placeId(action.place, null, directory, role, context) else null
            val newPlaces = added?.writes.orEmpty()
            val places = Places(stored + newPlaces.mapNotNull { reader.decode<Place>(it.record.data) })
            val lights = list(space, "growLights").mapNotNull { reader.decode<GrowLight>(it.data) }
            val lookups = PlantLookups(places, lights)
            if (action is PlantBatch.Move) {
                val to = (added?.id ?: places.find(action.place)?.id)
                    ?.takeIf { places.roomOf(it)?.leftOn == null } ?: throw SelectionGone()
                cameIn = chosen.filter {
                    it.data.day("quarantinedSince") == null &&
                        PlantActionWrites.cameInside(guid(it.data.text("placeId")), to, places)
                }.map { it.key.id }
                newPlaces + PlantActionWrites.move(chosen, to, lookups, role, context)
            } else {
                val days = SettingsReader(latestSettings(person, context.zone)?.data).number("quarantineDays")
                    ?.takeIf { it > 0 } ?: 14
                chosen.filter { it.data.day("quarantinedSince") == null }.flatMap {
                    PlantActionWrites.setQuarantine(it, today, days, lookups, role, context)
                }
            }
        }
        PlantBatch.Checked -> ids.map { PlantFormSave.plantCheck(it, today, context) }
    }
    val count = when (action) {
        is PlantBatch.Care, is PlantBatch.Note, PlantBatch.Checked -> ids.size
        else -> writes.filterIsInstance<RecordWrite.Edit>().count { it.key.kind == "plants" && it.key.id in versions }
    }
    val moved = if (cameIn.isEmpty()) emptyMap() else PlantFormSave.records(writes, chosen)
        .filter { it.key.kind == "plants" && it.key.id in cameIn }.associate { it.key.id to it.data.listVersion() }
    val receipt = (action as? PlantBatch.Spare)?.let { spare ->
        val eligible = chosen.count { app.stikling.core.plantform.PlantRow(plantAsRead(it).data).inCollection }
        SpareReceipt(spare.mark, count, (eligible - count).coerceAtLeast(0))
    }
    return BatchResult(writes, count, moved, receipt)
}
