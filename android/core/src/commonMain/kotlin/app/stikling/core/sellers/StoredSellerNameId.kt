package app.stikling.core.sellers

import app.stikling.core.model.DotNetText
import app.stikling.core.pots.nameBasedRecordId
import kotlin.uuid.Uuid

/** Read-only fallback for an old order or source that kept the seller's original name rather than its id.
 * As in SellerName.IdFor, invariant lowercase doesn't expand dotted capital I. Never creates a seller. */
internal fun storedSellerNameId(cleanedName: String): String {
    val lower = cleanedName.split('\u0130').joinToString("\u0130") { DotNetText.lower(it) }
    return nameBasedRecordId(Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93"), "seller:" + lower)
}
