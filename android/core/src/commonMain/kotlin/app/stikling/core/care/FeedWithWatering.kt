package app.stikling.core.care

import app.stikling.core.model.Feed
import app.stikling.core.model.inAnyCase
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The rule for a plant that gets its feed with the watering: the feed goes in on every
 * watering, or every second or third. Ports `FeedWithWatering` and `Feed.Doses`.
 */
object FeedWithWatering {
    /**
     * True when the feed is due on a watering or topping up on [day] that is about to be saved.
     * It counts the waterings after the last feed, this one included, and the feed is due when that
     * reaches [every] (1 when not set). The last feed is the newest Fertilised entry or ToppedUp
     * entry with products. With none ever, it is due. [plantLogs] is the plant's care entries,
     * without the one being written. Deleted ones are ignored.
     */
    fun isDue(plantLogs: Iterable<CareLog>, day: LocalDate, every: Int?): Boolean {
        val existing = plantLogs.filterNot { it.isDeleted }
        val last = existing.filter {
            it.kind == CareKind.Fertilised || it.kind == CareKind.ToppedUp && it.products.isNotEmpty()
        }.maxOfOrNull { it.occurredOn } ?: return true
        val count = existing.count {
            (it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp) && it.occurredOn > last
        } + (if (day > last) 1 else 0)
        return count >= maxOf(1, every ?: 1)
    }

    /**
     * The doses to log, each a copy as `ProductDose` serializes. A product that still exists lends its
     * current name, so renaming a bottle doesn't leave the feed saying the old one. [products] are the
     * stored product records. A field the dose lacks is written as the model's default, and fields
     * this version doesn't know stay after the known ones, as the web app writes them.
     */
    fun doses(feed: Feed, products: List<RawRecord>): List<JsonObject> {
        val current = products.mapNotNull { record ->
            val data = record.data
            if (record.isDeleted()) return@mapNotNull null
            val name = (data.webField("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (name.isNullOrEmpty()) null else record.key.id to name
        }.toMap()

        return feed.products.map { stored ->
            val dose = stored.inAnyCase(DOSE_FIELDS)
            val id = guid(dose["productId"].string)
            val renamed = id?.let(current::get)
            JsonObject(buildMap {
                put("productId", dose["productId"] ?: JsonNull)
                put("name", renamed?.let(::JsonPrimitive) ?: dose["name"] ?: JsonPrimitive(""))
                put("amount", dose["amount"] ?: JsonNull)
                put("unit", dose["unit"] ?: JsonPrimitive("Millilitres"))
                put("per", dose["per"] ?: JsonPrimitive(1))
                put("perUnit", dose["perUnit"] ?: JsonPrimitive("Litres"))
                for ((name, value) in dose) if (name !in DOSE_FIELDS) put(name, value)
            })
        }
    }

    /** The checks `CareLog.Validate` makes of doses: a name, no negative amount, and some water to measure it in. */
    fun valid(doses: List<JsonObject>): Boolean = doses.all { dose ->
        val name = (dose.webField("name") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val amount = (dose.webField("amount") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDoubleOrNull()
        val per = (dose.webField("per") as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 1.0
        !name.isNullOrBlank() && (amount == null || amount >= 0) && per > 0
    }

    private val DOSE_FIELDS = setOf("productId", "name", "amount", "unit", "per", "perUnit")
}
