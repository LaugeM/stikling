package app.stikling.plantform

import android.util.Log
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.names.EverydayNames
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantNames
import app.stikling.plants.ControlShape
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** Reads both files of everyday names off the main thread. A missing file leaves the other language searchable. */
internal suspend fun readEverydayNames(open: (String) -> InputStream): List<EverydayNames> = withContext(Dispatchers.IO) {
    listOf("en", "da").mapNotNull { language ->
        val file = "everyday-names.$language.json"
        try {
            open(file).bufferedReader().use { EverydayNames.read(it.readText()) }
        } catch (e: IOException) {
            Log.e("NameSearch", "Couldn't read $file", e)
            null
        } catch (e: SerializationException) {
            Log.e("NameSearch", "Couldn't read $file", e)
            null
        }
    }
}

/** The search box above the name fields. Its query is screen state, not part of the form draft. */
@Composable
internal fun NameSearchBox(suggester: NameSuggester?, onPick: (NameSuggestion) -> Unit, modifier: Modifier = Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<NameSuggestion>()) }
    var searched by remember { mutableStateOf<String?>(null) }
    val version = remember { mutableLongStateOf(0L) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun type(text: String) {
        version.longValue += 1
        query = text
        found = emptyList()
        searched = null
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
        else withContext(Dispatchers.Default) { synchronized(names) { names.search(text) } }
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
                keyboard?.hide()
                focus.clearFocus()
            }),
        )
        if (found.isNotEmpty()) {
            val foundLabel = stringResource(R.string.wishes_name_found)
            Column(
                Modifier.fillMaxWidth().padding(top = 4.dp)
                    .semantics { contentDescription = foundLabel },
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column {
                        for ((index, name) in found.withIndex()) {
                            if (index > 0) HorizontalDivider()
                            NameSearchResult(name, { pickFound(name) })
                        }
                    }
                }
            }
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

/** One result, read as its whole name rather than as separate lines. */
@Composable
private fun NameSearchResult(name: NameSuggestion, onClick: () -> Unit) {
    val botanical = PlantNames.botanical(name.genus, name.species, name.cultivar).orEmpty()
    val old = name.formerly
    val everyday = name.everyday
    val main = old ?: everyday ?: botanical
    val subText = when {
        old != null -> stringResource(R.string.wishes_name_now, botanical)
        everyday != null -> botanical
        else -> null
    }
    val sub = subText?.let { text ->
        buildAnnotatedString {
            append(text)
            if (old != null) addStyle(SpanStyle(fontStyle = FontStyle.Italic), text.length - botanical.length, text.length)
        }
    }
    val description = listOfNotNull(main, subText).joinToString(", ")
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
            contentDescription = description
        },
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.clearAndSetSemantics {}.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                main,
                style = MaterialTheme.typography.bodyLarge,
                fontStyle = if (old == null && everyday != null) FontStyle.Normal else FontStyle.Italic,
            )
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontStyle = if (old == null) FontStyle.Italic else null,
                )
            }
        }
    }
}
