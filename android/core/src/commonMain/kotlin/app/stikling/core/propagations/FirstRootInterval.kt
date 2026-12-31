package app.stikling.core.propagations

import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The Rooted stage of earlier batches and a source's first visible root are different milestones. */
sealed interface FirstRootInterval {
    data class Experience(val first: Int, val last: Int, val within: Int, val compared: Int) : FirstRootInterval

    data class Published(val sources: List<FirstRootSource>) : FirstRootInterval {
        val first = sources.minOf { it.earliest }
        val last = sources.maxOf { it.latest }
        val differ = sources.any { it.earliest != sources.first().earliest || it.latest != sources.first().latest }
    }
}

/** From the same bundled first-roots.json as the web; no collection data is sent anywhere. */
@Serializable
data class FirstRootSource(
    val genus: String, val species: String, val medium: GrowingMedium,
    val earliest: Int, val latest: Int, val source: String, val url: String,
)

fun readFirstRootSources(json: String): List<FirstRootSource> = Json.decodeFromString(json)

/** Called for one profile, but its comparison is with the entire current collection, never a filtered list. */
suspend fun PropagationList.firstRootInterval(
    id: String, readSources: suspend () -> List<FirstRootSource>,
): FirstRootInterval? {
    val row = batch(id) ?: return null
    val p = row.propagation
    if (!row.knownRootGroup || p.isDeleted || p.dormantSince != null || row.rooted != null ||
        row.stage !in setOf(PropagationStage.Started, PropagationStage.Rooting)) return null

    val days = all.asSequence().filter {
        it.id != id && it.knownRootGroup && !it.propagation.isDeleted && it.propagation.type == p.type && it.propagation.medium == p.medium
    }.mapNotNull { it.daysToRoot }.sorted().toList()
    if (days.size >= 3) {
        // RootingTiming.ForAsync discards a fifth at each end, but counts every tie on either boundary.
        val trim = days.size / 5
        val first = days[trim]
        val last = days[days.lastIndex - trim]
        return FirstRootInterval.Experience(first, last, days.count { it in first..last }, days.size)
    }

    if (row.stage != PropagationStage.Started || row.firstRoot != null || p.type != PropagationType.Cutting ||
        p.nameQualifier != null) return null
    val genus = p.genus?.let(DotNetText::trim)?.takeIf(String::isNotEmpty) ?: return null
    val species = p.species?.let(DotNetText::trim)?.takeIf(String::isNotEmpty) ?: return null
    val genusKey = DotNetText.ignoreCaseKey(genus)
    val speciesKey = DotNetText.ignoreCaseKey(species)
    val matching = readSources().filter { it.medium == p.medium &&
        DotNetText.ignoreCaseKey(it.genus) == genusKey && DotNetText.ignoreCaseKey(it.species) == speciesKey }
    return if (matching.isEmpty()) null else FirstRootInterval.Published(matching)
}
