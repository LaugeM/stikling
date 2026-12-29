package app.stikling.measures

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.LeaveDialog
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordSpace
import app.stikling.ownkinds.*
import app.stikling.plantform.GuardForm
import app.stikling.propagations.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.PlaceSheet

internal fun newMeasureKindViewModelKey(space: RecordSpace) = "new-measure-kind|${space.owner.name}|${space.id}"

/** The sheet of Settings, Measurements for adding a kind, over the sheet the person measures in. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewMeasureKindSheet(space: RecordSpace, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val model: OwnKindsViewModel = viewModel(
        key = newMeasureKindViewModelKey(space),
        factory = OwnKindsViewModel.Factory,
    )
    val view by app.collectionView.collectAsStateWithLifecycle()
    val danish = stringResource(R.string.today_language) == "da"
    var name by rememberSaveable { mutableStateOf("") }
    var isLength by rememberSaveable { mutableStateOf(true) }
    var asking by rememberSaveable { mutableStateOf(false) }
    // What an earlier sheet ended as says nothing about this one
    var cleared by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!cleared) model.clearResult()
        cleared = true
    }
    LaunchedEffect(view) { if (view.space == space) model.load(view, danish) }
    val result = model.result
    // One that is there already has its box, so the sheet closes as the web's does
    val done = cleared && (result is OwnKindsResult.Saved || result is OwnKindsResult.AlreadyExists)
    LaunchedEffect(done) { if (done) close() }

    val changed = name.isNotEmpty() || !isLength
    GuardForm("new-measure-kind", space.id, makes = null, unsaved = !done && (changed || model.busy), photos = false,
        leave = close, saving = model.busy)
    PlaceSheet(stringResource(R.string.own_kinds_measure_sheet_add), onDismiss = close, changed = changed, saving = model.busy) {
        KindNameField(name, !model.busy) { name = it }
        MeasuredAs(isLength, !model.busy) { isLength = it }
        if (!done) MeasureResultMessage(result)
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainButton(stringResource(R.string.own_kinds_add), { model.addMeasure(view, name, isLength, danish) },
                enabled = !model.busy && name.isNotBlank() && view.space == space && model.data(space) != null)
            LinkButton(stringResource(R.string.cancel), !model.busy) { if (changed) asking = true else close() }
        }
    }
    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        close()
    }
}
