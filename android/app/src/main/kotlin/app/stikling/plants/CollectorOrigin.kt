package app.stikling.plants

import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plantform.LineageNotes
import app.stikling.core.plants.PlantCollectorOrigin
import app.stikling.today.SubjectNames

internal fun collectorCodePage(code: String) = "collector-code:${Uri.encode(code)}"

@Composable
internal fun CollectorFact(fact: LineageNotes.Fact?) {
    if (fact == null) return
    val note = fact.note
    when {
        fact.wild && note == null -> Meta(stringResource(R.string.r16_ophav_wild_no_note))
        fact.wild -> Meta(stringResource(R.string.r16_ophav_wild, note.orEmpty()))
        note != null -> Meta(stringResource(R.string.r16_ophav_parent_line, note))
    }
}

@Composable
internal fun CollectorProfileFacts(origin: PlantCollectorOrigin?, open: (String) -> Unit) {
    if (origin == null) return
    CollectorFact(origin.fact)
    val code = origin.code ?: return
    val count = origin.others.size
    if (count > 0) TextButton(onClick = { open(collectorCodePage(code)) }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(pluralStringResource(R.plurals.r16_ophav_same_code, count, count))
    }
}

@Composable
internal fun CollectorRelatives(origin: PlantCollectorOrigin?, names: SubjectNames, openPlant: (String) -> Unit) {
    val code = origin?.code ?: return
    if (origin.others.isEmpty()) return
    SmallHeading(stringResource(R.string.r16_ophav_same_heading, code))
    for (row in origin.others) Relative(names.plant(row.plant).text,
        if (row.active) null else stringResource(statusLabel(row.status))) { openPlant(row.plant.id) }
}

@Composable
internal fun CollectorCodeChip(code: String, remove: () -> Unit) {
    val filter = stringResource(R.string.r16_ophav_code_filter)
    val clear = stringResource(R.string.r16_ophav_remove)
    Choice(true, remove, code, Modifier.semantics {
        contentDescription = "$filter: $code"
        onClick(label = clear, action = null)
    })
}
