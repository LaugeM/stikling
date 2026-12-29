package app.stikling.core.measurements

import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.care.enumCode
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.displayNameOrder
import app.stikling.core.plantform.formEpoch
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.mentioning
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

/** A date, an exact number in the stored unit and the history entry opened by the point. */
data class GrowthPoint(val day: LocalDate, val value: String, val entryId: String)

data class GrowthSeries(
    val kind: MeasureKind?, val ownKindId: String?, val ownName: String?,
    val isLength: Boolean, val points: List<GrowthPoint>,
) {
    val latest: GrowthPoint get() = points.last()
}

enum class GrowthEventKind { Repotted, Moved, Fed, Treated }
data class GrowthEvent(val day: LocalDate, val kind: GrowthEventKind, val entryId: String?)

/** The start day is only set for a propagation. No choice or action on the chart changes a record. */
data class GrowthCurvePage(
    val startDay: LocalDate?, val series: List<GrowthSeries>, val events: List<GrowthEvent>,
    val inches: Boolean, val danish: Boolean, val dateStyle: DateStyle,
    /** Null for a stand-alone chart. A profile only links rows actually present in its diary. */
    val diaryEntries: Set<String>? = null,
)

private val firstDate = LocalDate(1, 1, 1)

private fun RawRecord.alive() = (data.webField("deletedAt") ?: JsonNull) == JsonNull

private fun JsonObject.stamp(name: String, zone: TimeZone): Instant =
    if (webField(name) == null) formEpoch else requireNotNull(timestamp(text(name), zone)) { "Invalid $name." }

private fun JsonObject.day(name: String): LocalDate =
    if (webField(name) == null) firstDate else LocalDate.parse(requireNotNull(text(name))).also { require(it.year in 1..9999) }

private data class Entry(
    val id: String, val subject: String?, val plant: Boolean, val kind: Int, val related: Int?, val text: String?,
    val pest: String?, val at: Instant, val created: Instant,
)

private fun entries(rows: List<RawRecord>, subjects: Set<String>, zone: TimeZone): List<Entry> =
    rows.filter { it.alive() && it.data.idAt("subjectId") in subjects }.map { row ->
        val d = row.data
        Entry(requireNotNull(d.idAt("id")), d.idAt("subjectId"), (d.enumCode<SubjectType>("subjectType", false) ?: 0) == SubjectType.Plant.ordinal,
            d.enumCode<TimelineKind>("kind", false) ?: 0, d.enumCode<SubjectType>("relatedType"), d.text("text"),
            d.idAt("pestTreatmentId"), d.stamp("occurredAt", zone), d.stamp("createdAt", zone))
    }.sortedWith(compareByDescending<Entry> { it.at }.thenByDescending { it.created })

private fun Entry.hasLine(match: (String) -> Boolean) = text.orEmpty().split('\n').any { match(DotNetText.trim(it)) }

private data class CurveKind(val builtIn: MeasureKind?, val own: String?)
private data class Reading(
    val group: CurveKind, val entry: String, val copyName: String?, val copyLength: Boolean,
    val value: String, val updated: Instant, val at: Instant, val created: Instant, val earlier: Boolean,
)

private fun curves(
    primary: String, earlier: String?, until: LocalDate?, history: List<Entry>, stored: List<RawRecord>,
    types: List<RawRecord>, zone: TimeZone, danish: Boolean,
): List<GrowthSeries> {
    val parents = history.associate { it.id to it.subject }
    val readings = stored.mapNotNull { row ->
        if (!row.alive()) return@mapNotNull null
        val d = row.data
        val subject = d.idAt("subjectId") ?: return@mapNotNull null
        val prior = subject != primary
        if (prior && (subject != earlier || until == null)) return@mapNotNull null
        val entry = d.idAt("entryId") ?: return@mapNotNull null
        if (parents[entry] != subject) return@mapNotNull null
        // The tolerant converter only reads JSON strings containing a known name or number.
        val kind = d.webField("kind").string?.let { DotNetEnum.parse(it, MeasureKind.entries) }
        val own = if (kind == null) d.idAt("ownKindId") else null
        if (kind == null && own == null) return@mapNotNull null
        val at = d.stamp("measuredAt", zone)
        if (prior && at.toLocalDateTime(zone).date > requireNotNull(until)) return@mapNotNull null
        val value = d.webField("value")
        Reading(CurveKind(kind, own), entry, d.text("ownKindName"), d.bool("ownKindIsLength") ?: false,
            if (value == null) "0" else requireNotNull(storedDecimal(value)), d.stamp("updatedAt", zone), at,
            d.stamp("createdAt", zone), prior)
    }
    // Removed kinds too, so their curves go by the last name they had
    val kinds = types.associateBy { it.key.id }
    val winners = readings.sortedBy { it.earlier }.groupBy { it.entry to it.group }.values.map { group ->
        group.maxBy { it.updated } // A tied update keeps the first in repository order.
    }
    val names = displayNameOrder(danish)
    return winners.groupBy { it.group }.mapNotNull { (k, rows) ->
        if (rows.size < 3) return@mapNotNull null
        val latestSnapshot = rows.maxBy { it.at }
        val stored = kinds[k.own]
        val points = rows.sortedWith(compareBy<Reading> { it.at }.thenBy { it.created }).map {
            GrowthPoint(it.at.toLocalDateTime(zone).date, it.value, it.entry)
        }
        val name = if (k.own == null) null else
            stored?.data?.text("name")?.takeIf { it.isNotBlank() } ?: latestSnapshot.copyName.orEmpty()
        val length = k.builtIn?.let { it != MeasureKind.Leaves }
            // A removed kind's measurements keep the unit they were taken in
            ?: if (stored?.alive() == true) stored.data.bool("isLength") ?: false else latestSnapshot.copyLength
        GrowthSeries(k.builtIn, k.own, name, length, points)
    }.sortedWith { a,b ->
        (a.kind?.ordinal ?: Int.MAX_VALUE).compareTo(b.kind?.ordinal ?: Int.MAX_VALUE).takeIf { it != 0 }
            ?: names.compare(a.ownName.orEmpty(), b.ownName.orEmpty())
    }
}

private fun markers(subject: String, history: List<Entry>, care: List<RawRecord>, pests: List<RawRecord>, zone: TimeZone, diaryEntries: Set<String>?): List<GrowthEvent> {
    val plantHistory = history.filter { it.plant && it.subject == subject }
    val change = plantHistory.filter { it.kind == TimelineKind.Change.ordinal }
    val repots = change.filter { it.hasLine { line -> line.startsWith("Repotted") } }
        .groupBy { it.at.toLocalDateTime(zone).date }
    val treatments = plantHistory.filter { it.pest != null }.groupBy { it.pest }
    return buildList {
        for (r in care.filter { it.alive() && it.data.idAt("plantId") == subject }) {
            val d = r.data
            when (d.enumCode<CareKind>("kind", false) ?: 0) {
                CareKind.Repotted.ordinal -> {
                    val day = d.day("occurredOn")
                    val line = repots[day]?.firstOrNull()?.id
                    val displayed = if (diaryEntries == null || line != null && line in diaryEntries) line
                        else r.key.id.takeIf { it in diaryEntries }
                    add(GrowthEvent(day, GrowthEventKind.Repotted, displayed))
                }
                CareKind.Fertilised.ordinal -> add(GrowthEvent(d.day("occurredOn"), GrowthEventKind.Fed, null))
            }
        }
        for (e in change) if (e.hasLine { it.startsWith("Moved to ") || it.startsWith("Moved from ") })
            add(GrowthEvent(e.at.toLocalDateTime(zone).date, GrowthEventKind.Moved, e.id))
        for (r in pests.filter { it.alive() && it.data.idAt("plantId") == subject }) {
            if ((r.data.enumCode<PestTreatmentKind>("kind", false) ?: 0) == PestTreatmentKind.Treated.ordinal)
                add(GrowthEvent(r.data.day("occurredOn"), GrowthEventKind.Treated, treatments[r.key.id]?.first()?.id))
        }
    }.sortedWith(compareBy<GrowthEvent> { it.day }.thenBy { it.kind })
}

/** Reads the same local collection as the open profile and the unit and date preferences of the active person. */
class GrowthCurveLoader(private val store: RecordStore, private val space: RecordSpace, private val person: RecordSpace, private val zone: TimeZone) {
    /** Null when the requested profile is missing or deleted. An existing profile can have zero curves. */
    suspend fun load(id: String, subject: SubjectType, danish: Boolean, diaryEntries: Set<String>? = null): GrowthCurvePage? {
        require(subject == SubjectType.Plant || subject == SubjectType.Propagation)
        val current = requireNotNull(guid(id))
        val plant = subject == SubjectType.Plant
        val row = store.find(RecordKey(space, if (plant) "plants" else "propagations", current))?.takeIf { it.alive() } ?: return null
        val earlier = if (!plant) null else row.data.idAt("fromPropagationId")?.takeUnless { it == EMPTY }?.let {
            store.find(RecordKey(space, "propagations", it))?.takeIf { record -> record.alive() }?.key?.id
        }
        val subjects = setOfNotNull(current, earlier)
        // Keep repository order for tied timestamps across a plant and its propagation.
        suspend fun rows(kind: String): List<RawRecord> = when {
            subjects.size == 1 -> store.forSubject(space, kind, current)
            store is SelectiveStore -> subjects.flatMap { store.forSubject(space, kind, it) }.sortedBy { it.key.id }
            else -> store.list(space, kind)
        }
        val history = entries(rows("timeline"), subjects, zone)
        val until = earlier?.let {
            val creation = history.lastOrNull { it.subject == current && it.kind == TimelineKind.Created.ordinal &&
                it.related == SubjectType.Propagation.ordinal }
            (creation?.at ?: row.data.stamp("createdAt", zone)).toLocalDateTime(zone).date
        }
        val prefs = SettingsReader(store.latestSettings(person, zone)?.data)
        return GrowthCurvePage(
            if (plant) null else row.data.day("startedOn"),
            curves(current, earlier, until, history, rows("measurements"), store.list(space, "ownMeasureKinds"), zone, danish),
            if (plant) markers(current, history, store.mentioning(space, "careLogs", current),
                store.mentioning(space, "pestTreatments", current), zone, diaryEntries) else emptyList(),
            prefs.units.inches, danish, prefs.choice("dates", DateStyle.entries) ?: DateStyle.DayFirst, diaryEntries,
        )
    }
}
