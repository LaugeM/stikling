package app.stikling.crosses

import app.stikling.core.crosses.BreedingPages
import app.stikling.core.sync.guid

/** Display-only handoff. The host still owns its stack: paths, callbacks and Back are not changed. */
internal class BreedingOrigin {
    data class Source(val path: String, val title: String)
    var pending: Source? = null
        private set

    fun note(path: String, title: String) {
        val page = path.removePrefix("/").substringBefore('?').substringBefore('#')
        pending = if (page.substringBefore('/') in setOf("crosses", "seedlots", "pollen")) Source(page, title) else null
    }

    fun takeTitle(path: String, source: Source?) = source?.takeIf { it.path == path }?.title.orEmpty()

    fun settled(source: Source?) {
        if (pending === source) pending = null
    }
}

internal fun breedingLocalPath(name: String, id: String?): String = when (name) {
    "crosses" -> "crosses"
    "cross" -> "crosses/$id"
    "pair" -> "crosses/$id/pair"
    "compare" -> "crosses/$id/compare"
    "crossEdit" -> if (id == null) "crosses/new" else "crosses/$id/edit"
    "lots" -> "seedlots"
    "lot" -> "seedlots/$id"
    "lotEdit" -> if (id == null) "seedlots/new" else "seedlots/$id/edit"
    "pollen" -> "pollen"
    else -> if (id == null) "pollen/new" else "pollen/$id/edit"
}

/** In addition to internal tab navigation, new forms can open directly from a plant's page. */
internal fun breedingPreferredParent(
    knownParent: String?, name: String, id: String?, pod: String?, donor: String?,
    pages: BreedingPages?, plantLabel: String,
): String? {
    if (knownParent != null) return knownParent
    if (id != null) return null
    val candidates = when (name) {
        "crossEdit" -> listOfNotNull(pod, donor)
        "pollenEdit" -> listOfNotNull(pod) // PollenEdit(plant) passes the plant as pod
        else -> emptyList()
    }
    if (candidates.isEmpty()) return null
    return candidates.firstNotNullOfOrNull { plantId ->
        val normalized = guid(plantId)
        pages?.let { loaded ->
            loaded.plantOptions.firstOrNull { it.key.id == normalized }?.let(loaded::plantName)
        }
    } ?: plantLabel
}
