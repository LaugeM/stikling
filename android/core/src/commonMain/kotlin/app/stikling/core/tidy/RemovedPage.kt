package app.stikling.core.tidy

import app.stikling.core.care.SubjectType
import app.stikling.core.sync.CollectionRole
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** String resources supplied by the caller. A name from the record is never translated. */
class RemovedPageLabels(
    val unknownPlant: String,
    val unknownCutting: String,
    val noteWithoutText: String,
    val photoOf: (String) -> String,
)

/** Only present when the web and sync disagree about a stored removal. Not persisted. */
data class RemovalSpellings(val web: Instant?, val sync: Instant?)

data class RemovedPageRow(
    val item: RemovedItem,
    val title: String,
    val ownerName: String?,
    val daysAgo: Int,
    val removalSpellings: RemovalSpellings? = null,
    val ownerRemovalSpellings: RemovalSpellings? = null,
) {
    val noteOn: String? get() = ownerName.takeIf { item.kind == RemovedKind.Note }
    val alsoPutsBack: String? get() = ownerName.takeIf { item.owner?.isRemoved == true }
    val openLink: String get() = when (item.kind) {
        RemovedKind.Plant -> "plants/" + item.id
        RemovedKind.Propagation -> "propagations/" + item.id
        else -> requireNotNull(item.owner).let {
            (if (it.type == SubjectType.Propagation) "propagations/" else "plants/") + it.id
        }
    }
}

data class RemovedSection(val kind: RemovedKind, val rows: List<RemovedPageRow>)
data class RemovedPage(val sections: List<RemovedSection>, val stripped: Int) {
    val empty: Boolean get() = sections.isEmpty()
}

object RemovedPageRules {
    /** This route needs Edit, even when a helper owns a photo and could otherwise send a photo edit. */
    fun mayOpen(role: CollectionRole) = role == CollectionRole.Editor

    fun show(report: RemovedReport, role: CollectionRole, now: Instant, zone: TimeZone, labels: RemovedPageLabels,
             spellings: (RemovedKind, String) -> RemovalSpellings? = { _, _ -> null }): RemovedPage {
        require(mayOpen(role)) { "This page needs edit access." }
        val today = now.toLocalDateTime(zone).date
        val rows = report.items.map { item ->
            val ownerName = item.owner?.let {
                it.name ?: if (it.type == SubjectType.Propagation) labels.unknownCutting else labels.unknownPlant
            }
            val title = when (item.kind) {
                RemovedKind.Photo -> labels.photoOf(requireNotNull(ownerName))
                RemovedKind.Note -> item.text ?: labels.noteWithoutText
                RemovedKind.Plant -> item.name ?: labels.unknownPlant
                RemovedKind.Propagation -> item.name ?: labels.unknownCutting
            }
            val ownerSpellings = item.owner?.let {
                spellings(if (it.type == SubjectType.Propagation) RemovedKind.Propagation else RemovedKind.Plant, it.id)
            }
            RemovedPageRow(item, title, ownerName, maxOf(0, item.removedAt.toLocalDateTime(zone).date.daysUntil(today)),
                spellings(item.kind, item.id), ownerSpellings)
        }.groupBy { it.item.kind }
        return RemovedPage(RemovedKind.entries.mapNotNull { kind -> rows[kind]?.let { RemovedSection(kind, it) } }, report.stripped)
    }
}
