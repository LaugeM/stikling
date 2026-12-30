package app.stikling.ownfields

import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.RecordsPage
import app.stikling.rememberKeptListState
import app.stikling.StiklingApplication
import app.stikling.core.fields.FieldDescription
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.OwnFieldsPageRow
import app.stikling.core.storage.RawRecord
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.rooms.Message
import kotlin.uuid.Uuid

/** The route is guarded too: restoring a previously open editor must not expose another collection. */
@Composable
internal fun OwnFieldsScreen(collection: CollectionView, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val owner = sync.active?.takeIf { it.space == collection.space && it.canEdit }
    if (owner == null) {
        Box(Modifier.padding(horizontal = 16.dp)) { MoreBack(onBack) }
        return
    }
    RecordsPage(owner) {
        // Each collection has its own, so a save still running in one doesn't hold up another.
        val model: OwnFieldsViewModel = viewModel(key = "own-fields|${owner.sheetOwner}", factory = OwnFieldsViewModel.Factory)
        OwnFieldsPage(model, collection, owner, stringResource(R.string.today_language) == "da", onBack)
    }
}

@Composable
internal fun OwnFieldsPage(model: OwnFieldsViewModel, collection: CollectionView, owner: ActiveRecords,
                          danish: Boolean, onBack: () -> Unit) {
    if (!owner.canEdit || owner.space != collection.space) {
        Box(Modifier.padding(horizontal = 16.dp)) { MoreBack(onBack) }
        return
    }
    LaunchedEffect(collection, owner, danish) { model.load(owner, danish) }
    val catalog = model.catalog(owner)
    val rows = catalog?.rows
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
    var form by rememberSaveable(owner.sheetOwner, stateSaver = saver) { mutableStateOf<FieldOpening?>(null) }
    fun open(id: String?, source: RawRecord? = null) {
        model.clear()
        form = FieldOpening(Uuid.random().toString(), id, source, witness)
    }
    fun close() { form = null; model.clear() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 600.dp).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            state = rememberKeptListState(owner.space.id, ready = rows != null && !model.failed(owner)),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { MoreBack(onBack) }
            item { Title(stringResource(R.string.plant_form_fields)) }
            item { Muted(stringResource(R.string.own_fields_hint)) }
            when {
                model.failed(owner) -> item {
                    Message(stringResource(R.string.own_fields_screen_load_failed), true)
                    OutlineButton(stringResource(R.string.plants_retry), { model.load(owner, danish) })
                }
                rows == null -> item { CircularProgressIndicator(); Text(stringResource(R.string.own_kinds_loading)) }
                else -> {
                    if (rows.isEmpty()) item {
                        Panel {
                            Text(stringResource(R.string.own_fields_empty), style = MaterialTheme.typography.titleMedium)
                            Muted(stringResource(R.string.own_fields_empty_hint))
                        }
                    }
                    item {
                        PrimaryButton(stringResource(if (rows.isEmpty()) R.string.own_fields_add else R.string.own_fields_add_plus),
                            enabled = true, onClick = { open(null) })
                    }
                    if (rows.isNotEmpty()) item { Heading(stringResource(R.string.plant_form_fields)) }
                    items(rows, key = { it.id }) { row ->
                        val source = catalog?.records?.get(row.id)
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.own_fields_edit)) { open(row.id, source) }) {
                            Panel {
                                Text(row.name, style = MaterialTheme.typography.titleMedium)
                                Body(description(row))
                                Muted(if (row.uses == 0) stringResource(R.string.own_fields_on_none)
                                    else stringResource(R.string.own_fields_on, plantCount(row.uses)))
                            }
                        }
                    }
                }
            }
        }
    }
    form?.let { opening -> key(opening.token) {
        FieldSheet(model, owner, danish, opening, catalog, ::close) { record ->
            form = opening.renamed(record)
        }
    } }
}

@Composable
private fun MoreBack(onBack: () -> Unit) =
    BackButton(stringResource(LocalMenuLabel.current), onBack)

@Composable internal fun plantCount(n: Int) = pluralStringResource(R.plurals.rooms_plants, n, n)

@Composable internal fun kindText(kind: FieldKind) = stringResource(kindLabel(kind))

internal fun kindLabel(kind: FieldKind) = when (kind) {
    FieldKind.Text -> R.string.own_fields_kind_text
    FieldKind.Number -> R.string.own_fields_kind_number
    FieldKind.Date -> R.string.plant_actions_date
    FieldKind.Choice -> R.string.own_fields_kind_choice
}

@Composable private fun description(row: OwnFieldsPageRow) = when (row.description) {
    FieldDescription.Link -> stringResource(R.string.own_fields_kind_link)
    FieldDescription.ChoiceList -> stringResource(R.string.own_fields_choice_list, row.choices.joinToString(", "))
    FieldDescription.SeveralList -> stringResource(R.string.own_fields_several_list, row.choices.joinToString(", "))
    else -> kindText(row.kind)
}
