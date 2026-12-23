package app.stikling.plantform

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.plants.ControlShape
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.OutlineButton
import app.stikling.rooms.PickChip

private val CardShape = RoundedCornerShape(14.dp)

/** A part of the form with a heading over it. */
@Composable
internal fun Group(title: Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = CardShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

/** One card that holds all the folded parts, with a line between them. */
@Composable
internal fun FoldCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = CardShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(content = content)
    }
}

/** A part that is folded away. Closed, it says beside its title what is in it. */
@Composable
internal fun FoldRow(title: String, summary: String, open: Boolean, toggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle).semantics {
            heading()
            if (open) collapse { toggle(); true } else expand { toggle(); true }
        }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (!open && summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(20.dp).rotate(if (open) 180f else 0f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

/** Help or an error under a field. */
@Composable
internal fun Below(error: String?, help: String?) {
    if (error != null) Text(error, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error)
    if (help != null) Text(help, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun TextBox(
    value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier, example: String? = null, help: String? = null,
    error: String? = null, lines: Int = 1, keyboard: KeyboardType = KeyboardType.Text,
    capitals: KeyboardCapitalization = KeyboardCapitalization.Sentences, correct: Boolean = true, done: (() -> Unit)? = null,
    labelVisible: Boolean = true,
) {
    // The field only makes room for a label of one line, so a longer one would cover what is above it
    var moreLines by remember { mutableIntStateOf(0) }
    val room = with(LocalDensity.current) { (MaterialTheme.typography.bodySmall.lineHeight * moreLines / 2).toDp() }
    val fieldLabel: (@Composable () -> Unit)? = if (labelVisible) {
        { Text(label, onTextLayout = { moreLines = it.lineCount - 1 }) }
    } else null
    Column(modifier.fillMaxWidth().padding(top = room)) {
        OutlinedTextField(
            value, change, Modifier.fillMaxWidth().semantics {
                if (error != null) error(error)
                if (!labelVisible) contentDescription = label
            },
            label = fieldLabel, placeholder = example?.let { { Text(it) } },
            isError = error != null, singleLine = lines == 1, minLines = lines, shape = ControlShape,
            keyboardOptions = KeyboardOptions(capitals, autoCorrectEnabled = correct, keyboardType = keyboard,
                imeAction = if (lines > 1) ImeAction.Default else if (done != null) ImeAction.Done else ImeAction.Next),
            keyboardActions = if (done == null) KeyboardActions.Default else KeyboardActions(onDone = { done() }),
        )
        Below(error, help)
    }
}

/** Looks like a text field and opens something to pick from. */
@Composable
internal fun PickField(label: String, value: String, modifier: Modifier = Modifier, error: String? = null, help: String? = null,
    labelVisible: Boolean = true, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Surface(
            open, Modifier.fillMaxWidth().semantics {
                role = Role.DropdownList
                contentDescription = "$label: $value"
                if (error != null) error(error)
            },
            shape = ControlShape, color = colors.surface, border = BorderStroke(1.dp, if (error == null) colors.outline else colors.error),
        ) {
            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                // The button says both already
                Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                    if (labelVisible) Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyLarge)
                }
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.padding(start = 8.dp).size(20.dp), tint = colors.onSurfaceVariant)
            }
        }
        Below(error, help)
    }
}

/** A few choices in a menu. [choices] go from what is stored to what is shown. */
@Composable
internal fun Dropdown(
    label: String, picked: String?, choices: List<Pair<String?, String>>, modifier: Modifier = Modifier, error: String? = null,
    help: String? = null, labelVisible: Boolean = true, pick: (String?) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        // A choice from a newer version of the app stays, and is shown as it is stored
        val shown = choices.firstOrNull { it.first == picked }?.second ?: picked.orEmpty()
        Box {
            PickField(label, shown, error = error, labelVisible = labelVisible) { open = true }
            DropdownMenu(open, { open = false }) {
                for ((value, text) in choices) PickedItem(text, value == picked) {
                    pick(value)
                    open = false
                }
            }
        }
        Below(null, help)
    }
}

/** A long list to pick from, with a search box over it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickSheet(title: String, none: String, choices: List<Pair<String, String>>, picked: String?, close: () -> Unit, pick: (String?) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val found = remember(choices, search) { choices.filter { it.second.contains(search.trim(), ignoreCase = true) } }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(title, Modifier.padding(bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (choices.size > 8) TextBox(search, { search = it }, stringResource(R.string.plant_form_search), correct = false, done = {})
            LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                if (search.isBlank()) item { PickRow(none, picked == null) { pick(null) } }
                items(found, { it.first }) { (id, name) -> PickRow(name, id == picked) { pick(id) } }
                if (found.isEmpty() && search.isNotBlank()) item { Hint(stringResource(R.string.plant_form_nothing_found)) }
            }
        }
    }
}

@Composable
private fun PickRow(text: String, picked: Boolean, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(picked, role = Role.RadioButton, onClick = pick).heightIn(min = 52.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(picked, onClick = null)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun Tick(label: String, on: Boolean, note: String? = null, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(on, onCheckedChange = null)
        WithNote(label, note, Modifier.weight(1f))
    }
}

@Composable
internal fun SwitchRow(label: String, on: Boolean, note: String? = null, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        WithNote(label, note, Modifier.weight(1f))
        Switch(on, onCheckedChange = null)
    }
}

/** One of a few choices that each need a line to say what they mean. */
@Composable
internal fun RadioRow(label: String, picked: Boolean, note: String?, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(picked, role = Role.RadioButton, onClick = pick).heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(picked, onClick = null)
        WithNote(label, note, Modifier.weight(1f))
    }
}

@Composable
private fun WithNote(label: String, note: String?, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The name of a row of chips. */
@Composable
internal fun ChipLabel(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
}

@Composable
internal fun Chips(content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/**
 * Short words to pick, and a box for a new one: `TagPicker`. A new one counts as soon as it is typed, so saving without
 * tapping Add doesn't lose it.
 */
@Composable
internal fun WordPicker(words: List<String>, suggestions: List<String>, same: (String, String) -> Boolean, change: (List<String>) -> Unit) {
    // The words as they were when typing started. Null while nothing is typed.
    var before by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    val shown = (suggestions + (before ?: words)).fold(emptyList<String>()) { all, word -> if (all.any { same(it, word) }) all else all + word }
    Chips {
        for (word in shown) {
            val picked = words.any { same(it, word) }
            PickChip(word, picked, {
                before = null
                change(if (picked) words.filterNot { same(it, word) } else words + word)
            })
        }
        PickChip(stringResource(R.string.plant_form_tag_new), before != null, {
            before = if (before == null) words else null
            draft = ""
        })
    }
    val base = before ?: return
    val finish = { if (draft.isNotBlank()) before = null }
    TextBox(draft, {
        draft = it
        change(if (it.isBlank() || base.any { word -> same(word, it) }) base else base + it)
    }, stringResource(R.string.plant_form_tag_new_label), example = stringResource(R.string.plant_form_tag_example), done = finish)
    OutlineButton(stringResource(R.string.plant_form_tag_add), finish, enabled = draft.isNotBlank())
}

/** A field label with a small i button that shows and hides its explanation. */
@Composable
internal fun InfoField(label: String, topic: String, help: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val description = stringResource(R.string.plant_form_info, topic)
    val state = stringResource(if (open) R.string.plant_form_info_expanded else R.string.plant_form_info_collapsed)
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            IconButton({ open = !open }, Modifier.size(48.dp)
                .border(1.dp, MaterialTheme.colorScheme.secondary, CircleShape).semantics {
                    contentDescription = description
                    stateDescription = state
                    if (open) collapse { open = false; true } else expand { open = true; true }
                }) {
                Text("i", Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.titleMedium)
            }
        }
        if (open) Hint(help, Modifier.padding(start = 4.dp))
        content()
    }
}

/** A label with a small button that folds out what it means. */
@Composable
internal fun MeansWhat(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    LinkButton(stringResource(R.string.plant_form_about_info), { open = !open }, Modifier.semantics {
        if (open) collapse { open = false; true } else expand { open = true; true }
    })
    if (open) Hint(text)
}
