package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.RecordsPage
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.ownfields.FieldEdit
import app.stikling.ownfields.FieldOpening
import app.stikling.ownfields.FieldSheet
import app.stikling.ownfields.OwnFieldsViewModel
import app.stikling.rooms.LinkButton
import kotlin.uuid.Uuid

/** Draws the link that adds an own field, in the part of the form that holds the boxes of the others. */
internal val LocalOwnFieldOffer = compositionLocalOf<(@Composable () -> Unit)?> { null }

/**
 * Under the boxes of the person's own fields in the plant form: a link that opens the sheet for a new field, and puts
 * the field into the open form as soon as it is saved. The field is saved the way Settings saves one, and what is
 * typed on the plant stays.
 */
@Composable
internal fun OwnFieldAdd(ui: FormUi, form: FormView<PlantFormDraft>, active: ActiveRecords) {
    // Only an editor has fields of their own to add
    if (!form.canEdit) return
    val owner = active
    RecordsPage(owner) {
        val danish = ui.text.danish
        // Each collection has its own, so a save still running in one doesn't hold up another.
        val model: OwnFieldsViewModel = viewModel(key = "plant-form-fields|${owner.sheetOwner}", factory = OwnFieldsViewModel.Factory)
        LaunchedEffect(owner, danish) { model.load(owner, danish) }
        val catalog = model.catalog(owner)
        val witness = catalog?.witness.orEmpty()
        val base = LocalContext.current.noBackupFilesDir
        val keeper = remember(base, owner.person) { SheetCopy.folder(base, owner.person) }
        val saver = remember(keeper, owner.sheetOwner, owner.space) {
            Saver<FieldOpening?, ArrayList<String>>(save = { opening ->
                opening?.saved(owner.sheetOwner) { token, json -> SheetCopy(keeper, token).saveText("before", json) }
            }, restore = { saved ->
                FieldOpening.restore(saved, owner.sheetOwner, owner.space) { token, value ->
                    SheetCopy(keeper, token).readText("before", value)
                }
            })
        }
        var opening by rememberSaveable(owner.sheetOwner, stateSaver = saver) { mutableStateOf<FieldOpening?>(null) }
        fun close() {
            val done = model.outcome
            val token = opening?.token
            opening = null
            model.clear()
            // The field that was just added is in the form at once, ready to fill in
            if (done != null && done.error == null && done.edit is FieldEdit.Add && done.owner == owner && done.form == token) form.retry()
        }
        // A new field is checked against the fields there are, so the link waits until they are read.
        // While the plant is saved the form is about to close, and what is typed in the sheet would go with it
        LinkButton(stringResource(R.string.plant_form_add_own_field), {
            model.clear()
            opening = FieldOpening(Uuid.random().toString(), null, null, witness)
        }, enabled = catalog != null && !form.state.busy && !form.state.saved)
        val shown = opening ?: return@RecordsPage
        key(shown.token) {
            FieldSheet(model, owner, danish, shown, catalog, ::close) { }
        }
    }
}
