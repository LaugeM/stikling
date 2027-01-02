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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.FormSheet
import app.stikling.OutlineButton
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.plants.ControlShape
import app.stikling.rooms.Hint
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
    showsError: Boolean = true, enabled: Boolean = true,
) {
    // The field only makes room for a label of one line, so a longer one would cover what is above it
    var moreLines by remember { mutableIntStateOf(0) }
    val room = with(LocalDensity.current) { (MaterialTheme.typography.bodySmall.lineHeight * moreLines / 2).toDp() }
    Column(modifier.fillMaxWidth().padding(top = room)) {
        OutlinedTextField(
            value, change, Modifier.fillMaxWidth().semantics { if (error != null) error(error) },
            label = { Text(label, onTextLayout = { moreLines = it.lineCount - 1 }) }, placeholder = example?.let { { Text(it) } },
            enabled = enabled, isError = error != null, singleLine = lines == 1, minLines = lines, shape = ControlShape,
            keyboardOptions = KeyboardOptions(capitals, autoCorrectEnabled = correct, keyboardType = keyboard,
                imeAction = if (lines > 1) ImeAction.Default else if (done != null) ImeAction.Done else ImeAction.Next),
            keyboardActions = if (done == null) KeyboardActions.Default else KeyboardActions(onDone = { done() }),
        )
        Below(error.takeIf { showsError }, help)
    }
}

/**
 * Where something came from, with the [sellers] there are as chips: `SellerPicker`. A name that isn't one of them becomes
 * a seller when the form is saved, unless it is the one the form [opened] with.
 */
@Composable
internal fun SellerBox(
    typed: String, sellers: List<String>, opened: String, example: Int = R.string.plant_form_seller_example,
    label: Int = R.string.plant_form_seller, error: String? = null, change: (String) -> Unit,
) = NameBox(typed, change, stringResource(label), stringResource(example), sellers,
    stringResource(R.string.plant_form_seller_chips), made = R.string.plant_form_seller_new, opened = opened, error = error)

/** A box for a name, with the [names] there are as chips. [made] says that a name that isn't one of them is made one, unless it is as it [opened]. */
@Composable
internal fun NameBox(
    typed: String, set: (String) -> Unit, label: String, example: String, names: List<String>, chips: String, made: Int? = null, opened: String = "",
    help: String? = null, error: String? = null,
) {
    val clean = typed.trim()
    fun same(name: String) = name.trim().equals(clean, ignoreCase = true)
    val isNew = made != null && clean.isNotEmpty() && names.none(::same) && typed != opened
    TextBox(typed, set, label, example = example, correct = false, error = error, help = if (isNew) stringResource(made, clean) else help)
    val fitting = names.filter { clean.isEmpty() || !same(it) && it.contains(clean, ignoreCase = true) }.take(8)
    if (fitting.isNotEmpty()) FlowRow(Modifier.semantics { contentDescription = chips }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (name in fitting) PickChip(name, false, { set(name) })
    }
}

/** Looks like a text field and opens something to pick from. */
@Composable
internal fun PickField(label: String, value: String, modifier: Modifier = Modifier, error: String? = null, help: String? = null, open: () -> Unit) {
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
                    Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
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
    help: String? = null, pick: (String?) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        // A choice from a newer version of the app stays, and is shown as it is stored
        val shown = choices.firstOrNull { it.first == picked }?.second ?: picked.orEmpty()
        Box {
            PickField(label, shown, error = error) { open = true }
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

/** A long list to pick from, with a search box over it. With no [none] something has to be picked. */
@Composable
internal fun PickSheet(title: String, none: String?, choices: List<Pair<String, String>>, picked: String?, close: () -> Unit, pick: (String?) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val found = remember(choices, search) { choices.filter { it.second.contains(search.trim(), ignoreCase = true) } }
    FormSheet(close) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(title, Modifier.padding(bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (choices.size > 8) TextBox(search, { search = it }, stringResource(R.string.plant_form_search), correct = false, done = {})
            LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                if (none != null && search.isBlank()) item { PickRow(none, picked == null) { pick(null) } }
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
internal fun Tick(
    label: String, on: Boolean, note: String? = null, italic: Boolean = false, enabled: Boolean = true, change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = change).heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(on, onCheckedChange = null, enabled = enabled)
        WithNote(label, note, Modifier.weight(1f), italic)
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
private fun WithNote(label: String, note: String?, modifier: Modifier, italic: Boolean = false) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.bodyLarge, fontStyle = if (italic) FontStyle.Italic else null)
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
internal fun WordPicker(words: List<String>, suggestions: List<String>, same: (String, String) -> Boolean, keepTyping: Boolean = false, change: (List<String>) -> Unit) {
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
    val finish = {
        if (draft.isNotBlank()) {
            if (keepTyping) { before = words; draft = "" } else before = null
        }
    }
    TextBox(draft, {
        draft = it
        change(if (it.isBlank() || base.any { word -> same(word, it) }) base else base + it)
    }, stringResource(R.string.plant_form_tag_new_label), example = stringResource(R.string.plant_form_tag_example), done = finish)
    OutlineButton(stringResource(R.string.plant_form_tag_add), finish, enabled = draft.isNotBlank())
}

/**
 * A field with a small "i" beside it, which shows and hides what the field means. The [error] is shown here and not by the
 * field, so the "i" stays level with the field. A field with its label [onEdge] has half the label over its top edge, which
 * the "i" isn't to count as part of the field.
 */
@Composable
internal fun WithInfo(topic: Int, help: Int, error: String? = null, onEdge: Boolean = false, field: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val name = stringResource(R.string.plant_form_info, stringResource(topic))
    val color = MaterialTheme.colorScheme.secondary
    // Grows with the letter in it
    val circle = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toDp() } + 6.dp
    val over = if (onEdge) with(LocalDensity.current) { (MaterialTheme.typography.bodySmall.lineHeight / 2).toDp() } else 0.dp
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { field() }
            IconButton({ open = !open }, Modifier.padding(top = over).size(48.dp).semantics {
                contentDescription = name
                if (open) collapse { open = false; true } else expand { open = true; true }
            }) {
                Box(Modifier.clearAndSetSemantics {}.size(circle).border(1.5.dp, color, CircleShape), Alignment.Center) {
                    Text("i", color = color, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Below(error, if (open) stringResource(help) else null)
    }
}
