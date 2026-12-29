package app.stikling.core.tidy

import app.stikling.core.care.enumCode
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.CareScope
import app.stikling.core.model.DotNetText
import app.stikling.core.names.cleanTag
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeletedToOne
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Check each typed binding in source order. The last spelling wins only if all were readable. */
private inline fun JsonObject.eachBinding(name: String, read: (JsonElement) -> Unit) {
    for ((field, value) in this) if (field.isWebField(name)) read(value)
}

private fun JsonElement.asGuidOrNull(): String? {
    if (this == JsonNull) return null
    require(this is JsonPrimitive && isString) { "A record reference must be a GUID string." }
    return requireNotNull(guid(content)) { "Invalid record reference." }
}

/** Plant.Tags has a C# setter: an explicit null, just like an omitted field, means no tags. */
internal fun JsonObject.tidyTags(): List<String> {
    var last: List<String> = emptyList()
    eachBinding("tags") { value ->
        last = if (value == JsonNull) emptyList() else requireNotNull(value as? JsonArray).mapNotNull { item ->
            if (item == JsonNull) null else {
                require(item is JsonPrimitive && item.isString) { "A tag must be text." }
                cleanTag(item.content)
            }
        }
    }
    return last
}

/**
 * The web deserializes records before deciding which to show or delete. A later null must not
 * hide a bad GUID from a previous spelling, even in a dose or a superseded list of doses. Never
 * normalize stored rows here: the ordinary last-value readers may run after this read-only pass.
 */
internal fun RawRecord.checkTidyReferences() {
    data.eachBinding("id") { require(it.asGuidOrNull() == key.id) { "Ambiguous record identity." } }
    fun references(vararg fields: String) {
        for (field in fields) data.eachBinding(field) { it.asGuidOrNull() }
    }
    when (key.kind) {
        "plants" -> { references("soilMixId", "placeId", "pottedWithPlantId", "parentPlantId"); data.tidyTags() }
        "propagations" -> references("soilMixId", "placeId", "parentPlantId")
        "places" -> references("roomId", "mergedIntoId")
        "photos" -> data.eachBinding("subjectId") { requireNotNull(it.asGuidOrNull()) }
        "supplies" -> references("productId")
        "soilBatches" -> data.eachBinding("soilMixId") { requireNotNull(it.asGuidOrNull()) }
        "careLogs", "propagationCareLogs", "feeds", "feedMixings" -> data.eachBinding(doseField) { value ->
            // The typed list can contain null and can be superseded. The effective list must still
            // be usable for a live record; the ordinary report/removal code enforces that separately.
            if (value != JsonNull) for (item in requireNotNull(value as? JsonArray)) {
                if (item != JsonNull) requireNotNull(item as? JsonObject).eachBinding("productId") { it.asGuidOrNull() }
            }
        }
    }
}

/** When deletion is disputed, keep references and never rewrite a plant's tags. With no exact
 * deletedAt, a sync-readable version (id and updatedAt) is live to sync. A web-only legacy row
 * without a sync version still follows the web reader; explicit contradictions always stay protected. */
internal fun RawRecord.tidyDisputedDeletion(zone: TimeZone) = data.isDeletedToOne() &&
    ("deletedAt" in data || RecordStamp.read(data, zone) != null)

// A mixed can keeps its own ProductDose list rather than the current recipe's list.
private val RawRecord.doseField get() = if (key.kind == "feedMixings") "doses" else "products"
private enum class TidyDoseUnit { Millilitres, Grams, Drops }
private enum class TidyWaterUnit { Litres, Millilitres }

/** The same typed references for the report and the final check. Null lists and elements are empty on the web. */
internal fun RawRecord.tidyDoseIds(): List<String> {
    val doses = data.webField(doseField)?.takeUnless { it == JsonNull } ?: return emptyList()
    return requireNotNull(doses as? JsonArray).mapNotNull { item ->
        if (item == JsonNull) return@mapNotNull null
        val dose = requireNotNull(item as? JsonObject)
        storedDecimal(dose.webField("amount"))
        dose.webField("per")?.let { requireNotNull(storedDecimal(it)) }
        dose.text("name")
        dose.enumCode<TidyDoseUnit>("unit", false)
        dose.enumCode<TidyWaterUnit>("perUnit", false)
        dose.idAt("productId")
    }
}

/** PlantListFilters stores each tag in its own escaped query value (a literal + is not a space).
 * If an old filter cannot be decoded, we cannot promise a tag is unused. Keep tags in that case. */
internal fun tidyReferencedTags(views: List<RawRecord>, intervals: List<RawRecord>): Set<String>? {
    val keys = mutableSetOf<String>()
    fun add(value: String?) { cleanTag(value)?.let { keys.add(DotNetText.ignoreCaseKey(it)) } }
    for (view in views) {
        for (pair in view.data.text("filters").orEmpty().split('&')) {
            if (!pair.startsWith("tag=")) continue
            val tag = try { pair.substring(4).decodeURLPart() } catch (_: URLDecodeException) { return null }
            if ('\uFFFD' in tag) return null
            add(tag)
        }
    }
    for (interval in intervals) {
        if (interval.data.enumCode<CareScope>("scope", false) == CareScope.Tag.ordinal) add(interval.data.text("tag"))
    }
    return keys
}
