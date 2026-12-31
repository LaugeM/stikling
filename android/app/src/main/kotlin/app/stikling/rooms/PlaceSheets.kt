package app.stikling.rooms

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.stikling.LeaveDialog
import app.stikling.R
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditUnit
import app.stikling.core.rooms.LightChecks
import app.stikling.core.rooms.LightGuess
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.PlaceWrites
import app.stikling.core.rooms.Shade
import app.stikling.core.rooms.SunHours
import app.stikling.core.rooms.WindowDistance
import app.stikling.edits.EditWords
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The three questions as they appear on the sheet. */
internal data class LightAnswers(val sun: SunHours? = null, val distance: WindowDistance? = null, val shade: Shade? = null) : java.io.Serializable {
    fun with(other: LightAnswers, fields: Set<String>) = LightAnswers(
        if ("sunHours" in fields) other.sun else sun,
        if ("fromWindow" in fields) other.distance else distance,
        if ("inTheWay" in fields) other.shade else shade,
    )

    fun different(other: LightAnswers) = setOfNotNull(
        "sunHours".takeIf { sun != other.sun }, "fromWindow".takeIf { distance != other.distance }, "inTheWay".takeIf { shade != other.shade },
    )
}

internal val PlaceDetails.light get() = LightAnswers(sunHours, fromWindow, inTheWay)

/** Each chip changes just its question. Clear changes just the answers that were actually shown. */
internal class LightEdit private constructor(val values: LightAnswers, val fields: Set<String>, val clears: Boolean = false) {
    companion object {
        fun sun(value: SunHours) = LightEdit(LightAnswers(sun = value), setOf("sunHours"))
        fun distance(value: WindowDistance) = LightEdit(LightAnswers(distance = value), setOf("fromWindow"))
        fun shade(value: Shade) = LightEdit(LightAnswers(shade = value), setOf("inTheWay"))
        fun clear(shown: LightAnswers) = LightEdit(LightAnswers(), shown.different(LightAnswers()), clears = true)
    }
}

/** A touched field remembers its raw value at first touch, not a later pull or the value of a neighbouring field. */
internal class LightDraft private constructor(
    private val wanted: LightAnswers, private val edits: Map<String, Field>,
) : java.io.Serializable {
    constructor() : this(LightAnswers(), emptyMap())

    private data class Field(val opened: String, val deliberate: Boolean) : java.io.Serializable
    val changed get() = edits.isNotEmpty()
    fun over(saved: LightAnswers) = saved.with(wanted, edits.keys)

    fun edit(action: LightEdit, seen: JsonObject, latest: JsonObject = seen, question: EditQuestion? = null): LightDraft {
        val fields = edits.toMutableMap()
        val conflicts = (question as? EditQuestion.Newer)?.conflicts.orEmpty().map { it.unit.name }
        val returnedTo = action.fields - action.values.different(PlaceDetails.of(seen).light)
        for (field in action.fields) {
            val was = edits[field]
            val opened = was?.opened ?: seen.getValue(field).toString()
            val deliberate = action.clears || was?.deliberate == true || field in conflicts || opened != latest.getValue(field).toString()
            // Putting an ordinary edit back before anything changed elsewhere lets the field follow the room again.
            // After Clear or a conflict, the last chip is a real answer even if it matches the opening value.
            if (was != null && !deliberate && field in returnedTo && field in wanted.different(action.values)) fields.remove(field)
            else fields[field] = Field(opened, deliberate)
        }
        return LightDraft(wanted.with(action.values, action.fields), fields)
    }

    /** Both entry points submit exactly these fields and their first-seen values to the same locked write. */
    fun save(writes: PlaceWrites, id: String, opened: JsonObject, answers: EditAnswers) = writes.setLightCheck(
        id, JsonObject(opened + edits.mapValues { Json.parseToJsonElement(it.value.opened) }),
        PlaceDetails(sunHours = wanted.sun, fromWindow = wanted.distance, inTheWay = wanted.shade), answers, edits.keys,
    )
}

/** The box for adding or renaming a room or spot. A blank name can't be saved. */
@Composable
internal fun ColumnScope.NameForm(
    label: String,
    draft: String,
    onDraft: (String) -> Unit,
    message: String?,
    busy: Boolean,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    question: @Composable () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    // The box is ready to type in once it has been drawn
    LaunchedEffect(focus) { focus.requestFocus() }
    // The cursor starts after the name, so a letter typed first doesn't end up in front of it
    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
    OutlinedTextField(
        field,
        {
            field = it
            if (it.text != draft) onDraft(it.text)
        },
        Modifier.fillMaxWidth().focusRequester(focus),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (!busy && draft.isNotBlank()) onSave() }),
    )
    message?.let { Message(it, error = true) }
    question()
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(stringResource(R.string.rooms_save), onSave, enabled = !busy && draft.isNotBlank())
        LinkButton(stringResource(R.string.rooms_cancel), onCancel, enabled = !busy)
    }
}

/** A question before something that can't be taken back. */
@Composable
internal fun ColumnScope.Question(
    text: String?,
    hint: String?,
    answer: String,
    message: String?,
    busy: Boolean,
    onAnswer: () -> Unit,
    onCancel: () -> Unit,
) {
    text?.let {
        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
    hint?.let { Hint(it) }
    message?.let { Message(it, error = true) }
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(answer, onAnswer, enabled = !busy)
        LinkButton(stringResource(R.string.rooms_cancel), onCancel, enabled = !busy)
    }
}

/** One row per thing to do with the place. */
@Composable
internal fun ActionRow(title: String, detail: String, onClick: () -> Unit, enabled: Boolean = true) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal val lightSun = listOf(
    SunHours.None to R.string.rooms_sun_none,
    SunHours.UnderTwo to R.string.rooms_sun_under_two,
    SunHours.TwoToFour to R.string.rooms_sun_two_to_four,
    SunHours.OverFour to R.string.rooms_sun_over_four,
)

internal fun lightDistances(inches: Boolean) = listOf(
    WindowDistance.AtWindow to R.string.rooms_distance_at_window,
    WindowDistance.UnderOneMetre to (if (inches) R.string.plant_form_distance_under_three_ft else R.string.rooms_distance_under_one),
    WindowDistance.OneToTwoMetres to (if (inches) R.string.plant_form_distance_three_to_six_ft else R.string.rooms_distance_one_to_two),
    WindowDistance.OverTwoMetres to (if (inches) R.string.plant_form_distance_over_six_ft else R.string.rooms_distance_over_two),
)

internal val lightShade = listOf(
    Shade.Nothing to R.string.rooms_shade_nothing,
    Shade.Some to R.string.rooms_shade_some,
    Shade.Lots to R.string.rooms_shade_lots,
)

/** The three questions about the light. They never change a plant. */
@Composable
internal fun ColumnScope.LightForm(
    placeName: String,
    answers: LightAnswers,
    onEdit: (LightEdit) -> Unit,
    message: String?,
    enabled: Boolean,
    onSave: () -> Unit,
    inches: Boolean = false,
    beforeSave: @Composable ColumnScope.() -> Unit = {},
) {
    Hint(stringResource(R.string.rooms_light_intro, placeName))
    Question(stringResource(R.string.rooms_light_sun)) {
        for ((value, label) in lightSun) {
            PickChip(stringResource(label), answers.sun == value, { onEdit(LightEdit.sun(value)) }, enabled = enabled)
        }
    }
    Question(stringResource(R.string.rooms_light_distance)) {
        for ((value, label) in lightDistances(inches)) {
            PickChip(stringResource(label), answers.distance == value, { onEdit(LightEdit.distance(value)) }, enabled = enabled)
        }
    }
    Question(stringResource(R.string.rooms_light_shade)) {
        for ((value, label) in lightShade) {
            PickChip(stringResource(label), answers.shade == value, { onEdit(LightEdit.shade(value)) }, enabled = enabled)
        }
    }
    val some = stringResource(R.string.rooms_shade_some) + ": " + stringResource(R.string.rooms_shade_some_example)
    val lots = stringResource(R.string.rooms_shade_lots) + ": " + stringResource(R.string.rooms_shade_lots_example)
    Hint(
        when (answers.shade) {
            Shade.Some -> some
            Shade.Lots -> lots
            else -> "$some. $lots."
        },
    )
    LightChecks.guess(answers.sun, answers.distance, answers.shade)?.let {
        Message(stringResource(R.string.rooms_light_summary, lightLevel(it)), error = false)
    }
    beforeSave()
    message?.let { Message(it, error = true) }
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(stringResource(R.string.rooms_save), onSave, enabled = enabled)
        if (answers.sun != null || answers.distance != null || answers.shade != null) {
            LinkButton(
                stringResource(R.string.rooms_light_clear),
                { onEdit(LightEdit.clear(answers)) },
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun Question(question: String, choices: @Composable () -> Unit) {
    Text(
        question,
        Modifier.padding(top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        choices()
    }
}

@Composable
internal fun lightLevel(level: LightGuess) = stringResource(
    when (level) {
        LightGuess.Low -> R.string.rooms_level_low
        LightGuess.Medium -> R.string.rooms_level_medium
        LightGuess.BrightIndirect -> R.string.rooms_level_bright_indirect
        LightGuess.DirectSun -> R.string.rooms_level_direct_sun
    },
)

/** Both entry points keep the original place and offer the same units, refusal and choices. */
@Composable
internal fun CheckedLightSheet(
    formKey: String, placeName: String, answers: LightAnswers, onEdit: (LightEdit) -> Unit,
    changed: Boolean, busy: Boolean, enabled: Boolean, unavailable: Int?, message: String?, inches: Boolean,
    question: FormQuestion, onSave: () -> Unit, onDismiss: () -> Unit,
) {
    val resources = LocalResources.current
    val words = remember(resources, inches) { LightWords(resources, inches) }
    var asking by rememberSaveable(formKey) { mutableStateOf(false) }
    PlaceSheet(stringResource(R.string.rooms_light_check), onDismiss = onDismiss, changed = changed, saving = busy) {
        if (unavailable != null) {
            Message(stringResource(unavailable), error = true)
            LinkButton(stringResource(R.string.rooms_cancel), onClick = { if (changed) asking = true else onDismiss() }, enabled = !busy)
        }
        LightForm(
            placeName, answers, onEdit = { action ->
                onEdit(action)
                question.reconsider(action.fields)
            }, message = message.takeIf { unavailable == null },
            enabled = enabled, onSave = onSave, inches = inches,
            beforeSave = {
                if (unavailable == null) NewerVersion(question, words, enabled = enabled, onBringBack = onSave, onLeave = onDismiss)
            },
        )
    }
    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        onDismiss()
    }
}

/** The usual newer-version card uses exactly the questions and options on this sheet. */
private class LightWords(private val resources: Resources, inches: Boolean) : EditWords {
    private fun <T : Enum<T>> labels(options: List<Pair<T, Int>>) = options.associate { it.first.name to it.second }
    private val fields = mapOf(
        "sunHours" to (R.string.rooms_light_sun to labels(lightSun)),
        "fromWindow" to (R.string.rooms_light_distance to labels(lightDistances(inches))),
        "inTheWay" to (R.string.rooms_light_shade to labels(lightShade)),
    )

    override fun heading(unit: EditUnit) = resources.getString(fields.getValue(unit.fields.single()).first)

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.single()
        val name = (values[field] as? JsonPrimitive)?.contentOrNull ?: return null
        val label = fields.getValue(field).second.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        return label?.let { resources.getString(it) } ?: name
    }

    override fun reason(reason: Any) = reason.toString()
}
