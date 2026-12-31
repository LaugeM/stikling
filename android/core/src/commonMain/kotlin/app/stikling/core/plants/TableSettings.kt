package app.stikling.core.plants

import app.stikling.core.model.DotNetText
import app.stikling.core.sync.guid

/** The columns of the plant table, in the order they show and are offered. Stored by name, as the web writes them. */
enum class PlantColumn {
    Name, Cultivar, Watered, Fed, Genus, Species, EverydayName, Room, Got, Origin, Raised, Source, Price,
    Medium, LikesLight, LikesWater, LikesHumidity, Season, Repotted, Moisture, Status, Tags, Added, Number, Generation
}

/**
 * The table view of the plant list as it is stored on the device: the columns in table order, each
 * the name of a built-in column or "field:" and the id of one of the person's own, and the sort as
 * the column then " desc" when reversed. The rules mirror PlantTable in Core.
 */
data class TableSettings(
    val columns: List<String> = listOf("Name", "Cultivar", "Watered", "Fed"),
    val sort: String = "Name"
) {
    /** Moves a column from one place to another. Name, at the start, stays there and nothing goes above it. */
    fun move(from: Int, to: Int): TableSettings {
        if (from < 1 || from >= columns.size) return this
        val list = columns.toMutableList()
        val column = list.removeAt(from)
        list.add(to.coerceIn(1, columns.size - 1), column)
        return withColumns(list)
    }

    /** Turns a column on, at the end, or off. Name can't be turned off. */
    fun toggle(column: String): TableSettings {
        if (column == "Name") return this
        return withColumns(if (column in columns) columns.filter { it != column } else columns + column)
    }

    /** What tapping a heading does: turn the order round when it is the sorted one, otherwise sort by it. */
    fun tap(column: String): TableSettings {
        val (current, descending) = sortRead(sort)
        return copy(sort = writeSort(column, if (current == column) !descending else startsDescending(column)))
    }

    // A hidden column can't show it's the sort, so the table goes back to Name A to Z.
    private fun withColumns(list: List<String>): TableSettings =
        if (sortRead(sort).first in list) copy(columns = list) else copy(columns = list, sort = "Name")

    companion object {
        private const val fieldPrefix = "field:"
        private val byName = PlantColumn.entries.associateBy { it.name }
        private val defaults = listOf("Name", "Cultivar", "Watered", "Fed")

        /**
         * The stored columns and sort read back, as PlantTable.Parse and ParseSort read them. Unknown
         * columns and fields not in [fieldIds] (removed, or not yet synced) are dropped, a sort that
         * doesn't read gives Name A to Z, nothing known gives the defaults, and Name is always first.
         * [fieldIds] are the ids of the person's own fields that are not deleted.
         */
        fun parse(columns: String?, sort: String?, fieldIds: Set<String>): TableSettings {
            val found = mutableListOf<String>()
            for (part in (columns ?: "").split(',').map(DotNetText::trim).filter { it.isNotEmpty() }) {
                val column = readColumn(part, fieldIds) ?: continue
                if (column !in found) found.add(column)
            }
            val list = if (found.isEmpty()) defaults else listOf("Name") + found.filter { it != "Name" }.distinct()
            val (sortColumn, descending) = readSort(sort, fieldIds)
            return TableSettings(list, if (sortColumn in list) writeSort(sortColumn, descending) else "Name")
        }

        // A column as it is stored: the name of a built-in one, or "field:" and the id of one of the person's own.
        private fun readColumn(part: String, fieldIds: Set<String>): String? {
            byName[part]?.let { return it.name }
            if (!part.startsWith(fieldPrefix)) return null
            val id = guid(part.substring(fieldPrefix.length)) ?: return null
            return if (id in fieldIds) fieldPrefix + id else null
        }

        // The sort as the column then " desc" when reversed; anything unread gives Name A to Z.
        private fun readSort(stored: String?, fieldIds: Set<String>): Pair<String, Boolean> {
            val parts = (stored ?: "").split(' ').filter { it.isNotEmpty() }
            if (parts.size in 1..2 && (parts.size == 1 || parts[1] == "desc")) {
                val column = readColumn(parts[0], fieldIds)
                if (column != null) return column to (parts.size == 2)
            }
            return "Name" to false
        }
    }
}

// The sort text split back into its column and direction. A [TableSettings] always holds it as written here.
private fun sortRead(sort: String): Pair<String, Boolean> {
    val parts = sort.split(' ').filter { it.isNotEmpty() }
    return (parts.firstOrNull() ?: "Name") to (parts.size == 2 && parts[1] == "desc")
}

private fun writeSort(column: String, descending: Boolean): String = if (descending) "$column desc" else column

/** Dates, where newest first is what people look for, start with the newest. Own fields start ascending. */
private fun startsDescending(column: String): Boolean = when (column) {
    "Watered", "Fed", "Repotted", "Got", "Added" -> true
    else -> false
}
