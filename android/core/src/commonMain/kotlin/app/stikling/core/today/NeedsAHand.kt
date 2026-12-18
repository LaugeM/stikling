package app.stikling.core.today

import app.stikling.core.model.DotNetText
import app.stikling.core.model.Plant

/**
 * The marks on a plant that tell a helper it needs a hand, like "High up", "Hanging" or "Heavy". Two marks are
 * the same when they only differ in case or spacing.
 */
object NeedsAHand {
    /** The marks tidied, without blanks or repeats. The first spelling of a repeat is kept. */
    fun normalize(marks: List<String?>): List<String> {
        val seen = HashSet<String>()
        return marks.mapNotNull(::clean).filter { seen.add(DotNetText.ignoreCaseKey(it)) }
    }

    /**
     * The plant's marks as one line in lower case, "high up, heavy", or null when it has none. English and Danish
     * lower-case the same way, so the language does not change the line.
     */
    @Suppress("UNUSED_PARAMETER")
    fun line(plant: Plant, language: String): String? =
        normalize(plant.needsAHand).takeIf { it.isNotEmpty() }?.joinToString(", ") { DotNetText.lower(it) }

    // PlantTags.Clean: words split on spaces only, each trimmed of whitespace
    private fun clean(mark: String?): String? =
        if (mark == null || mark.all(DotNetText::isWhiteSpace)) null
        else mark.split(' ').map(DotNetText::trim).filter { it.isNotEmpty() }.joinToString(" ")
}
