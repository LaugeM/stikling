package app.stikling.ownkinds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.rooms.Hint
import app.stikling.rooms.PickChip

/** Both the management page and the care sheet use the web's OwnKindFields. */
@Composable
internal fun OwnKindNameField(name: String, change: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value = name, onValueChange = { change(withinLetters(name, it)) }, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.own_kinds_care_name)) },
        placeholder = { Text(stringResource(R.string.own_kinds_care_name_placeholder)) },
        singleLine = true, enabled = enabled,
    )
}

@Composable
internal fun OwnKindUseFields(countsAsCode: Int?, pick: (CareKind?) -> Unit,
    onHistory: Boolean, changeHistory: (Boolean) -> Unit, enabled: Boolean,
) {
    val group = stringResource(R.string.own_kinds_care_counts_as)
    Text(group, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PickChip(stringResource(R.string.own_kinds_care_neither), countsAsCode == null, { pick(null) }, enabled)
        PickChip(stringResource(R.string.own_kinds_care_watering), countsAsCode == CareKind.Watered.ordinal,
            { pick(CareKind.Watered) }, enabled)
        PickChip(stringResource(R.string.own_kinds_care_feed), countsAsCode == CareKind.Fertilised.ordinal,
            { pick(CareKind.Fertilised) }, enabled)
    }
    Hint(stringResource(R.string.own_kinds_care_counts_as_hint))
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = onHistory, enabled = enabled, role = Role.Switch, onValueChange = changeHistory),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.own_kinds_care_on_history), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = onHistory, onCheckedChange = null, enabled = enabled)
    }
}
