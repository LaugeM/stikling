package app.stikling

import app.stikling.core.tour.TourStop
import app.stikling.tour.tourMark
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

@Composable
internal fun CollectionSwitcher(members: List<Membership>, selected: String, onPick: (String) -> Unit) {
    Text(
        stringResource(R.string.backup_collection), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
    )
    Column(Modifier.selectableGroup()) {
        for (member in members) {
            val current = member.id == selected
            val role = when {
                member.isOwner -> R.string.backup_owner
                member.role == CollectionRole.Helper -> R.string.backup_helper
                member.role == CollectionRole.Viewer -> R.string.backup_viewer
                member.managesPeople -> R.string.backup_manager
                else -> R.string.backup_editor
            }
            ListItem(
                modifier = Modifier.selectable(current, role = Role.RadioButton) { onPick(member.id) },
                leadingContent = { RadioButton(selected = current, onClick = null) },
                supportingContent = { Text(stringResource(role)) },
            ) { Text(collectionName(member)) }
        }
    }
}

@Composable
private fun date(day: LocalDate): String = day.toJavaLocalDate().format(
    displayFormats.fullDate(LocalConfiguration.current.locales[0]),
)

@Composable
private fun lastBackup(day: LocalDate?) = if (day == null) stringResource(R.string.backup_none)
    else stringResource(R.string.backup_last, date(day))

@Composable
internal fun BackupRow(day: LocalDate?, open: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(role = Role.Button, onClick = open),
        supportingContent = { Text(lastBackup(day)) },
    ) { Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.titleMedium) }
}

@Composable
internal fun BackupSettings(app: StiklingApplication, active: ActiveRecords, name: String?, onBack: () -> Unit, importPlants: () -> Unit) {
    val model = viewModel<BackupViewModel>(key = "backup-${active.space.id}-${active.hashCode()}") {
        BackupViewModel(app, active)
    }
    val activity = LocalActivity.current
    DisposableEffect(model) {
        onDispose { if (activity?.isChangingConfigurations != true) model.cancel() }
    }
    val state by model.state.collectAsStateWithLifecycle()
    val options by model.choices.options.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.chooseFolder(uri)
    }
    var gone by rememberSaveable { mutableStateOf(true) }
    var references by rememberSaveable { mutableStateOf(true) }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), model::picked)
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), model::picked)
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::picked)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::read)
    LaunchedEffect(state) {
        val destination = state as? BackupState.Destination ?: return@LaunchedEffect
        if (!destination.launched) {
            destination.launched = true
            try {
                when {
                    destination.names.size > 1 -> tree.launch(null)
                    destination.names.single().endsWith(".csv") -> csv.launch(destination.names.single())
                    else -> create.launch(destination.names.single())
                }
            } catch (_: Exception) {
                model.pickerFailed()
            }
        }
    }
    SettingsPage {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.backup_title)
        if (name != null) Text(name, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(if (active.login == null) R.string.backup_intro_local else R.string.backup_intro))
        Text(lastBackup(app.backupDays.read(active.space)), color = MaterialTheme.colorScheme.onSurfaceVariant)
        // What is going on and how it ended, in one place that stays, so each change is read out
        Announced {
            when (val current = state) {
                is BackupState.Idle -> current.outcome?.let { Outcome(it) }
                is BackupState.Destination -> Text(stringResource(
                    if (current.fallback) R.string.backup_folder_fallback else R.string.backup_saving))
                is BackupState.Busy -> if (current.message == R.string.archive_gathering)
                    Text(stringResource(current.message, current.done, current.total))
                else Text(stringResource(current.message))
                is BackupState.Confirm, is BackupState.SafetyChoice -> Unit
            }
        }
        when (val current = state) {
            is BackupState.Idle -> {
                BackupCheck(R.string.backup_readable, options.readable) { model.choices.set(it, options.small) }
                BackupCheck(R.string.backup_small, options.small) { model.choices.set(options.readable, it) }
                if (options.small) Text(stringResource(R.string.backup_small_warning))
                options.name?.let { Text(stringResource(R.string.backup_folder_name, it)) }
                Button(onClick = { model.make(BackupPages(resources)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.backup_make))
                }
                if (active.canEdit) {
                    OutlineButton(
                        onClick = {
                            try {
                                open.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                            } catch (_: Exception) {
                                model.pickerFailed()
                            }
                        },
                        shape = ButtonDefaults.outlinedShape,
                    ) { Text(stringResource(R.string.backup_restore)) }
                    Text(stringResource(R.string.backup_parts), style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = {
                    try { choose.launch(options.folder) } catch (_: Exception) { model.folderFailed() }
                }) { Text(stringResource(if (options.folder == null) R.string.backup_choose else R.string.backup_change)) }
                if (options.folder != null) TextButton(onClick = { model.chooseFolder(null) }) {
                    Text(stringResource(R.string.backup_stop))
                }
                ArchiveControls(app, active, gone, references, { gone = it }, { references = it }) {
                    model.export(Export.Photos, gone, references)
                }
                Column(Modifier.tourMark(TourStop.Data), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsTitle(R.string.backup_spreadsheets)
                    Text(stringResource(R.string.backup_csv_intro))
                    OutlineButton(onClick = { model.export(Export.Plants) }) { Text(stringResource(R.string.backup_plants_csv)) }
                    OutlineButton(onClick = { model.export(Export.Propagations) }) { Text(stringResource(R.string.backup_prop_csv)) }
                    if (active.canEdit) OutlineButton(onClick = importPlants) { Text(stringResource(R.string.backup_import)) }
                }
                val view by app.collectionView.collectAsStateWithLifecycle()
                StorageEstimate(app, view.revision)
            }
            is BackupState.Confirm -> RestoreConfirmation(
                current.summary, name, onConfirm = { current.confirmed.complete(Unit) }, onDismiss = model::cancel,
            )
            is BackupState.SafetyChoice -> RestoreSafetyChoice(
                retry = { current.retry.complete(true) }, skip = { current.retry.complete(false) }, cancel = model::cancel,
            )
            is BackupState.Destination -> Unit
            is BackupState.Busy -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = model::cancel) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}

@Composable
internal fun Outcome(outcome: BackupOutcome) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (outcome.message != R.string.backup_archive_saved) Text(stringResource(outcome.message))
        if (outcome.added > 0 || outcome.skipped > 0) {
            Text(stringResource(R.string.backup_archive_saved, outcome.added, outcome.skipped))
        }
        if (outcome.photos > 0) {
            Text(pluralStringResource(R.plurals.backup_photos_left_out, outcome.photos, outcome.photos))
        }
        if (outcome.files > 0) {
            Text(pluralStringResource(R.plurals.backup_files_left_out, outcome.files, outcome.files))
        }
        if (outcome.unknown) Text(stringResource(R.string.backup_unknown))
        if (outcome.unchecked) Text(stringResource(R.string.backup_export_unchecked))
    }
}

@Composable
internal fun RestoreConfirmation(summary: BackupSummary, name: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.backup_restore),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (name != null) Text(stringResource(R.string.backup_target, name), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.backup_date, date(summary.day)))
                Text(stringResource(R.string.backup_counts, summary.plants, summary.propagations, summary.photos, summary.files))
                Text(stringResource(R.string.backup_explain))
                if (summary.saveFirst) Text(stringResource(R.string.backup_plan))
                if (summary.noOriginals) Text(stringResource(R.string.backup_no_originals))
                if (summary.unknown) Text(stringResource(R.string.backup_unknown))
            }
        },
        confirmButton = { Button(onClick = onConfirm) { Text(stringResource(R.string.backup_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun BackupCheck(label: Int, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        leadingContent = { Checkbox(checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(stringResource(label)) }
}
