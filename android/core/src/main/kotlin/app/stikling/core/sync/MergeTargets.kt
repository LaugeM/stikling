package app.stikling.core.sync

import kotlin.time.Instant

/** The fields needed by Places.Find and SellerList.Find. */
data class MergeLink(
    val id: String,
    val createdAt: Instant,
    val deleted: Boolean,
    val mergedIntoId: String? = null,
)

/** Resolve IDs in one collection's places or sellers, never a mixture of the two. */
class MergeTargets(records: Iterable<MergeLink>) {
    private val byId = records.associateBy { requireNotNull(guid(it.id)) }

    fun find(id: String?): String? {
        var next = guid(id) ?: return null
        val path = mutableListOf<String>()
        val seen = mutableMapOf<String, Int>()
        while (true) {
            val record = byId[next] ?: return null
            if (!record.deleted) return next

            val start = seen[next]
            if (start != null) {
                // Only members of the cycle can survive, not earlier links leading into it.
                return path.subList(start, path.size)
                    .minWith(compareBy({ byId.getValue(it).createdAt }, { it }))
            }
            seen[next] = path.size
            path.add(next)
            next = guid(record.mergedIntoId) ?: return null
        }
    }
}
