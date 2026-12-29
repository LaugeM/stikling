package app.stikling.core.tidy

import app.stikling.core.names.TidyResult
import app.stikling.core.names.TidyWrites
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext

enum class TidySection { NoGenus, NoPhoto, NoRoom, ParentMissing, MaybeSame, UnusedTags, UnusedProducts, UnusedMixes }

data class TidySectionSize(val section: TidySection, val total: Int) {
    val canToggle: Boolean get() = total > 20
    fun visible(expanded: Boolean): Int = if (expanded) total else minOf(20, total)
}

enum class TidyRemovalKind { Tag, Product, Mix }
data class TidyRemoval(val kind: TidyRemovalKind, val item: String)

/** Each section is closed initially. The caller owns expansion and the single pending confirmation. */
object TidyUpRules {
    const val removedWindowDays = 30
    fun mayOpen(role: CollectionRole) = role == CollectionRole.Editor

    fun sections(report: TidyReport): List<TidySectionSize> = listOf(
        TidySectionSize(TidySection.NoGenus, report.noGenus.size), TidySectionSize(TidySection.NoPhoto, report.noPhoto.size),
        TidySectionSize(TidySection.NoRoom, report.noRoom.size), TidySectionSize(TidySection.ParentMissing, report.parentMissing.size),
        TidySectionSize(TidySection.MaybeSame, report.maybeSame.size), TidySectionSize(TidySection.UnusedTags, report.unusedTags.size),
        TidySectionSize(TidySection.UnusedProducts, report.unusedProducts.size), TidySectionSize(TidySection.UnusedMixes, report.unusedMixes.size),
    ).filter { it.total > 0 }

    fun mayConfirm(role: CollectionRole, busy: Boolean, pending: TidyRemoval?, chosen: TidyRemoval) =
        mayOpen(role) && !busy && pending == chosen
}

/** Prepare edits from fresh records at the second tap, never from the report the person saw earlier. */
class TidyUpActions(private val store: RecordStore) {
    suspend fun remove(c: WriteContext, role: CollectionRole, busy: Boolean, pending: TidyRemoval?, chosen: TidyRemoval): TidyResult {
        require(TidyUpRules.mayConfirm(role, busy, pending, chosen))
        suspend fun list(kind: String) = store.list(c.space, kind)
        return when (chosen.kind) {
            TidyRemovalKind.Tag -> TidyWrites.removeTag(list("plants"), list("savedViews"), list("careIntervals"), chosen.item, c, role)
            TidyRemovalKind.Product -> TidyWrites.removeProduct(list("products"), list("careLogs"), list("propagationCareLogs"),
                list("feeds"), list("supplies"), list("feedMixings"), chosen.item, c, role)
            TidyRemovalKind.Mix -> TidyWrites.removeMix(list("soilMixes"), list("plants"), list("propagations"), list("soilBatches"), chosen.item, c, role)
        }
    }

    suspend fun notTheSame(c: WriteContext, role: CollectionRole, busy: Boolean, pair: TidyPair): RecordWrite {
        require(TidyUpRules.mayOpen(role) && !busy)
        return TidyWrites.notTheSame(store.list(c.space, "putOffs"), pair.first.id, pair.second.id, c, role)
    }
}
