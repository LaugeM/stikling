package app.stikling.core.plants

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.TimelineEvent
import app.stikling.core.stock.enumOrNull
import app.stikling.core.stock.plusAmount
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.selectSubjects
import app.stikling.core.storage.subjectId
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.timestamp
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/** Same two amounts as PlantLineage.Given, independent of the year or choice of currency. */
data class PlantYield(val cost: String?, val broughtIn: String?)

/** The plant's own diary entries and the subtotal of its priced cutting handovers, from one timeline read. */
internal class YieldHistory(val changes: List<RawRecord>, val handovers: String?)

private data class Handover(val occurred: Instant, val created: Instant, val price: String)

internal suspend fun RecordStore.yieldHistory(
    space: RecordSpace, plantId: String, batchIds: Set<String>, zone: TimeZone,
): YieldHistory {
    val timeline = RecordKinds.timeline.name
    if (batchIds.isEmpty()) return YieldHistory(forSubject(space, timeline, plantId), "0")

    // The tablet/phone store can select while reading. Keep only the plant's diary and a few fields per priced sale.
    val sales = mutableListOf<Handover>()
    val changes = selectSubjects(space, timeline, batchIds + plantId) { raw ->
        val fields = raw.data
        val subject = fields.subjectId()
        if (subject in batchIds && !fields.isDeleted() && fields.matches("subjectType", SubjectType.Propagation) &&
            fields.enumOrNull<TimelineEvent>("event") == TimelineEvent.GaveAway) {
            fields.amount("price")?.let { price ->
                sales += Handover(timestamp(fields.text("occurredAt"), zone) ?: MIN_INSTANT,
                    timestamp(fields.text("createdAt"), zone) ?: MIN_INSTANT, price)
            }
        }
        raw.takeIf { subject == plantId }
    }
    // PlantDetail passes all qualifying entries in TimelineOrder.NewestFirst order, across batches.
    sales.sortWith(compareByDescending<Handover> { it.occurred }.thenByDescending { it.created })
    return YieldHistory(changes, sales.asSequence().map { it.price }.incomeTotal())
}

internal fun plantYield(id: String, plant: JsonObject, liveChildren: List<RawRecord>, handovers: String?): PlantYield? {
    val cost = plant.amount("pricePaid")?.positive()
    // PlantLineage.Given first sums the direct, sold children and the handovers separately. Decimal addition
    // can round at its precision limit, so adding every price to one running total is not equivalent.
    val children = liveChildren.asSequence()
        .filter { it.key.id != id && it.data.matches("status", PlantStatus.Sold) }
        .mapNotNull { it.data.amount("soldPrice") }.incomeTotal()
    val income = if (children == null || handovers == null) null
        else sequenceOf(children, handovers).incomeTotal()?.positive()
    return if (cost == null && income == null) null else PlantYield(cost, income)
}

// A subtotal outside the decimal range invalidates the whole income, never the purchase cost.
private fun Sequence<String>.incomeTotal(): String? = try {
    fold("0", ::plusAmount)
} catch (_: IllegalArgumentException) {
    null
}

private inline fun <reified E : Enum<E>> JsonObject.matches(field: String, expected: E): Boolean {
    val raw = webField(field) as? JsonPrimitive ?: return false
    return DotNetEnum.parse(raw.content, enumValues<E>().asList(), ignoreCase = true) == expected
}

// Ignore an unreadable amount instead of taking away the rest of the plant page.
private fun JsonObject.amount(field: String): String? =
    try { storedDecimal(webField(field)) } catch (_: IllegalArgumentException) { null }

private fun String.positive(): String? = takeIf { it != "0" && !it.startsWith('-') }
