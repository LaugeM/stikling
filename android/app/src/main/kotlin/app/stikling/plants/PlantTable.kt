package app.stikling.plants

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.growing.floweringBadgeLabel
import app.stikling.core.fields.FieldKind
import app.stikling.core.model.PlantStatus
import app.stikling.core.plants.*
import app.stikling.plantform.PlantFormText
import kotlinx.datetime.LocalDate

internal class TableCells(
    val order: PlantOrder, private val words: PlantFormText, private val diary: DiaryText,
    private val today: LocalDate, private val list: PlantList, val settings: TableSettings,
) {
    private val fields = list.fields.associateBy { "field:" + it.id }
    val headers = linkedMapOf(
        "Name" to words.text(R.string.list_col_name),
        "Cultivar" to words.text(R.string.list_col_cultivar),
        "Watered" to words.text(R.string.list_col_watered),
        "Fed" to words.text(R.string.list_col_fed),
        "Genus" to words.text(R.string.list_col_genus),
        "Species" to words.text(R.string.list_col_species),
        "EverydayName" to words.text(R.string.list_col_everydayname),
        "Room" to words.text(R.string.list_col_room),
        "Got" to words.text(R.string.list_col_got),
        "Origin" to words.text(R.string.list_col_origin),
        "Raised" to words.text(R.string.list_col_raised),
        "Source" to words.text(R.string.list_col_source),
        "Price" to words.text(R.string.list_col_price),
        "Medium" to words.text(R.string.list_col_medium),
        "LikesLight" to words.text(R.string.list_col_likeslight),
        "LikesWater" to words.text(R.string.list_col_likeswater),
        "LikesHumidity" to words.text(R.string.list_col_likeshumidity),
        "Season" to words.text(R.string.list_col_season),
        "Repotted" to words.text(R.string.list_col_repotted),
        "Moisture" to words.text(R.string.list_col_moisture),
        "Status" to words.text(R.string.list_col_status),
        "Tags" to words.text(R.string.list_col_tags),
        "Added" to words.text(R.string.list_col_added),
        "Number" to words.text(R.string.list_col_number),
        "Generation" to words.text(R.string.list_col_generation),
    ) + fields.mapValues { it.value.name }

    /** The badge is displayed with Status, not part of the stored value or the sorting key. */
    fun displayed(row: PlantRow, column: String): String {
        val value = show(row, column)
        val badge = if (column == "Status") list.floweringBadge(row) else null
        return if (badge == null) value else value + " · " + words.text(floweringBadgeLabel(badge))
    }

    fun show(row: PlantRow, column: String): String {
        val raw = order.value(row, column, "Cultivar" in settings.columns) ?: return ""
        return when (column) {
            "Watered", "Fed", "Repotted" -> diary.ago(LocalDate.parse(raw), today)
            "Moisture" -> order.measuredOn(row)?.let { "$raw (${diary.ago(it, today)})" } ?: raw
            "Got", "Added" -> diary.acquired(raw, today) ?: raw
            "Price" -> diary.number(raw)
            "Origin" -> words.origin(raw)
            "Medium" -> row.medium?.let { words.medium(it) }.orEmpty()
            "Raised" -> words.choice("raisedAs", raw)
            "LikesLight" -> words.choice("likesLight", raw)
            "LikesWater" -> words.choice("likesWater", raw)
            "LikesHumidity" -> words.choice("likesHumidity", raw)
            "Season" -> words.choice("growingSeason", raw)
            "Status" -> words.text(if (row.status == PlantStatus.Active && row.active) R.string.plants_status_active else statusLabel(row.status))
            else -> when (fields[column]?.kind) {
                FieldKind.Date -> diary.acquired(raw, today) ?: raw
                FieldKind.Number -> diary.number(raw)
                FieldKind.Choice -> raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
                else -> raw
            }
        }
    }
}

@Composable
internal fun TableLine(cells: TableCells, scroll: ScrollState, row: PlantRow? = null,
                       checked: Boolean? = null, sort: (String) -> Unit = {}) {
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    @Composable
    fun cell(column: String, width: Modifier) {
        val title = cells.headers.getValue(column)
        if (row == null) {
            val sorted = cells.settings.sort.substringBefore(' ') == column
            val descending = cells.settings.sort.endsWith(" desc")
            val spoken = if (sorted) stringResource(if (descending) R.string.list_descending else R.string.list_ascending, title) else title
            TextButton({ sort(column) }, width.semantics { heading(); contentDescription = spoken }) {
                Text(title + if (!sorted) "" else if (descending) " ↓" else " ↑")
            }
        } else {
            val value = cells.displayed(row, column)
            val spoken = stringResource(R.string.list_value, title, value.ifEmpty { stringResource(R.string.list_blank) })
            Text(value.ifEmpty { "—" }, width.padding(8.dp).clearAndSetSemantics { contentDescription = spoken })
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (checked != null) Box(Modifier.width(48.dp)) { if (row != null) Checkbox(checked, null) }
        cell("Name", Modifier.fillMaxWidth(0.42f))
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            for (column in cells.settings.columns.drop(1)) cell(column, Modifier.width(132.dp * scale))
        }
    }
}

@Composable
internal fun ColumnDialog(cells: TableCells, close: () -> Unit, update: (TableSettings) -> Unit) {
    val settings = cells.settings
    val choices = (settings.columns + cells.headers.keys).distinct().drop(1)
    ListSheet(stringResource(R.string.list_columns), close) {
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(choices, key = { it }) { column ->
                val index = settings.columns.indexOf(column)
                val title = cells.headers.getValue(column)
                FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.heightIn(min = 48.dp).toggleable(index >= 0, role = Role.Checkbox) {
                        update(settings.toggle(column))
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(index >= 0, null)
                        Text(title, Modifier.padding(horizontal = 8.dp))
                    }
                    if (index >= 1) {
                        val up = stringResource(R.string.list_up, title)
                        val down = stringResource(R.string.list_down, title)
                        TextButton({ update(settings.move(index, index - 1)) }, enabled = index > 1,
                            modifier = Modifier.semantics { contentDescription = up }) { Text("↑") }
                        TextButton({ update(settings.move(index, index + 1)) }, enabled = index < settings.columns.lastIndex,
                            modifier = Modifier.semantics { contentDescription = down }) { Text("↓") }
                    }
                }
            }
        }
    }
}
