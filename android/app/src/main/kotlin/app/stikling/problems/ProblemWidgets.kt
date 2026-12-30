package app.stikling.problems

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import kotlinx.datetime.LocalDate

private val CardShape = RoundedCornerShape(12.dp)
internal val ButtonShape = RoundedCornerShape(10.dp)

/** One page: a column that scrolls, no wider than is comfortable to read. */
@Composable
internal fun Page(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Page(modifier, ready = true, content = content)

/** A short spinner must not measure the restored scroll of a long form and clamp it to zero. */
@Composable
internal fun Page(modifier: Modifier, ready: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val kept = rememberScrollState()
    val shown = if (ready) kept else remember { ScrollState(0) }
    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().imePadding().verticalScroll(shown)
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun BackButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    // Moved out so the arrow lines up with the text below
    TextButton(onClick, Modifier.offset(x = (-12).dp).heightIn(min = 48.dp), enabled = enabled, contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label)
    }
}

@Composable
internal fun Title(text: String) {
    Text(
        text,
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
internal fun Body(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A line in Alert, like a date that has passed. */
@Composable
internal fun Alert(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

/** An error, announced when it shows. */
@Composable
internal fun ErrorLine(text: String) {
    Text(
        text,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.error,
    )
}

/** A card on Surface with a hairline. */
@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** The status of a case, in words, on a tinted pill. */
@Composable
internal fun Badge(text: String) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(99.dp)).background(MaterialTheme.colorScheme.primaryContainer)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
}

/** A row of a list that opens something: a tile, a name and its lines. */
@Composable
internal fun OpenRow(
    name: String, onClick: () -> Unit, icon: Int, alertTile: Boolean, italic: Boolean = false,
    /** A short text at the end of the row, like an amount. */
    end: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(colors.surface)
            .border(1.dp, colors.outlineVariant, CardShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 48.dp).padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                .background(if (alertTile) colors.errorContainer else colors.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = if (alertTile) colors.error else colors.tertiary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                name,
                style = if (italic) {
                    // Bricolage has no italic, so a botanical name is set in the system font
                    MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = colors.onSurface,
            )
            content()
        }
        end?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = colors.onSurface) }
    }
}

@Composable
internal fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = ButtonShape) { Text(text) }
}

@Composable
internal fun SecondaryButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) =
    OutlineButton(text, onClick, modifier, enabled)

@Composable
internal fun QuietButton(
    text: String, enabled: Boolean, onClick: () -> Unit, danger: Boolean = false, modifier: Modifier = Modifier,
) {
    TextButton(
        onClick, modifier.heightIn(min = 48.dp), enabled = enabled,
        colors = if (danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
        else ButtonDefaults.textButtonColors(),
    ) { Text(text) }
}

/** Buttons side by side, wrapped when they don't fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Buttons(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** Chips to pick from. What is picked has a check mark too, so color isn't the only sign. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Chips(
    options: List<Pair<T, String>>, picked: (T) -> Boolean, onPick: (T) -> Unit, enabled: Boolean = true,
    /** What a screen reader reads instead of the label, when the label alone doesn't say what it is about. */
    description: String? = null,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((value, label) in options) {
            val selected = picked(value)
            FilterChip(
                selected = selected,
                onClick = { onPick(value) },
                enabled = enabled,
                // Full strength text, so a chip that isn't picked doesn't look switched off
                colors = FilterChipDefaults.filterChipColors(labelColor = MaterialTheme.colorScheme.onSurface),
                label = { Text(label) },
                leadingIcon = if (selected) {
                    { Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(18.dp)) }
                } else {
                    null
                },
                modifier = Modifier.heightIn(min = 48.dp).then(
                    description?.let { Modifier.semantics { contentDescription = it } } ?: Modifier,
                ),
            )
        }
    }
}

/** A label above a group of choices or a field. */
@Composable
internal fun Label(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(checked, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Body(text)
            detail?.let { Muted(it) }
        }
    }
}

@Composable
internal fun Field(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    number: Boolean = false, lines: Int = 1, hint: String? = null, placeholder: String? = null,
) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = hint?.let { { Text(it) } },
        singleLine = lines == 1,
        minLines = lines,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
    )
}

private const val DAY_MILLIS = 86_400_000L

/** A button showing the picked day, which opens a calendar limited to [min] to [max]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateButton(
    label: String, day: LocalDate?, shown: String, onPick: (LocalDate) -> Unit,
    min: LocalDate? = null, max: LocalDate? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(label)
        OutlineButton(shown, { open = true })
    }
    if (!open) return
    val first = min?.toEpochDays()
    val last = max?.toEpochDays()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = day?.toEpochDays()?.times(DAY_MILLIS),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val picked = Math.floorDiv(utcTimeMillis, DAY_MILLIS)
                return (first == null || picked >= first) && (last == null || picked <= last)
            }
        },
    )
    DatePickerDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(LocalDate.fromEpochDays(Math.floorDiv(it, DAY_MILLIS))) }
                open = false
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    ) {
        DatePicker(state)
    }
}

@Composable
internal fun Confirm(text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
