package app.stikling

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * A sheet from the bottom for things that are typed or picked. Back closes the keyboard before the sheet. When
 * something is [changed], Back and a tap beside the sheet ask before they [close] it, as the forms do. A swipe does
 * nothing then. It stays while [saving], so a failure is seen.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FormSheet(
    close: () -> Unit, changed: Boolean = false, saving: Boolean = false,
    dragHandle: @Composable () -> Unit = { BottomSheetDefaults.DragHandle() },
    /** Handed in by a sheet whose own button asks too, so there is only ever one question. */
    question: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    /** The question says that photos go too. */
    photos: Boolean = false,
    /** A sheet that waits for incoming data owns Back from its first frame, even before it is dirty. */
    requestBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var asking by question
    // What was changed can be saved or taken away while it is asked
    // A caller that owns Back resolves its outstanding request when incoming data changes.
    LaunchedEffect(changed) { if (!changed && requestBack == null) asking = false }
    val asks by rememberUpdatedState(changed && !saving)
    val stays by rememberUpdatedState(saving)
    val mayMove = remember {
        { to: SheetValue ->
            val closing = to == SheetValue.Hidden
            if (closing && asks) asking = true
            !closing || !asks && !stays
        }
    }
    ModalBottomSheet(
        onDismissRequest = requestBack ?: close,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = requestBack == null),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = mayMove),
        sheetGesturesEnabled = !changed && !saving,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = dragHandle,
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        val typing = WindowInsets.isImeVisible
        BackHandler(enabled = typing || asks || requestBack != null) {
            if (typing) keyboard?.hide() else if (requestBack != null) requestBack() else asking = true
        }
        content()
    }
    if (asking && changed) LeaveDialog(photos, stay = { asking = false }) {
        asking = false
        close()
    }
}

/** Asks before what was changed on a form is dropped. */
@Composable
internal fun LeaveDialog(
    photos: Boolean = false,
    /** How many forms it is about, when it isn't just the one on screen. */
    elsewhere: Int = 0,
    stay: () -> Unit, leave: () -> Unit,
) = AlertDialog(
    onDismissRequest = stay, containerColor = MaterialTheme.colorScheme.surface,
    title = { Text(stringResource(R.string.plant_form_leave_title), style = MaterialTheme.typography.titleLarge) },
    text = {
        val what = if (elsewhere == 0) stringResource(R.string.plant_form_leave_text)
            else pluralStringResource(R.plurals.plant_form_leave_elsewhere, elsewhere, elsewhere)
        val also = if (elsewhere == 0) R.string.plant_form_leave_photos else R.string.plant_form_leave_elsewhere_photos
        Text(listOfNotNull(what, if (photos) stringResource(also) else null).joinToString(" "))
    },
    confirmButton = {
        TextButton(leave, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text(stringResource(R.string.plant_form_leave_yes))
        }
    },
    dismissButton = { TextButton(stay) { Text(stringResource(R.string.plant_form_leave_no)) } },
)
