package app.stikling.core.today

import app.stikling.core.model.*
import app.stikling.core.sync.MergeLink
import app.stikling.core.sync.MergeTargets
import app.stikling.core.sync.authoredFirstByCreatedAt
import app.stikling.core.sync.isInferredByCreatedAt
import kotlinx.datetime.*

private val oldest = compareBy<Mergeable>({ it.createdAt }, { it.id })

private class Directory<T : Mergeable>(records: List<T>, private val inferred: (T) -> Boolean = { false }) {
    val byId = records.associateBy { it.id }
    private val targets by lazy {
        MergeTargets(byId.values.map { MergeLink(it.id, it.createdAt, it.deletedAt != null, it.mergedIntoId, inferred(it)) })
    }
    fun find(id: String?): T? {
        val record = byId[id] ?: return null
        return if (record.deletedAt == null) record else byId[targets.find(id)]
    }
    fun deletedEnd(id: String?): T? = byId[targets.deletedEnd(id)]
}

internal fun cleanPlace(name: String?) = name?.split('/')?.map { it.trim() }
    ?.filter { it.isNotEmpty() }?.joinToString(" / ")?.ifEmpty { null }

class Places(places: List<Place> = emptyList()) {
    private val directory = Directory(places)
    private val byId = directory.byId
    fun find(id: String?) = directory.find(id)
    val live by lazy { byId.values.filter { find(it.id) == it }.sortedWith(oldest) }
    val rooms by lazy { live.filter { find(it.roomId) == null } }
    val currentRooms by lazy { rooms.filter { it.leftOn == null } }

    /** The spots inside a room, including the ones that came with a room merged into it. */
    fun spotsIn(roomId: String) = live.filter { it.roomId != null && find(it.roomId)?.id == roomId }

    fun roomOf(id: String?) = find(id)?.let { find(it.roomId) ?: it }
    fun nameOf(id: String?) = find(id)?.let {
        if (it.roomId == null) it.name else cleanPlace("${find(it.roomId)?.name.orEmpty()}/${it.name}")
    }

    fun isOutdoors(id: String?) = find(id)?.let { it.outdoors || find(it.roomId)?.outdoors == true } == true
    fun isFrostFree(id: String?) = find(id)?.let { it.frostFree || find(it.roomId)?.frostFree == true } == true
    fun canBringInTo(id: String) = !isOutdoors(id) || isFrostFree(id)
    fun isIn(id: String?, scopeId: String?): Boolean {
        val place = find(id) ?: return false
        val scope = find(scopeId) ?: return false
        return place.id == scope.id || find(place.roomId)?.id == scope.id
    }

    internal fun namesEverUsed() = buildMap<String, String> {
        for (place in live) nameOf(place.id)?.lowercase()?.let { if (it !in this) put(it, place.id) }
        for (place in byId.values.sortedWith(oldest)) {
            val current = find(place.id) ?: continue
            val old = cleanPlace("${byId[place.roomId]?.name.orEmpty()}/${place.name}") ?: continue
            if (old.lowercase() !in this) put(old.lowercase(), current.id)
        }
    }
}

data class OrderView(val order: Order, val items: List<OrderItem>, val sellerId: String?, val sellerName: String?) {
    val isOnTheWay get() = items.any { !it.didNotCome && it.plantId == null && it.propagationId == null }
}

data class OrderArriving(val orderId: String, val sellerName: String?, val expectedOn: LocalDate, val isToday: Boolean)

internal fun orderViews(orders: List<Order>, items: List<OrderItem>, sellers: List<Seller>): List<OrderView> {
    val byOrder = items.sortedWith(compareBy({ it.createdAt }, { it.id })).groupBy { it.orderId }
    val directory = Directory(sellers) { isInferredByCreatedAt(it.createdAt) }
    val live = authoredFirstByCreatedAt(sellers.filterNot { it.isDeleted }, { it.createdAt }, { it.id })
    fun clean(value: String?) = value?.trim()?.replace(Regex("""\s+"""), " ")?.ifEmpty { null }
    return orders.sortedWith(compareByDescending<Order> { it.orderedOn }.thenByDescending { it.createdAt }.thenBy { it.id })
        .map { order ->
            val name = clean(order.sellerName)
            val seller = when {
                order.sellerId != null -> directory.find(order.sellerId)
                name == null || sellers.isEmpty() -> null
                else -> live.firstOrNull { clean(it.name).equals(name, true) } ?: directory.find(sellerId(name))
            }
            val shown = seller?.name ?: clean(directory.deletedEnd(order.sellerId)?.name) ?: name
            OrderView(order, byOrder[order.id].orEmpty(), seller?.id, shown)
        }
}
