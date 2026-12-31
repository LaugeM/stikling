package app.stikling.plants

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.ProfileGeneration
import app.stikling.story.ordinal

/** The short profile fact or, in Details, the whole sentence as one accessible link to the oldest plant. */
@Composable
internal fun ProfileGenerationLine(line: ProfileGeneration?, openPlant: ((String) -> Unit)? = null) {
    if (line == null) return
    val number = ordinal(line.number, LocalResources.current.configuration.locales[0].language == "da")
    if (openPlant == null) {
        Text(stringResource(R.string.profile_generation_fact, number),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        TextButton(onClick = { openPlant(line.oldestId) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.profile_generation_from, number, line.oldestName))
        }
    }
}
