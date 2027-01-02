package app.stikling.core.plantform

import app.stikling.core.model.DotNetText
import app.stikling.core.plants.listVersion
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Nothing was written. A changed set is shown again with a fresh confirmation, never applied on the old one. */
class SpeciesLikesChanged(val next: SpeciesLikesOffer?) : IllegalArgumentException("changed")

/** Compact proof of exactly which change the user saw. The targets are re-read under the pull lock at confirmation.
 * Unrelated fields/unknown month kinds survive; a new sibling, new species or a conflicting change requires a new offer. */
@Serializable
data class SpeciesLikesOffer(val sourceId: String, val genus: String, val species: String, val values: JsonObject,
    val count: Int, val version: String) {
    companion object {
        private val keys = listOf("likesLight", "likesWater", "likesHumidity", "growingSeason", "restHow", "lowestTemperature") +
            GoodMonthKind.entries.map { it.name }
        private val kinds = GoodMonthKind.entries.map { it.name }.toSet()
        private fun value(row: JsonObject, key: String): JsonElement = if (key in kinds)
            JsonArray(PlantFormDraft.months(row, key).map(::JsonPrimitive)) else row[key] ?: JsonNull
        private fun speciesOf(row: JsonObject): Pair<String, String>? {
            val p = PlantRow(row)
            if (p.tolerant("nameQualifier", SurenessName.entries) in setOf(SurenessName.Sp, SurenessName.Unknown)) return null
            return (formText(p.text("genus")) ?: return null) to (formText(p.text("species")) ?: return null)
        }
        private fun same(a: Pair<String, String>, b: Pair<String, String>) =
            DotNetText.lower(a.first) == DotNetText.lower(b.first) && DotNetText.lower(a.second) == DotNetText.lower(b.second)
        fun after(before: JsonObject, saved: RawRecord, others: List<RawRecord>): SpeciesLikesOffer? {
            val row = plantAsRead(saved).data
            val name = speciesOf(row) ?: return null
            val values = JsonObject(keys.filter { value(before, it) != value(row, it) }.associateWith { value(row, it) })
            if (values.isEmpty()) return null
            val started = SpeciesLikesOffer(saved.key.id, name.first, name.second, values, 0, "")
            val targets = started.targets(others, saved.key.space)
            return if (targets.isEmpty()) null else started.copy(count = targets.size, version = started.version(targets))
        }
    }

    private fun changes(row: JsonObject): JsonObject {
        val result = mutableMapOf<String, JsonElement>()
        var months = row["goodMonths"]
        for ((key, raw) in values) {
            if (key in kinds) {
                // A newer shape is not ours to replace with a map. Do not offer this row as writable.
                if (months != null && months != JsonNull && months !is JsonObject) return JsonObject(emptyMap())
                months = PlantFormDraft.withMonths(months, key, (raw as JsonArray).map { it.jsonPrimitive.int })
            }
            else result[key] = raw
        }
        if (months != row["goodMonths"]) result["goodMonths"] = months ?: JsonNull
        val season = (result["growingSeason"] ?: row["growingSeason"])?.let { it as? JsonPrimitive }?.contentOrNull
        if (season !in setOf("Summer", "Winter")) result["restHow"] = JsonNull
        return JsonObject(result.filter { (k, v) -> (row[k] ?: JsonNull) != v })
    }

    private fun targets(all: List<RawRecord>, space: RecordSpace) = all.filter { other ->
        if (other.key.space != space || other.key.kind != RecordKinds.plants.name || other.key.id == sourceId || !other.isLiveForLinks()) return@filter false
        val row = plantAsRead(other).data
        PlantRow(row).inCollection && speciesOf(row)?.let { same(it, genus to species) } == true && changes(row).isNotEmpty()
    }.sortedBy { it.key.id }

    private fun version(rows: List<RawRecord>): String {
        val relevant = values.keys + if ("restHow" in values || "growingSeason" in values) setOf("restHow","growingSeason") else emptySet()
        return JsonObject(rows.associate { other ->
            val row = plantAsRead(other).data
            other.key.id to JsonObject(relevant.sorted().associateWith { value(row, it) } +
                ("displayName" to JsonPrimitive(PottedTogetherWrites.displayName(PlantRow(row)))))
        }).listVersion()
    }
    private fun verified(all: List<RawRecord>, space: RecordSpace): List<RawRecord> {
        val source = all.singleOrNull { it.key == RecordKey(space, RecordKinds.plants.name, sourceId) && it.isLiveForLinks() }
        val row = source?.let { plantAsRead(it).data } ?: throw SpeciesLikesChanged(null)
        if (speciesOf(row)?.let { same(it, genus to species) } != true || values.any { (k,v) -> value(row,k) != v })
            throw SpeciesLikesChanged(null)
        val rows = targets(all, space)
        val now = version(rows)
        if (rows.size != count || now != version) throw SpeciesLikesChanged(
            if (rows.isEmpty()) null else copy(count = rows.size, version = now))
        return rows
    }
    fun names(all: List<RawRecord>, space: RecordSpace): List<String> = verified(all, space).map {
        PottedTogetherWrites.displayName(PlantRow(plantAsRead(it).data))
    }
    fun writes(all: List<RawRecord>, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection) { "role" }
        return verified(all, ctx.space).map { original ->
            val row = plantAsRead(original).data
            val set = changes(row).toMutableMap()
            if ((timestamp(row["createdAt"].string, ctx.zone) ?: formEpoch) == formEpoch) set["createdAt"] = JsonPrimitive(formStamp(ctx.now))
            set["updatedAt"] = JsonPrimitive(updatedPast(original.data, ctx))
            RecordWrite.Edit(original.key, set.map { (key,v) -> JsonEdit.Set(listOf(JsonStep.Field(key)),v) })
        }
    }
}
