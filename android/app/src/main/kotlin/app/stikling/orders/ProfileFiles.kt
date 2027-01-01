package app.stikling.orders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.moving.FileSubject
import app.stikling.edits.sheetOwner
import app.stikling.plants.MenuRow

/** Keep pickers and rename drafts outside the scrolling card. A result always belongs to this visit and subject. */
internal class ProfileFiles(
    val card: @Composable () -> Unit,
    val add: (() -> Unit)?,
)

internal val LocalProfileFiles = staticCompositionLocalOf<ProfileFiles?> { null }

private class ProfileFilesViewModel(app: StiklingApplication, active: ActiveRecords, language: String, type: FileSubject) : ViewModel() {
    val files = AttachmentModel(app, active, language, type, viewModelScope)
}

@Composable
internal fun rememberProfileFiles(app: StiklingApplication, active: ActiveRecords?, type: FileSubject, id: String?,
    revision: Long): ProfileFiles? {
    if (active == null || id == null) return null
    val language = stringResource(R.string.today_language)
    return key(active.sheetOwner, type, id) {
        val holder: ProfileFilesViewModel = viewModel(
            key = "profile-files|${active.space.id}|${active.sheetOwner}|${active.hashCode()}|$type|$id|$language",
            factory = viewModelFactory { initializer { ProfileFilesViewModel(app, active, language, type) } },
        )
        val model = holder.files
        val copy = rememberOrderFileSave(model, id)
        val picker = rememberAddPicker(model, id)
        var renaming by rememberSaveable(model.fileOwner, id, stateSaver = renameFileSaver) { mutableStateOf(null) }
        renaming?.takeIf { active.canEdit && it.owner == model.fileOwner && it.order == id }?.let { form ->
            key(form.form) { RenameFileSheet(model, form, change = { renaming = form.copy(draft = it) }) { renaming = null } }
        }
        ProfileFiles(card = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OrderAttachments(model, id, active.canEdit, revision, copy, picker) { file ->
                    renaming = RenameFile.open(model.fileOwner, id, file)
                }
            }
        }, add = picker.takeIf { active.canEdit && !copy.busy && model.addingTo == null })
    }
}

@Composable
internal fun ProfileFileMenu(files: ProfileFiles?, close: () -> Unit) {
    val add = files?.add ?: return
    MenuRow(R.drawable.ic_save_file, stringResource(R.string.order_file_add),
        stringResource(R.string.profile_files_hint), true) { close(); add() }
}
