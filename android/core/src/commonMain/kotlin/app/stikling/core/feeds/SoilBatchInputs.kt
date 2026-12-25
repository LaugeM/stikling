package app.stikling.core.feeds

import app.stikling.core.model.DotNetText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Check only the types that the web reader binds. Absent properties keep their model defaults.
 * This is not validation of a new form: old negative amounts, unknown members and nullable values
 * need not be rewritten. Check every present spelling, even when a later one overrides it.
 */
internal fun RawRecord.checkSoilInput(zone: TimeZone) {
    fun text(value: JsonElement) { requireNotNull(value.string) }
    fun link(value: JsonElement) { requireNotNull(guid(value.string)) }
    fun day(value: JsonElement) {
        val s = requireNotNull(value.string)
        val d = LocalDate.parse(s)
        require(d.year in 1..9999 && d.toString() == s)
    }
    fun time(value: JsonElement) { requireNotNull(timestamp(value.string, zone)) }
    fun decimal(value: JsonElement) { requireNotNull(storedDecimal(value)) }
    fun optional(value: JsonElement, read: (JsonElement) -> Unit) {
        if (value != JsonNull) read(value)
    }

    for ((field, value) in data) {
        val name = DotNetText.ignoreCaseKey(field)
        when (name) {
            "ID" -> { link(value); require(guid(value.string) == key.id); continue }
            "CREATEDAT", "UPDATEDAT" -> { time(value); continue }
            "DELETEDAT" -> { optional(value, ::time); continue }
        }
        when (key.kind) {
            "soilBatches" -> when (name) {
                "SOILMIXID" -> link(value)
                "MIXNAME", "NOTES" -> optional(value, ::text)
                "MIXEDON" -> day(value)
                "USEDUPON" -> optional(value, ::day)
            }
            "batchMixings" -> when (name) {
                "BATCHID" -> link(value)
                "MIXEDON" -> day(value)
                "LITRES" -> decimal(value)
            }
            "supplyEntries" -> when (name) {
                "SUPPLYID" -> link(value)
                "AT" -> time(value)
                "AMOUNT", "PRICE" -> optional(value, ::decimal)
                "SELLERID", "USEDFORID" -> optional(value, ::link)
                // SupplyEntry.Kind has a tolerant converter. Even unknown non-string tokens are valid.
            }
            "soilMixes" -> when (name) {
                "NAME", "NOTES" -> optional(value, ::text)
                "RETIREDON" -> optional(value, ::day)
                "UNIT" -> feedForm("soilMixes", JsonObject(mapOf("unit" to value)), emptyMap(), false)
                "INGREDIENTS" -> if (value != JsonNull) {
                    for (item in requireNotNull(value as? JsonArray)) {
                        if (item == JsonNull) continue
                        for ((member, entry) in requireNotNull(item as? JsonObject)) when (DotNetText.ignoreCaseKey(member)) {
                            "NAME" -> optional(entry, ::text)
                            "AMOUNT" -> optional(entry, ::decimal)
                            "SUPPLYID" -> optional(entry, ::link)
                        }
                    }
                }
            }
        }
    }
}
