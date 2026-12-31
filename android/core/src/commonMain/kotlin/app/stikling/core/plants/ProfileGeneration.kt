package app.stikling.core.plants

import app.stikling.core.backup.plantName
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import kotlinx.serialization.json.JsonObject

/** A displayed generation, with the destination of the oldest known plant rather than just its name. */
data class ProfileGeneration(val number: Int, val oldestId: String, val oldestName: String)

/** PlantLineage.Ancestors, nearest first. A cutting is not itself a plant, even if its id matches one. */
internal inline fun ancestorsInLine(
    subjectPlantId: String?, firstParentId: String?, find: (String) -> JsonObject?,
    parentOf: (JsonObject) -> String?,
): List<JsonObject> = buildList {
    val seen = mutableSetOf<String>()
    if (subjectPlantId != null) seen.add(subjectPlantId)
    var id = firstParentId
    while (id != null && seen.add(id)) {
        val parent = find(id) ?: break
        add(parent)
        id = parentOf(parent)
    }
}

private inline fun profileGeneration(
    subjectPlantId: String?, parentId: String?, language: String, find: (String) -> JsonObject?,
): ProfileGeneration? {
    val line = ancestorsInLine(subjectPlantId, parentId, find) { guid(it.text("parentPlantId")) }
    if (line.size < 2) return null // The web profiles already name a direct parent; do not repeat it as generation one.
    val oldest = line.last()
    val id = requireNotNull(guid(oldest.text("id")))
    return ProfileGeneration(line.size, id, oldest.plantName(id, language))
}

/**
 * A parent must exist under the same id on the web and in the local profile routes. The web reads
 * the last spelling (via text/webField), while those routes open the actual record key. Treat a
 * conflicting alias as a missing ancestor, never as another plant or a dead link.
 */
private fun RawRecord.profileAncestor(id: String): JsonObject? =
    data.takeIf { key.id == id && guid(it.text("id")) == id && !it.isDeleted() }

/** The plant profile has already read its non-deleted plants, including those living elsewhere. */
internal fun plantProfileGeneration(
    subjectId: String, parentId: String?, records: List<RawRecord>, language: String,
): ProfileGeneration? {
    if (parentId == null) return null
    val byId = records.associateBy { it.key.id }
    return profileGeneration(subjectId, parentId, language) { byId[it]?.profileAncestor(it) }
}

/** Only an opened cutting's profile follows the parents, and only in its own collection. */
internal suspend fun PropagationLoader.batchProfileGeneration(batch: Batch, language: String): ProfileGeneration? =
    profileGeneration(null, batch.parentId, language) { id ->
        // The empty Guid can be present as an unknown reference but can never be a stored plant key.
        if (id == "00000000-0000-0000-0000-000000000000") null
        else store.find(RecordKey(space, RecordKinds.plants.name, id))?.profileAncestor(id)
    }
