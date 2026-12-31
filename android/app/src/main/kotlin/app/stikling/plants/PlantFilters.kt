package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.FormSheet
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.stikling.core.fields.FieldKind
import app.stikling.core.model.LightLevel
import app.stikling.core.names.ViewLikes
import app.stikling.core.names.ViewPick
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plants.PlantList
import app.stikling.core.plants.PlantQuery
import app.stikling.core.today.GoodMonthKind
import app.stikling.plantform.PlantFormText

internal val InitialGoodMonth = staticCompositionLocalOf<GoodMonthKind?> { null }

@Composable
internal fun listWords(): PlantFormText {
    val resources = LocalContext.current.resources
    val language = stringResource(R.string.today_language)
    return remember(resources, language) { PlantFormText(resources, language == "da", PlantFormUnits()) }
}

@Composable
internal fun MoreFilters(list: PlantList, q: PlantQuery, month: Int, expanded: Boolean, change: (PlantQuery) -> Unit) {
    val words = listWords()
    if (expanded && list.tags.isNotEmpty() || q.tags.isNotEmpty()) {
        val choices = remember(list, q.tags) { list.tagChoices(q.tags) }
        FilterChoices(stringResource(R.string.list_tags), choices, q.tags.filterNotNull(), { it }, multiple = true) { tag ->
            change(q.copy(tags = if (tag in q.tags) q.tags - tag else q.tags + tag))
        }
    }
    if (expanded && list.underLight.isNotEmpty() || q.underGrowLight)
        Choice(q.underGrowLight, { change(q.copy(underGrowLight = !q.underGrowLight)) }, stringResource(R.string.list_lit))
    if (expanded && list.rows.any { it.light != null } || q.lightAt != null)
        FilterChoices(stringResource(R.string.plant_form_light_stands), LightLevel.entries, listOfNotNull(q.lightAt),
            { words.choice("light", it.name) }) { change(q.copy(lightAt = it.takeUnless { it == q.lightAt })) }
    val months = remember(list, month) { GoodMonthKind.entries.filter { kind -> list.rows.any { it.active && it.suits(kind, month) } } }
    if (expanded && months.isNotEmpty() || q.goodFor != null)
        FilterChoices(stringResource(R.string.list_month), (months + listOfNotNull(q.goodFor)).distinct(),
            listOfNotNull(q.goodFor), { words.months(it) }) { change(q.copy(goodFor = it.takeUnless { it == q.goodFor })) }
    val spots = list.places.find(q.room)?.id?.let(list.places::spotsIn).orEmpty()
    val pickedSpot = list.places.find(q.spot)?.id ?: q.spot
    if (expanded && spots.isNotEmpty() || q.spot != null)
        FilterChoices(stringResource(R.string.list_spot), (spots.map { it.id } + listOfNotNull(pickedSpot)).distinct(), listOfNotNull(pickedSpot),
            { list.places.nameOf(it).orEmpty() }) { change(q.copy(spot = it.takeUnless { it == pickedSpot })) }
    val noGenus = stringResource(R.string.collection_no_genus)
    if (expanded || q.genus != null || q.noGenus)
        FilterChoices(stringResource(R.string.plant_form_genus), (listOf("") + list.genera + listOfNotNull(q.genus)).distinct(),
            if (q.noGenus) listOf("") else listOfNotNull(q.genus), { it.ifEmpty { noGenus } }) {
            change(q.copy(genus = it.takeUnless { it.isEmpty() || it == q.genus }, noGenus = it.isEmpty() && !q.noGenus))
        }
    if (expanded && list.rows.any { row -> ViewLikes.entries.any(row::likes) } || q.likes != null) {
        val labels = listOf(R.string.list_humidity, R.string.list_moist, R.string.list_dry,
            R.string.list_winter, R.string.list_summer, R.string.list_darker)
        FilterChoices(stringResource(R.string.list_likes), ViewLikes.entries, listOfNotNull(q.likes),
            { words.text(labels[it.ordinal]) }) { change(q.copy(likes = it.takeUnless { it == q.likes })) }
    }
    val unset = stringResource(R.string.plant_form_not_set)
    val picks = remember(list) {
        buildList {
            add(ViewPick(null, null))
            list.rows.mapNotNull { it.raised }.distinct().forEach { add(ViewPick(null, it)) }
            for (field in list.fields.filter { it.kind == FieldKind.Choice }) {
                add(ViewPick(field.id, null))
                (field.choices + list.rows.flatMap { it.fields[field.id]?.lines().orEmpty() })
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { add(ViewPick(field.id, it)) }
            }
        }
    }
    if (expanded && picks.size > 1 || q.picks.isNotEmpty()) FilterChoices(stringResource(R.string.list_fields),
        (picks + q.picks).distinct(), q.picks, { pick ->
            val field = list.fields.find { it.id == pick.fieldId }
            val value = pick.value?.let { if (field == null) words.choice("raisedAs", it) else it } ?: unset
            words.text(R.string.list_value, field?.name ?: words.text(R.string.list_raised), value)
        }, multiple = true) { pick ->
        change(q.copy(picks = q.picks.filterNot { it.fieldId == pick.fieldId } + listOfNotNull(pick.takeUnless { it in q.picks })))
    }
}

@Composable
internal fun <T> FilterChoices(title: String, choices: List<T>, selected: List<T>, label: (T) -> String,
                             multiple: Boolean = false, change: (T) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Choice(selected.isNotEmpty(), { open = true }, if (selected.isEmpty()) title else
        stringResource(R.string.list_value, title, selected.joinToString(", ", transform = label)))
    if (open) ListSheet(title, { open = false }) {
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(choices) { option ->
                val checked = option in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                    change(option)
                    if (!multiple) open = false
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, null)
                    Text(label(option), Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

@Composable
internal fun ListSheet(title: String, close: () -> Unit, busy: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    FormSheet(close, saving = busy) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            content()
            TextButton(close, enabled = !busy) { Text(stringResource(R.string.label_selection_done)) }
        }
    }
}
