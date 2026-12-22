package app.stikling.core.rooms

/** A room's own walking order for going round it, kept on the room's record. */
object RoundOrders {
    /**
     * The items in the order set for the room. Ids that match no item are skipped. An item that isn't in the order
     * goes after the last item in the same place, or at the end when none is there. [items] is in the usual order.
     */
    fun <T> apply(items: List<T>, order: List<String>, idOf: (T) -> String, placeOf: (T) -> String?): List<T> {
        val positions = order.distinct().withIndex().associate { it.value to it.index }
        val result = items.filter { idOf(it) in positions }.sortedBy { positions[idOf(it)] }.toMutableList()
        for (item in items.filterNot { idOf(it) in positions }) {
            val at = placeOf(item)
            val last = if (at == null) -1 else result.indexOfLast { placeOf(it) == at }
            result.add(if (last < 0) result.size else last + 1, item)
        }
        return result
    }
}
