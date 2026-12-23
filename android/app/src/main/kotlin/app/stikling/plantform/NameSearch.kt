package app.stikling.plantform

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantNames
import app.stikling.plants.ControlShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// One search at a time, so letters typed while the index is built wait without holding a thread each. The lock is
// taken and let go on the background thread, so it doesn't stay held when the screen that asked is gone.
private val searching = Mutex()

internal suspend fun findNames(names: NameSuggester, text: String) =
    withContext(Dispatchers.Default) { searching.withLock { names.search(text) } }

/** The search box above the name fields. Its query is screen state, not part of the form draft. */
@Composable
internal fun NameSearchBox(
    suggester: NameSuggester?, onPick: (NameSuggestion) -> Unit, modifier: Modifier = Modifier,
    find: suspend (NameSuggester, String) -> List<NameSuggestion> = ::findNames,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<NameSuggestion>()) }
    var searched by remember { mutableStateOf<String?>(null) }
    val version = remember { mutableLongStateOf(0L) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun type(text: String) {
        version.longValue += 1
        query = text
        // The rows stay until the new ones are ready, so the form doesn't jump at every letter
        if (text.isBlank()) {
            found = emptyList()
            searched = null
        }
    }

    fun pickFound(name: NameSuggestion) {
        version.longValue += 1
        query = ""
        found = emptyList()
        searched = null
        keyboard?.hide()
        focus.clearFocus()
        onPick(name)
    }

    LaunchedEffect(query, suggester) {
        val text = query
        val ticket = version.longValue + 1
        version.longValue = ticket
        val names = suggester
        val results = if (names == null || text.isBlank()) emptyList()
        else find(names, text)
        // A blocking search can finish after its coroutine was cancelled. Only the newest request may publish.
        if (ticket == version.longValue) {
            found = results
            searched = text
        }
    }

    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = query,
            onValueChange = ::type,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.wishes_name_what_plant)) },
            placeholder = { Text(stringResource(R.string.wishes_name_search_placeholder)) },
            singleLine = true,
            shape = ControlShape,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search,
            ),
            keyboardActions = KeyboardActions(onSearch = {
                // As on the web it picks the first result, but never one found for older text
                val first = found.firstOrNull()?.takeIf { searched == query }
                if (first != null) {
                    pickFound(first)
                } else {
                    keyboard?.hide()
                    focus.clearFocus()
                }
            }),
        )
        if (found.isNotEmpty()) {
            NameResults(found, ::pickFound)
        } else if (suggester != null && searched == query &&
            query.count { it.isLetter() } >= NameSuggester.MIN_LETTERS_WITHOUT_GENUS
        ) {
            Text(
                stringResource(R.string.wishes_name_nothing),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What a search found, as a list to tap in. */
@Composable
internal fun NameResults(found: List<NameSuggestion>, pick: (NameSuggestion) -> Unit) {
    val foundLabel = stringResource(R.string.wishes_name_found)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).semantics { contentDescription = foundLabel }) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column {
                for ((index, name) in found.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    NameSearchResult(name, { pick(name) })
                }
            }
        }
    }
}

/** The two lines of a result. Genus and species are italic, a cultivar and an everyday name are upright. */
internal fun nameResultLines(name: NameSuggestion, now: String): Pair<AnnotatedString, AnnotatedString?> {
    val latin = PlantNames.botanical(name.genus, name.species, null).orEmpty()
    val botanical = PlantNames.botanical(name.genus, name.species, name.cultivar).orEmpty()
    fun italic(text: String, part: String) = buildAnnotatedString {
        append(text)
        val at = text.indexOf(part)
        if (at >= 0) addStyle(SpanStyle(fontStyle = FontStyle.Italic), at, at + part.length)
    }
    val old = name.formerly
    val everyday = name.everyday
    return when {
        old != null -> italic(old, old) to italic(now, latin)
        everyday != null -> AnnotatedString(everyday) to italic(botanical, latin)
        else -> italic(botanical, latin) to null
    }
}

/** One result, read as its whole name rather than as separate lines. */
@Composable
private fun NameSearchResult(name: NameSuggestion, onClick: () -> Unit) {
    val botanical = PlantNames.botanical(name.genus, name.species, name.cultivar).orEmpty()
    val (main, sub) = nameResultLines(name, stringResource(R.string.wishes_name_now, botanical))
    val description = listOfNotNull(main.text, sub?.text).joinToString(", ")
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
            contentDescription = description
            role = Role.Button
        },
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.clearAndSetSemantics {}.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(main, style = MaterialTheme.typography.bodyLarge)
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
