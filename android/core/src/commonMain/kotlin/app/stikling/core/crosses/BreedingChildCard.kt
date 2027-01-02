package app.stikling.core.crosses

import app.stikling.core.care.SubjectType
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.today.displayName
import kotlinx.serialization.json.*

/** Facts stay attached to the identity, whether its card currently opens a page or selects a column. */
data class BreedingChildCard(
    val id: String, val href: String, val name: String, val number: String?, val photo: String?,
    val status: String, val owner: String?, val day: String?, val count: Int, val left: Int?, val batch: Boolean,
)

/** An explicitly chosen photo stays with a potted-up plant without being copied. Its recorded
 * owner may be the plant itself or the propagation named in fromPropagationId (CarriedPhotos.Cover).
 * This is never permission to pick the propagation's newest photo automatically. */
internal fun chosenSeedlingCover(row: RawRecord, photos: Map<String, RawRecord>, ambiguous: Set<String>): String? {
    fun idOf(data: JsonObject, key: String) = guid((data.webField(key) as? JsonPrimitive)?.contentOrNull)
    val id = idOf(row.data, "coverPhotoId") ?: return null
    val photo = photos[id] ?: return id // Metadata may arrive after the chosen media file.
    if (!photo.isLiveForLinks() || photo.data.webField("isReference") == JsonPrimitive(true)) return null
    val plant = row.key.kind == "plants"
    val parent = if (plant) idOf(row.data, "fromPropagationId") else null
    val owner = idOf(photo.data, "subjectId")
    val rawType = photo.data.webField("subjectType")?.takeUnless { it == JsonNull }
    val matches = when {
        // An old explicit pointer may have no local owner metadata.
        owner == null -> rawType == null && photo.data.webField("subjectId").let { it == null || it == JsonNull }
        rawType == null -> (owner == row.key.id || owner == parent) &&
            (owner !in ambiguous || plant && owner == row.key.id && owner == parent)
        else -> when ((rawType as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, SubjectType.entries, true) }) {
            SubjectType.Plant -> plant && owner == row.key.id
            SubjectType.Propagation -> (!plant && owner == row.key.id) || (plant && owner == parent)
            else -> false
        }
    }
    return id.takeIf { matches }
}

internal fun breedingCard(row: RawRecord, language: String, photos: Map<String, RawRecord>, ambiguous: Set<String>): BreedingChildCard {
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
    val cover = chosenSeedlingCover(row, photos, ambiguous)
    return BreedingChildCard(row.key.id, row.key.kind + "/" + row.key.id, subject.displayName(language),
        text("collectionNumber").clean(), cover, status, owner, text(if (batch) "startedOn" else "acquiredOn"), count, left, batch)
}
