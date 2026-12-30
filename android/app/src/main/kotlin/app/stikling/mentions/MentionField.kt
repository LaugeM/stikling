package app.stikling.mentions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.timeline.MentionCatalog
import app.stikling.core.today.Mentions
import app.stikling.plants.ControlShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** The ordinary note box. Only typing @ opens the picker. Changing free text never invents or drops target ids. */
@Composable
internal fun MentionField(
    text: String, picked: List<JsonObject>, label: Int, hint: Int?, enabled: Boolean, focused: Boolean = false,
    change: (String, List<JsonObject>) -> Unit,
) {
    val source = LocalMentionSource.current
    val focus = remember { FocusRequester() }
    if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    var dismissed by remember { mutableStateOf<TextFieldValue?>(null) }
    val typing = if (enabled && source != null && dismissed != field && field.selection.collapsed)
        Mentions.typing(text, field.selection.end) else null
    OutlinedTextField(field, { next ->
        if (enabled) {
            field = next
            dismissed = null
            if (next.text != text) change(next.text, picked)
        }
    }, Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
        if (it.key == Key.Escape && typing != null) { dismissed = field; true } else false
    }, enabled = enabled, label = { Text(stringResource(label)) },
        placeholder = hint?.let { { Text(stringResource(it)) } }, minLines = 3, shape = ControlShape,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
    var choices by remember(source) { mutableStateOf<MentionCatalog?>(null) }
    if (typing == null || source == null) return
    var retry by remember(source) { mutableIntStateOf(0) }
    var failed by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source, retry) {
        if (choices != null) return@LaunchedEffect
        failed = false
        try { choices = withContext(Dispatchers.IO) { MentionCatalog(source.choices(), source.language) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = true }
    }
    if (failed) TextButton({ retry++ }) { Text(stringResource(R.string.plants_retry)) }
    val shown = remember(typing.query, choices) { choices?.choose(typing.query).orEmpty() }
    if (shown.isNotEmpty()) {
        val heading = stringResource(R.string.note_mention_choices)
        Text(heading, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelLarge)
        for (choice in shown) {
            TextButton(onClick = {
                if (enabled) Mentions.pick(field.text, field.selection.end, picked, choice)?.let { pick ->
                    field = TextFieldValue(pick.text, TextRange(pick.caret))
                    dismissed = field
                    change(pick.text, pick.picked)
                    focus.requestFocus()
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Text(choice.name)
                    val detail = when (choice.target.kind) {
                        SubjectType.Propagation -> stringResource(R.string.note_mention_cutting)
                        SubjectType.Pot -> stringResource(R.string.note_mention_pot)
                        else -> choice.detail
                    }
                    detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}
