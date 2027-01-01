package app.stikling.imports

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.imports.ImportKind

/** After a completed import, "Go to Plants/Propagations" opens the selected list, not the
 * source tab or Backup. The ordinary Back button still goes to its actual starting page. */
internal val LocalImportList = androidx.compose.runtime.compositionLocalOf<((ImportKind, () -> Unit) -> Unit)?> { null }

@Composable
internal fun ImportKindChoice(kind: ImportKind, enabled: Boolean, select: (ImportKind) -> Unit) {
    // Vertical rows leave room at 200%; selection and name are one accessible control.
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        Text(stringResource(R.string.r22_import_kind), Modifier.semantics { heading() })
        listOf(ImportKind.Plants to R.string.r22_import_plants, ImportKind.Propagations to R.string.r22_import_cuttings)
            .forEach { (entry, label) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(kind == entry, enabled = enabled, role = Role.RadioButton) { select(entry) },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = kind == entry, onClick = null, enabled = enabled)
                    Text(stringResource(label))
                }
            }
    }
}
