package app.stikling.core.plants

import app.stikling.core.model.DotNetText
import app.stikling.core.model.decomposed
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.webField
import app.stikling.core.today.displayName
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A section is a run in the actual filtered order; don't regroup or reorder favourites and gone plants. */
sealed interface PlantListLine {
    val key: String
    data class Heading(val name: String?, val count: Int, val firstId: String) : PlantListLine {
        override val key get() = "group:$firstId"
    }
    data class Entry(val row: PlantRow) : PlantListLine {
        override val key get() = row.plant.id
    }
}

data class PlantListSections(val lines: List<PlantListLine>, val letterTargets: Map<Char, Int>, val showLetters: Boolean) {
    companion object { const val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#" }
}

/** PlantGroups.LetterOf: first UTF-16 character, NFD, invariant uppercase. Æ and Ø don't decompose. */
internal fun plantListLetter(name: String?): Char? {
    val c = name?.let(DotNetText::trimStart)?.firstOrNull() ?: return null
    if (c == '\u0000') return null
    if (c.isSurrogate() || c == '\uFFFE') return '#'
    val first = decomposed(c.toString()).first()
    // char.ToUpperInvariant leaves the dotless i unchanged, unlike Kotlin's uppercaseChar.
    if (first == '\u0131') return '#'
    return first.uppercaseChar().takeIf { it in 'A'..'Z' } ?: '#'
}

fun plantListSections(rows: List<PlantRow>, sort: PlantSort, layout: PlantLayout, language: String): PlantListSections {
    val grouped = layout != PlantLayout.Table && (sort == PlantSort.Genus || sort == PlantSort.Room)
    val jump = layout != PlantLayout.Table && rows.size >= 30 && (sort == PlantSort.Name || sort == PlantSort.Genus)
    val targets = mutableMapOf<Char, Int>()
    val lines = mutableListOf<PlantListLine>()
    if (!grouped) {
        rows.forEach { lines.add(PlantListLine.Entry(it)) }
        if (jump) {
            // Prefer a plant outside the favourites block; a letter with only favourites still works.
            for (favourite in listOf(false, true)) rows.forEachIndexed { index, row ->
                if (row.favourite == favourite) plantListLetter(row.plant.displayName(language))?.let {
                    targets.getOrPut(it) { index }
                }
            }
        }
    } else {
        val comparer = displayNameOrder(language)
        fun name(row: PlantRow) = if (sort == PlantSort.Room) row.room?.name
            else row.plant.genus?.let(DotNetText::trim)?.ifEmpty { null }
        var start = 0
        while (start < rows.size) {
            val label = name(rows[start])
            var end = start
            var count = 0
            while (end < rows.size) {
                val next = name(rows[end])
                if (label != next && (label == null || next == null || comparer.compare(label, next) != 0)) break
                // Plants.HowMany includes several plants in one pot; a missing count means one.
                count += (rows[end].data.webField("count") as? JsonPrimitive)?.intOrNull ?: 1
                end++
            }
            if (jump) plantListLetter(label)?.let { targets.getOrPut(it) { lines.size } }
            lines += PlantListLine.Heading(label, count, rows[start].plant.id)
            for (i in start until end) lines += PlantListLine.Entry(rows[i])
            start = end
        }
    }
    return PlantListSections(lines, targets, jump)
}
