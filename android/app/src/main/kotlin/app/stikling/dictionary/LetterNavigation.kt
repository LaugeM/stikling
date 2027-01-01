package app.stikling.dictionary

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R

/** Shared, horizontally scrollable letter strip. A missing target is visible but cannot jump. */
@Composable
internal fun LetterNavigation(letters: List<Pair<Char, Int?>>, modifier: Modifier = Modifier, jump: (Int) -> Unit) {
    LazyRow(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).testTag("letters")) {
        items(letters, key = { it.first }) { (letter, at) ->
            val label = stringResource(R.string.dictionary_jump_to, letter.toString())
            TextButton(
                onClick = { at?.let(jump) }, enabled = at != null,
                modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).semantics { contentDescription = label },
            ) { Text(letter.toString()) }
        }
    }
}
