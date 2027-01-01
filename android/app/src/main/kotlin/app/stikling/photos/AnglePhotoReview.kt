package app.stikling.photos

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.stikling.R
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import app.stikling.plantform.WaitingPhotoTile

@Composable
internal fun ProfileAngleMenuItem(onClick: () -> Unit) {
    DropdownMenuItem(text = {
        Column {
            Text(stringResource(R.string.profile_angle_title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.profile_angle_hint), style = MaterialTheme.typography.bodySmall)
        }
    }, onClick = onClick)
}

/** The preview edits only the existing inbox draft. Confirming, not releasing the shutter, writes the history. */
@Composable
internal fun AnglePhotoReview(
    choices: PhotoChoices, files: List<WaitingPhoto>, busy: Boolean, loaded: Boolean,
    readFailed: Boolean, allowed: Boolean, canRemove: Boolean, measurements: @Composable () -> Unit, retryImport: (() -> Unit)?,
    missing: List<MissingPhotos>, onMissingSeen: (List<MissingPhotos>) -> Unit,
    keepOriginal: (() -> Unit)?, reload: () -> Unit, canSave: Boolean, captured: PhotoResult?, failedWithoutReceipt: Boolean, saved: PhotoResult?, remove: (WaitingPhoto) -> Unit,
    retry: (() -> Unit)?, save: () -> Unit, discard: (confirmedReadFailure: Boolean) -> Unit,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    fun leave() {
        if (!busy) {
            if (files.isEmpty() && !choices.any && loaded && retryImport == null) discard(false) else confirm = true
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.plant_form_leave_title)) },
            text = if (readFailed || files.any { it.taken }) ({ Text(stringResource(R.string.photos_discard_taken)) }) else null,
            confirmButton = { TextButton({ discard(readFailed) }, enabled = !busy) { Text(stringResource(R.string.photos_discard)) } },
            dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.viewer_cancel)) } })
        return
    }
    // Give the form one width. Measuring the date row at both the platform dialog's
    // preferred width and its final width can keep changing where the row wraps.
    AlertDialog(onDismissRequest = ::leave,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth().fillMaxHeight(0.9f),
        title = { Text(stringResource(R.string.photos_add_one), Modifier.focusable()) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (readFailed) {
                    Text(stringResource(R.string.photos_read_failed))
                    TextButton(reload, enabled = !busy) { Text(stringResource(R.string.photos_retry)) }
                } else if (!loaded || busy) Text(stringResource(if (busy) R.string.photos_adding else R.string.photos_loading))
                for (file in files) key(file.id) {
                    WaitingPhotoTile(file, enabled = loaded && !busy && allowed && canRemove, remove = { remove(file) }, alt = R.string.prop_tl_kind_photo)
                }
                NoteAndDay(files, choices, busy || !allowed, Clock.System.now(), TimeZone.currentSystemDefault())
                measurements()
                if (!allowed) Text(stringResource(R.string.photos_not_allowed, stringResource(R.string.photos_this_collection)))
                MissingPhotosLine(missing, waitingHere = true, onSeen = onMissingSeen)
                retryImport?.let {
                    Text(stringResource(R.string.photos_missing_again))
                    TextButton(it, enabled = !busy && allowed) { Text(stringResource(R.string.photos_retry)) }
                }
                keepOriginal?.let {
                    TextButton(it, enabled = !busy && allowed) { Text(stringResource(R.string.profile_angle_keep_original)) }
                }
                retry?.let { TextButton(it, enabled = !busy) { Text(stringResource(R.string.profile_angle_retake)) } }
                if (failedWithoutReceipt) app.stikling.Announced { Text(stringResource(R.string.round_camera_save_failed)) }
                captured?.let { PhotoResultLines(it, null, null, false) }
                saved?.takeIf { it.failure != null || it.problems.isNotEmpty() }?.let { PhotoResultLines(it, null, null, false) }
            }
        },
        confirmButton = {
            Button(save, enabled = canSave) {
                val count = files.size
                Text(pluralStringResource(R.plurals.photos_add, count, count))
            }
        },
        dismissButton = { TextButton(::leave, enabled = !busy) { Text(stringResource(R.string.viewer_cancel)) } })
}
