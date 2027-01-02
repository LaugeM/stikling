package app.stikling.propagations

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.pots.LibraryColour
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.PotsLibraryForm
import app.stikling.core.propagations.PotChoice
import app.stikling.core.propagations.PropagationSheetData
import app.stikling.plants.LocalPhoto
import app.stikling.pots.PotsText
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/** Keep even an incomplete decimal exactly as typed; nothing is added until the person presses Add. */
@Serializable
internal data class CuttingPotDraft(val id: String, val name: String = "", val top: String = "", val colour: LibraryColour? = null) {
    val hasInput get() = name.isNotEmpty() || top.isNotEmpty() || colour != null
}

@Composable
internal fun CuttingPotChoices(input: PotUpInput, data: PropagationSheetData, model: PropagationActionsViewModel) {
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val words = remember(resources, language, data.inches) { PotsText(resources, language.startsWith("da"), data.inches) }
    val draft = input.newPot
    if (draft == null) {
        LinkButton(stringResource(R.string.cutting_pot_new), !model.busy) { input.newPot = CuttingPotDraft(Uuid.random().toString()) }
    } else {
        val names = data.potNames(language)
        if (names.isNotEmpty()) {
            Text(stringResource(R.string.cutting_pot_existing), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEach { name -> Chip(draft.name == name, name, !model.busy) { input.newPot = draft.copy(name = name) } }
            }
        }
        Text(stringResource(R.string.cutting_pot_colour_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryColour.entries.forEach { colour ->
                Chip(draft.colour == colour, words.colourLabel(colour), !model.busy) {
                    input.newPot = draft.copy(colour = colour.takeUnless { it == draft.colour })
                }
            }
        }
        OutlinedTextField(draft.name, { input.newPot = draft.copy(name = it) }, Modifier.fillMaxWidth(), enabled = !model.busy,
            singleLine = true, label = { Text(stringResource(R.string.cutting_pot_name_label)) },
            placeholder = { Text(stringResource(R.string.cutting_pot_name_placeholder)) })
        val top = words.cmFromInput(draft.top)
        val pot = LibraryPot(name = draft.name.trim().ifEmpty { null }, colour = draft.colour, topCm = top)
        val error = if (draft.top.isNotBlank() && top == null) "NotANumber" else PotsLibraryForm.errors(pot).firstOrNull()
        OutlinedTextField(draft.top, { input.newPot = draft.copy(top = it) }, Modifier.fillMaxWidth(), enabled = !model.busy,
            singleLine = true, label = { Text(stringResource(R.string.pots_across_top, words.lengthUnit)) },
            isError = error != null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        if (error != null) Text(words.error(error), color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.createPot(input, draft, pot) }, enabled = !model.busy && error == null) { Text(stringResource(R.string.cutting_pot_add)) }
            TextButton({ input.newPot = null }, enabled = !model.busy) { Text(stringResource(R.string.cancel)) }
        }
        Text(stringResource(R.string.cutting_pot_hint), style = MaterialTheme.typography.bodyMedium)
    }
    data.widthChange(input.potId)?.let { width ->
        Text(stringResource(R.string.plant_form_pot_size, words.cm(width.from), words.cm(width.to)))
        if (width.warn) Text(stringResource(R.string.plant_form_pot_size_warn))
    }
}

/** Pots with local photos are recognisable without reading the whole name. Those without use ordinary chips. */
@Composable
internal fun CuttingPotTile(pot: PotChoice, name: String, selected: Boolean, model: PropagationActionsViewModel, pick: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val space = model.sheet?.owner?.space ?: return
    FilterChip(selected = selected, onClick = pick, enabled = !model.busy, label = {
        Column(Modifier.widthIn(max = 168.dp).padding(vertical = 8.dp)) {
            LocalPhoto(app.media, space, pot.picture, name, Modifier.size(72.dp), inRow = true)
            Text(name)
        }
    })
}
