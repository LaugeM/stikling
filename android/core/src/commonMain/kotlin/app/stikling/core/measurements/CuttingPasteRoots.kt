package app.stikling.core.measurements

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.webChoice
import app.stikling.core.settings.SettingsReader
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

/** Only the number, in the reader's unit. Never pass a measurement or diary entry to the clipboard. */
data class CuttingPasteRoots(val number: String, val inches: Boolean)

/** ShareSheet takes the most recently measured root length still attached to this cutting's live history. */
suspend fun cuttingPasteRoots(store: RecordStore, space: RecordSpace, subject: String, person: RecordSpace,
    zone: TimeZone, danish: Boolean): CuttingPasteRoots? {
    fun RawRecord.onCutting() = !isDeleted() && data.webChoice("subjectType", SubjectType.entries) == SubjectType.Propagation
    val roots = store.forSubject(space, "measurements", subject).filter { row ->
        row.onCutting() && row.data.webField("kind").string?.let { DotNetEnum.parse(it, MeasureKind.entries) } == MeasureKind.RootLength
    }
    if (roots.isEmpty()) return null
    val entries = store.forSubject(space, "timeline", subject).filter { it.onCutting() }.mapTo(hashSetOf()) { it.key.id }
    val latest = roots.asSequence().filter { guid(it.data.webField("entryId").string) in entries }.mapNotNull { row ->
        val whenMeasured = row.data.webField("measuredAt")
        val at = if (whenMeasured == null) Instant.DISTANT_PAST else timestamp(whenMeasured.string, zone) ?: return@mapNotNull null
        val cm = try { storedDecimal(row.data.webField("value")) } catch (_: IllegalArgumentException) { null }
        cm?.let { at to it }
    }.maxByOrNull { it.first }?.second ?: return null
    val inches = SettingsReader(store.latestSettings(person, zone)?.data).units.inches
    return CuttingPasteRoots(growthNumber(latest, length = true, inches, danish), inches)
}
