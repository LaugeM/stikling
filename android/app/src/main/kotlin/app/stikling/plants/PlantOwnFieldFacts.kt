package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.FieldValues
import app.stikling.core.plants.PlantFieldLink
import app.stikling.core.plants.PlantFieldValue
import app.stikling.displayFormats
import app.stikling.guides.openInBrowser
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun PlantOwnFieldFacts(fields: List<PlantFieldValue>) {
    if (fields.isEmpty()) return
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale, displayFormats) { displayFormats.fullDate(locale) }
    for (field in fields) {
        val value = remember(field, locale, date) { field.display(date, locale.language == "da") }
        PlantOwnFieldFact(field, value) { address -> openInBrowser(context, address) }
    }
}

/** Like OwnFieldValues.Display: keep invalid old values verbatim and never round a stored number. */
private fun PlantFieldValue.display(date: DateTimeFormatter, danish: Boolean): String {
    fun readable(kind: FieldKind) = try {
        FieldValues.normalize(kind, emptyList(), false, false, stored)
    } catch (_: IllegalArgumentException) {
        null
    }
    return when (kind) {
        FieldKind.Choice -> stored.split('\n').map(String::trim).filter(String::isNotEmpty).joinToString(", ")
        FieldKind.Date -> readable(FieldKind.Date)?.let { LocalDate.parse(it).format(date) } ?: stored
        FieldKind.Number -> if (danish && '.' in stored && readable(FieldKind.Number) != null)
            stored.replace('.', ',') else stored
        else -> stored
    }
}

@Composable
internal fun PlantOwnFieldFact(field: PlantFieldValue, value: String, open: (String) -> Unit) {
    if (value.isBlank()) return
    val link = remember(field) { PlantFieldLink.from(field) }
    val action = if (link == null) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = stringResource(R.string.plant_field_open_link),
    ) { open(link.address) }.heightIn(min = 48.dp)
    Column(Modifier.fillMaxWidth().then(action).semantics(mergeDescendants = true) {}) {
        Text(field.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (link == null) Text(value)
        else Text(link.label, color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
    }
}
