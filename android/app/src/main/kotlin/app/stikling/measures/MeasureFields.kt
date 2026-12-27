package app.stikling.measures

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.measurements.*
import app.stikling.core.storage.RecordSpace
import app.stikling.largeText
import app.stikling.plants.ControlShape
import app.stikling.settings.LocalUnits
import kotlinx.serialization.json.JsonPrimitive

/** The measurement boxes of one open sheet: what is in them, and the mistakes once saving was tried. */
internal class MeasureBoxes(
    val own: List<OwnKindChoice>, val stored: List<EntryMeasure>, val draft: MeasureDraft, val change: (MeasureDraft) -> Unit,
    val inches: Boolean, val danish: Boolean, private val triesState: MutableIntState,
) {
    val tries get() = triesState.intValue
    val open get() = draft.open ?: stored.isNotEmpty()
    private val read = MeasurementForm.read(own, stored, draft)
    val errors get() = if (tries > 0) read.errors else emptyMap()

    /** The entry would have measurements, or something typed is wrong and pressing the button should say so. */
    val any get() = read.values.isNotEmpty() || read.errors.isNotEmpty()

    /** True when everything can be read. If not, the boxes open and the first wrong one is marked and gets the focus. */
    fun check(): Boolean {
        if (read.errors.isEmpty()) return true
        change(draft.copy(open = true))
        triesState.intValue++
        return false
    }
}

@Composable
internal fun rememberMeasureBoxes(
    own: List<OwnKindChoice>, stored: List<EntryMeasure>, draft: MeasureDraft, change: (MeasureDraft) -> Unit,
): MeasureBoxes {
    val tries = rememberSaveable { mutableIntStateOf(0) }
    val inches = LocalUnits.current.inches
    val danish = stringResource(R.string.today_language) == "da"
    return MeasureBoxes(own, stored, draft, change, inches, danish, tries)
}

/** A line that opens a box for each kind of measurement, and a way to add a kind. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MeasureFields(boxes: MeasureBoxes, space: RecordSpace?, enabled: Boolean) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val focus = remember { mutableMapOf<String, FocusRequester>() }
    val fields = MeasurementForm.fields(boxes.own, boxes.stored, boxes.draft)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ boxes.change(boxes.draft.copy(open = !boxes.open)) }, Modifier.heightIn(min = 48.dp).semantics {
            if (boxes.open) collapse { boxes.change(boxes.draft.copy(open = false)); true }
            else expand { boxes.change(boxes.draft.copy(open = true)); true }
        }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(stringResource(R.string.measure_toggle))
            Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.padding(start = 4.dp).size(18.dp)
                .rotate(if (boxes.open) 180f else 0f))
        }
        if (!boxes.open) return@Column
        Text(stringResource(R.string.measure_group), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.measure_hint), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val columns = if (largeText()) 1 else 2
        // An odd last box has the whole row, which a longer name of one's own has use for
        // The space between the lines is for the label of a long name, which reaches above its box when it takes two lines
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(8.dp), maxItemsInEachRow = columns) {
            for (field in fields) key(field.key) {
                val name = fieldName(field)
                val unit = if (boxes.draft.typed.isEmpty()) boxes.inches else boxes.draft.inches
                val label = if (!field.length) name else stringResource(R.string.measure_with_unit, name,
                    if (unit) stringResource(R.string.plant_form_unit_inch) else "cm")
                val wrong = boxes.errors[field.key]?.let {
                    when (it) {
                        MeasureError.NotANumber -> stringResource(R.string.measure_not_a_number, name)
                        MeasureError.Negative -> stringResource(R.string.measure_negative)
                        MeasureError.NotWhole -> stringResource(R.string.measure_not_whole)
                        MeasureError.KindGone -> stringResource(R.string.measure_kind_gone)
                    }
                }
                val requester = remember { FocusRequester() }
                focus[field.key] = requester
                OutlinedTextField(
                    MeasurementForm.text(field, boxes.stored, boxes.draft, boxes.inches, boxes.danish),
                    { boxes.change(MeasurementForm.type(field, it, boxes.stored, boxes.draft, boxes.inches, boxes.danish)) },
                    // The width is what a box asks for when the rows are laid out, and the weight then stretches it.
                    // Without it a text field asks for 280 dp, and no phone has room for two
                    Modifier.weight(1f).width(140.dp).focusRequester(requester).semantics { if (wrong != null) error(wrong) },
                    enabled = enabled, label = { Text(label) }, isError = wrong != null, singleLine = true, shape = ControlShape,
                    supportingText = wrong?.let { { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
                    keyboardOptions = KeyboardOptions(keyboardType = if (field.length) KeyboardType.Decimal else KeyboardType.Number),
                )
            }
        }
        TextButton({ adding = true }, Modifier.heightIn(min = 48.dp), enabled && space != null,
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(stringResource(R.string.own_kinds_measure_add))
        }
    }
    LaunchedEffect(boxes.tries) {
        if (boxes.tries > 0) fields.firstOrNull { it.key in boxes.errors }?.let { focus[it.key]?.requestFocus() }
    }
    if (adding && space != null) NewMeasureKindSheet(space) { adding = false }
}

/** Keep the exact input, including a decimal separator or a value that was not valid yet. */
@Composable
internal fun DraftMeasurements(draft: MeasureDraft) {
    if (!draft.isChanged) return
    val fields = MeasurementForm.fields(emptyList(), emptyList(), draft).associateBy { it.key }
    for ((key, value) in draft.typed) {
        val field = fields[key]
        val name = field?.let { fieldName(it) } ?: stringResource(R.string.measure_group)
        val label = if (field?.length != true) name else stringResource(R.string.measure_with_unit, name,
            if (draft.inches) stringResource(R.string.plant_form_unit_inch) else "cm")
        Text("$label  $value")
    }
}

@Composable
private fun fieldName(field: MeasureField) = measureName(field, LocalResources.current)

internal fun measureName(field: MeasureField, resources: Resources): String = field.name ?: resources.getString(when (field.kind) {
    MeasureKind.Width -> R.string.measure_width
    MeasureKind.Leaves -> R.string.measure_leaves
    MeasureKind.RootLength -> R.string.measure_root_length
    else -> R.string.measure_height
})

/** "34 cm tall, 7 leaves" for the values of an entry, or null when it has none. */
@Composable
internal fun measureLine(measures: List<EntryMeasure>): String? {
    if (measures.isEmpty()) return null
    val inches = LocalUnits.current.inches
    val danish = stringResource(R.string.today_language) == "da"
    val phrases = measures.map { measure ->
        var shown = MeasurementForm.shown(measure.length, measure.value, inches, danish)
        if (measure.length) shown += " " + if (inches) stringResource(R.string.plant_form_unit_inch) else "cm"
        when (measure.kind) {
            MeasureKind.Height -> stringResource(R.string.history_phrase_height, shown)
            MeasureKind.Width -> stringResource(R.string.history_phrase_width, shown)
            MeasureKind.Leaves -> stringResource(
                if (measure.value.isOne()) R.string.history_phrase_leaves_one else R.string.history_phrase_leaves_other, shown)
            MeasureKind.RootLength -> stringResource(R.string.history_phrase_root_length, shown)
            null -> stringResource(R.string.history_phrase_own, measure.name.orEmpty(), shown)
        }
    }
    return phrases.joinToString(" · ")
}

private fun JsonPrimitive.isOne() = content.toBigDecimalOrNull()?.compareTo(java.math.BigDecimal.ONE) == 0
