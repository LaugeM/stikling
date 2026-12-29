package app.stikling.core.crosses

import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.displayName
import kotlinx.serialization.json.*

/** Facts stay attached to the identity, whether its card currently opens a page or selects a column. */
data class BreedingChildCard(
    val id: String, val href: String, val name: String, val number: String?, val photo: String?,
    val status: String, val owner: String?, val day: String?, val count: Int, val left: Int?, val batch: Boolean,
)

internal fun breedingCard(row: RawRecord, language: String, photos: Map<String, RawRecord>): BreedingChildCard {
    val o = row.data
    fun text(k: String) = (o.webField(k) as? JsonPrimitive)?.contentOrNull
    fun n(k: String, default: Int = 0) = (o.webField(k) as? JsonPrimitive)?.intOrNull ?: default
    val batch = row.key.kind == "propagations"
    val q = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) }
    val type = text("type")?.let { DotNetEnum.parse(it, PropagationType.entries, true) } ?: PropagationType.Cutting
    val subject = if (batch) Propagation(id = row.key.id, nickname = text("nickname"), genus = text("genus"),
        species = text("species"), cultivar = text("cultivar"), nameQualifier = q, nameNote = text("nameNote"), type = type)
    else Plant(id = row.key.id, nickname = text("nickname"), genus = text("genus"), species = text("species"),
        cultivar = text("cultivar"), nameQualifier = q, nameNote = text("nameNote"))
    val owner = text("livesWith").clean()
    val status = when {
        batch -> {
            val stage = text("stage")?.let { DotNetEnum.parse(it, PropagationStage.entries, true) }
                ?: PropagationStage.Started.takeIf { text("stage") == null }
            when {
                stage == null -> "NotSaid"
                type != PropagationType.Seed -> "Stage" + stage.name
                else -> "Stage" + when (stage) {
                    PropagationStage.Started -> "Sown"; PropagationStage.Rooting -> "Germinating"
                    PropagationStage.Rooted -> "Sprouted"; else -> stage.name
                }
            }
        }
        text("livesElsewhere") == "true" -> if (owner == null) "StatusNotYours" else "StatusLivesWith"
        else -> {
            val st = text("status")?.let { DotNetEnum.parse(it, PlantStatus.entries, true) }
                ?: PlantStatus.Active.takeIf { text("status") == null }
            if (st == PlantStatus.Active && guid(text("pottedWithPlantId")) != null) "StatusPottedWithOther"
            else st?.let { "Status" + it.name } ?: "NotSaid"
        }
    }
    val count = if (batch) n("initialCount", 1) - n("splitOffCount") else n("count", 1)
    val left = if (batch) (count - n("pottedUpCount") - n("givenAwayCount") - n("failedCount")).takeIf { it != count } else null
    // CoverPhotos.Shown: a reference or a deleted photo isn't a cover. A cover that hasn't
    // arrived yet can still be found in the local media cache.
    val cover = guid(text("coverPhotoId"))?.takeUnless { id -> photos[id]?.let { photo ->
        photo.isDeleted() || photo.data.isDeletedByNameOnly() || photo.data.webField("isReference") == JsonPrimitive(true) ||
            guid(photo.data.webField("subjectId").string)?.let { it != row.key.id } == true
    } == true }
    return BreedingChildCard(row.key.id, row.key.kind + "/" + row.key.id, subject.displayName(language),
        text("collectionNumber").clean(), cover, status, owner, text(if (batch) "startedOn" else "acquiredOn"), count, left, batch)
}
