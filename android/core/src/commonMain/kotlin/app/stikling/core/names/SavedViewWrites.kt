package app.stikling.core.names

import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.serialization.json.*
import kotlinx.serialization.Serializable

enum class ViewStatus { Active, Gone, All }
enum class ViewLikes { HighHumidity, StaysMoist, DriesOut, RestsInWinter, RestsInSummer, DarkerThanItLikes }
@Serializable
data class ViewPick(val fieldId: String?, val value: String?)
@Serializable
data class ViewFilters(
    val status: ViewStatus = ViewStatus.Active, val search: String? = null, val goneAs: PlantStatus? = null,
    val room: String? = null, val spot: String? = null, val genus: String? = null, val noGenus: Boolean = false,
    val likes: ViewLikes? = null, val tags: List<String?> = emptyList(), val picks: List<ViewPick> = emptyList(),
    val quarantine: Boolean = false, val dormant: Boolean = false, val problem: Boolean = false,
    val underGrowLight: Boolean = false, val lightAt: LightLevel? = null, val goodFor: GoodMonthKind? = null
) {
    fun encode(): String = buildList {
        clean(search)?.let { add("q=" + escape(it)) }
        if (status != ViewStatus.Active) add("status=" + status.name)
        goneAs?.let { add("gone=" + it.name) }
        room?.let { add("room=" + requireNotNull(guid(it))) }
        spot?.let { add("spot=" + requireNotNull(guid(it))) }
        clean(genus)?.let { add("genus=" + escape(it)) }
        if (noGenus) add("nogenus=1")
        likes?.let { add("likes=" + it.name) }
        tags.mapNotNull(::cleanTag).sortedBy(DotNetText::ignoreCaseKey).forEach { add("tag=" + escape(it)) }
        addAll(picks.map { pick -> pick.fieldId?.let {
            "field=" + escape(requireNotNull(guid(it)) + (pick.value?.let { v -> ":" + v } ?: ""))
        } ?: ("raised=" + escape(pick.value.orEmpty())) }.sorted())
        if (quarantine) add("quarantine=1")
        if (dormant) add("dormant=1")
        if (problem) add("problem=1")
        if (underGrowLight) add("growlight=1")
        lightAt?.let { add("light=" + it.name) }
        goodFor?.let { add("goodfor=" + it.name) }
    }.joinToString("&")
    private fun escape(s: String) = buildString {
        for (byte in s.encodeToByteArray(throwOnInvalidSequence = true)) {
            val n = byte.toInt() and 255
            val c = n.toChar()
            if (c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' || c in "-._~") append(c)
            else { val digits = "0123456789ABCDEF"; append('%'); append(digits[n / 16]); append(digits[n % 16]) }
        }
    }
}

internal fun clean(s: String?) = DotNetText.trim(s.orEmpty()).ifEmpty { null }
internal fun cleanTag(s: String?) = clean(s)?.split(' ')?.mapNotNull(::clean)?.joinToString(" ")
internal fun str(s: String?): JsonElement = s?.let(::JsonPrimitive) ?: JsonNull

object SavedViewWrites {
    fun save(rows: List<RawRecord>, name: String, filters: ViewFilters, sort: String?, layout: String?,
             columns: String?, tableSort: String?, danish: Boolean, c: WriteContext, role: CollectionRole): RecordWrite {
        authorize(c, role, "savedViews")
        val key = requireNotNull(clean(name)) { "A view needs a name." }
        val names = FieldNames(danish)
        val match = rows.scoped(c,"savedViews").firstOrNull { it.live(c) && names.equal(it.data.text("name").orEmpty(), key) }
        val body = buildJsonObject {
            put("name",key); put("filters",filters.encode());put("sort",str(sort));put("layout",str(layout))
            put("columns",str(columns));put("tableSort",str(tableSort))
        }
        return if (match != null) {
            // A missing Filters field deserializes as the empty string, not null.
            for (field in listOf("name","filters","sort","layout","columns","tableSort")) match.data.text(field)
            val effective = if (match.data.webField("filters") == null && body["filters"] == JsonPrimitive(""))
                JsonObject(body - "filters") else body
            edit(match, effective, c)
        } else {
            val fresh=id(c.newId());require(rows.none { it.key.id == fresh });makeRecord("savedViews",{ body.forEach { (k,v) -> put(k,v) } },fresh,c)
        }
    }

    fun delete(rows: List<RawRecord>, viewId: String, c: WriteContext, role: CollectionRole): List<RecordWrite> {
        authorize(c,role,"savedViews")
        val key=requireNotNull(guid(viewId))
        return listOfNotNull(rows.scoped(c,"savedViews").singleOrNull { it.key.id == key && it.live(c) }?.let { remove(it,c) })
    }
}
