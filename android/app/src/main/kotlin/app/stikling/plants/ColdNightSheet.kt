package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.R
import app.stikling.core.plants.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.today.SubjectNames
import kotlinx.serialization.json.*

@Composable
internal fun ColdNightSheet(list: PlantList, names: SubjectNames, units: PlantFormUnits, canEdit: Boolean,
                            close: () -> Unit, open: (String) -> Unit, move: (PlantSelection) -> Unit) {
    val language = stringResource(R.string.today_language)
    val symbol = if (units.fahrenheit) "°F" else "°C"
    fun number(celsius: Double) = units.boxed("lowestTemperature", JsonPrimitive(celsius))
    var typed by rememberSaveable(units) { mutableStateOf(number(5.0)) }
    var selected by rememberSaveable(stateSaver = jsonSaver<Map<String, String>>()) { mutableStateOf(emptyMap()) }
    var pickLost by rememberSaveable { mutableStateOf(false) }
    val night = (units.read("lowestTemperature", typed) as? JsonPrimitive)?.doubleOrNull
    val result = remember(list, night, language) { night?.let { list.coldNight(it, language) } }
    ListSheet(stringResource(R.string.list_cold), close) {
        OutlinedTextField(typed, { typed = it; selected = emptyMap(); pickLost = false }, singleLine = true,
            isError = night == null, label = { Text(stringResource(R.string.list_night, symbol)) })
        if (result != null) {
            val shown = result.groups.flatMap { it.rows }.mapTo(mutableSetOf()) { it.plant.id }
            val missing = selected.keys.any { it !in shown }
            LaunchedEffect(missing) {
                if (missing) { selected = emptyMap(); pickLost = true }
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (result.unknown > 0) item { Meta(stringResource(R.string.list_unknown_temp, result.unknown)) }
                if (result.groups.isEmpty()) item { Text(stringResource(R.string.list_safe)) }
                for (group in result.groups) {
                    item {
                        Text(group.room?.name ?: stringResource(if (group.outdoors) R.string.list_outside else R.string.list_no_room),
                            Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    items(group.rows, key = { it.plant.id }) { row ->
                        val id = row.plant.id
                        val label = stringResource(R.string.list_limit, names.plant(row.plant).text,
                            number(requireNotNull(row.plant.lowestTemperature)) + symbol)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (canEdit) Checkbox(id in selected, {
                                pickLost = false
                                selected = if (it) selected + (id to row.listVersion) else selected - id
                            }, Modifier.semantics { contentDescription = label })
                            TextButton({ open(id) }, Modifier.weight(1f)) { Text(label) }
                        }
                    }
                }
            }
            if (pickLost && canEdit) Announced { Text(stringResource(R.string.list_selection_lost)) }
            if (canEdit && !missing && selected.isNotEmpty()) Button({ move(PlantSelection(selected, move = true)) }) {
                Text(stringResource(R.string.list_coldmove, selected.size))
            }
        }
    }
}
