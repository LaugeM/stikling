package app.stikling.account

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.Announced
import app.stikling.OutlineButton
import app.stikling.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface DownloadState {
    data object Ready : DownloadState
    data object Choosing : DownloadState
    data object Writing : DownloadState
    data class Written(val receipt: AccountZipReceipt) : DownloadState
    data class Failed(val message: Int) : DownloadState
}

/** Rotation can keep the live operation. A new process intentionally starts idle: a stale picker
 * result must never authorize the new process to download the data of whoever is signed in now. */
private class AccountDownloadModel(private val save: suspend (Uri) -> AccountZipReceipt) : ViewModel() {
    var state by mutableStateOf<DownloadState>(DownloadState.Ready)
        private set

    fun choose(): Boolean {
        if (state == DownloadState.Choosing || state == DownloadState.Writing) return false
        state = DownloadState.Choosing
        return true
    }

    fun noPicker() { state = DownloadState.Failed(R.string.account_export_folder_failed) }

    fun picked(folder: Uri?) {
        if (state != DownloadState.Choosing) return
        if (folder == null) {
            state = DownloadState.Ready
            return
        }
        state = DownloadState.Writing
        viewModelScope.launch {
            var result: DownloadState = DownloadState.Ready
            try {
                result = DownloadState.Written(withContext(Dispatchers.IO) { save(folder) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: CannotSaveAccountData) {
                result = DownloadState.Failed(R.string.account_export_folder_failed)
            } catch (_: Exception) {
                result = DownloadState.Failed(R.string.account_export_failed)
            } finally {
                state = result
            }
        }
    }

    /** The folder chooser can't answer a page that is gone. A download goes on, so looking at the plants
     * while many photos are fetched doesn't throw the file away. It stops by itself when the login changes. */
    fun left() {
        if (state == DownloadState.Choosing) state = DownloadState.Ready
    }
}

@Composable
internal fun AccountDataControl(login: Login, accountBusy: Boolean, save: suspend (Uri) -> AccountZipReceipt) {
    // This is a whole-account request, not tied to any collection or its role.
    val model: AccountDownloadModel = viewModel(key = "account-data-${System.identityHashCode(login)}") {
        AccountDownloadModel(save)
    }
    val activity = LocalActivity.current
    DisposableEffect(model, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) model.left() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::picked)
    val state = model.state
    Text(stringResource(R.string.account_export_heading), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium)
    OutlineButton(stringResource(R.string.account_export_download), enabled =
        !accountBusy && state != DownloadState.Choosing && state != DownloadState.Writing, onClick = {
        if (model.choose()) try { picker.launch(null) } catch (_: Exception) { model.noPicker() }
    })
    Announced {
        val message = when (state) {
            DownloadState.Writing -> stringResource(R.string.account_export_preparing)
            is DownloadState.Written -> when (val receipt = state.receipt) {
                is AccountZipReceipt.Confirmed -> stringResource(R.string.account_export_saved, receipt.name)
                AccountZipReceipt.CheckFolder -> stringResource(R.string.account_export_check_folder)
            }
            is DownloadState.Failed -> stringResource(state.message)
            else -> stringResource(R.string.account_export_hint)
        }
        Text(message, style = MaterialTheme.typography.bodyMedium, color =
            if (state is DownloadState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(stringResource(R.string.account_export_profile_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
