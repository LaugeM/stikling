package app.stikling.dictionary

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.largeText
import app.stikling.problems.Muted
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val CardShape = RoundedCornerShape(12.dp)

/** One page: a list that scrolls, no wider than is comfortable to read. */
@Composable
internal fun PageList(tag: String, state: LazyListState, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxSize().testTag(tag), state,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content,
        )
    }
}

/** The name at the top of a page. A botanical one is italic. */
@Composable
internal fun NameTitle(name: String, italic: Boolean) {
    val style = MaterialTheme.typography.headlineLarge
    Text(name, Modifier.semantics { heading() }, color = MaterialTheme.colorScheme.onBackground,
        // Bricolage has no italic, so a botanical name is set in the system font
        style = if (italic) style.copy(fontFamily = null, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold) else style)
}

/** A row of a long list that opens a page: a name, a line about it and what the person has of it. */
@Composable
internal fun NameRow(name: AnnotatedString, line: String?, have: String? = null, italic: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val large = largeText()
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(colors.surface).border(1.dp, colors.outlineVariant, CardShape)
            .clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { }
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.SemiBold, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal))
            if (!line.isNullOrEmpty()) Muted(line)
            // Beside the name there is no room for it when the text is large
            if (large && have != null) Have(have)
        }
        if (!large && have != null) Have(have)
    }
}

@Composable
private fun Have(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

/** One fact. It is beside its name when there is room for both. */
@Composable
internal fun FactRow(label: String, value: @Composable () -> Unit) {
    if (largeText()) Column { Muted(label); value() }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Muted(label, Modifier.weight(0.38f))
        Box(Modifier.weight(0.62f)) { value() }
    }
}

/** A fact that opens a page. */
@Composable
internal fun FactLink(text: String, actionLabel: String? = null, onClick: () -> Unit) = Text(
    text, Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick).widthIn(min = 48.dp).heightIn(min = 48.dp).padding(vertical = 12.dp),
    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
)

@Composable
internal fun SearchField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) },
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
    trailingIcon = if (value.isEmpty()) null else ({
        IconButton({ onChange("") }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dictionary_search_clear)) }
    }),
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
)

/** What [work] gives, worked out off the main thread. It is null until then, and the old answer stays while a new one is made. */
@Composable
internal fun <T : Any> worked(vararg keys: Any?, work: () -> T?): T? {
    var result by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(*keys) { result = withContext(Dispatchers.Default) { work() } }
    return result
}

/** Something read from the collection for one page. */
internal class PageRead<T : Any>(val value: T?, val failed: Boolean, val retry: () -> Unit)

/** Reads again when one of [keys] changes. What was read before stays on the screen meanwhile. */
@Composable
internal fun <T : Any> rememberRead(vararg keys: Any?, read: suspend () -> T): PageRead<T> {
    var value by remember { mutableStateOf<T?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(*keys, attempt) {
        failed = false
        try {
            value = withContext(Dispatchers.Default) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = value == null
        }
    }
    return PageRead(value, failed) { attempt++ }
}
