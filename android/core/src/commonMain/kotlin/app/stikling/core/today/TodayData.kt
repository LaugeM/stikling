package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Instant
import kotlinx.datetime.*

data class TodayData(
    val plants: List<Plant> = emptyList(),
    val propagations: List<Propagation> = emptyList(),
    val settings: UserSettings = UserSettings(),
    val putOffs: PutOffs = PutOffs(),
    val latest: Map<String, TimelineEntry> = emptyMap(),
    val propagationCareLogs: List<PropagationCareLog> = emptyList(),
    val problems: List<Problem> = emptyList(),
    val problemUpdates: List<ProblemUpdate> = emptyList(),
    val places: Places = Places(),
    val careIntervals: List<CareInterval> = emptyList(),
    val careLogs: List<CareLog> = emptyList(),
    val ownCareKinds: List<OwnCareKind> = emptyList(),
    val feeds: List<Feed> = emptyList(),
    val newestPhotos: Map<String, Photo> = emptyMap(),
    val stretches: List<AwayStretch> = emptyList(),
    val lastActivity: Map<String, Instant> = emptyMap(),
    val comingBack: List<TimelineEntry> = emptyList(),
    val plantChanges: List<TimelineEntry> = emptyList(),
    val lights: List<GrowLight> = emptyList(),
    val potsById: Map<String, Pot> = emptyMap(),
    val pestCases: List<PestCase> = emptyList(),
    val pestTreatments: List<PestTreatment> = emptyList(),
    val orders: List<OrderView> = emptyList(),
    val stocktakeEntries: List<StocktakeEntry> = emptyList(),
    val backTimelines: Map<LocalDate, List<TimelineEntry>> = emptyMap(),
    val floweringMarks: List<FloweringMark> = emptyList(),
    val pollen: List<Pollen> = emptyList(),
    val crosses: List<Cross> = emptyList(),
    val promises: List<Promise> = emptyList(),
    val sitterSheet: SitterSheet = SitterSheet(),
    /** How many live records were left out because this version can't decode them. */
    val unreadable: Int = 0,
    /** Already decoded for newestPhotos; the Today tab also uses the older ones. */
    val photos: List<Photo> = emptyList(),
    /** The whole history, for the Lately list at the end of Today. */
    val entries: List<TimelineEntry> = emptyList(),
    /** Photos that only show what a plant or propagation looks like, not one of its own. */
    val referencePhotoIds: Set<String> = emptySet(),
) {
    val index by lazy { TodayIndex(careLogs, plantChanges) }
    val propagationCareDays by lazy {
        propagationCareLogs.filterNot { it.isDeleted }.groupBy { it.propagationId }
            .mapValues { (_, logs) -> logs.maxOf { it.occurredOn } }
    }
    internal val activePlants by lazy { plants.filter { !it.isDeleted && it.inCollection } }
    internal val activeCuttings by lazy { propagations.filter { !it.isDeleted && it.isActive } }
    internal val subjects by lazy { activePlants + activeCuttings }
    private val lit by lazy { lights.filterNot { it.isDeleted }.mapNotNull { places.find(it.placeId)?.id }.toSet() }

    internal fun isLit(plant: Plant): Boolean =
        places.find(plant.placeId)?.let { it.id in lit || places.roomOf(it.id)?.id in lit } == true
}

class TodayIndex(logs: List<CareLog>, changes: List<TimelineEntry>) {
    val careLogsByPlant = logs.groupBy { it.plantId }
    val plantChangesBySubject = changes.groupBy { it.subjectId }
}

internal fun Instant.day(zone: TimeZone) = maxOf(MIN_DAY, toLocalDateTime(zone).date)

internal fun Subject.displayName(language: String, list: Boolean = false): String {
    nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val g = genus?.trim()?.lowercase()?.replaceFirstChar { it.uppercaseChar() }?.ifEmpty { null }
    val s = species?.trim()?.lowercase()?.takeUnless {
        it.isEmpty() || nameQualifier == NameQualifier.Sp || nameQualifier == NameQualifier.Unknown
    }
    val qualifier = when {
        nameQualifier == NameQualifier.Cf && s != null -> "cf."
        nameQualifier == NameQualifier.Aff && s != null -> "aff."
        nameQualifier == NameQualifier.Sp && g != null -> "sp."
        else -> null
    }
    val variety = cultivar?.trim()?.trim('\'', '"')?.takeIf { it.isNotEmpty() }?.let { "'$it'" }
    val botanical = listOfNotNull(g, qualifier, s, variety, nameNote?.trim()?.ifEmpty { null }).joinToString(" ")
    if (this is Propagation && list) {
        return if (botanical.isEmpty()) TodayStrings.format(language, "ListUnnamed$type")
        else TodayStrings.format(language, "ListOf$type", botanical)
    }
    if (botanical.isNotEmpty()) return botanical
    val key = when {
        this is Plant -> if (nameQualifier == NameQualifier.Unknown) "Plants.NameUnknown" else "NameNone"
        nameQualifier == NameQualifier.Unknown -> "Propagations.NameUnknown"
        else -> "UnnamedPropagation"
    }
    return TodayStrings.format(language, key)
}

internal fun Subject.sortName(language: String) = displayName(language).sortName(language)
internal fun String.sortName(language: String) = NameOrder(this, isDanish(language))

/** Same comparison for plant names, room names and care labels. */
internal class NameOrder(private val text: String, private val danish: Boolean) : Comparable<NameOrder> {
    override fun compareTo(other: NameOrder) = compareNames(text, other.text, danish)
}

internal fun compareNames(a: String, b: String, da: Boolean) = displayNameOrder(da).compare(a, b)
