package app.stikling.tags

import app.stikling.LocalMenuLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.FormSheet
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.collectionName
import app.stikling.core.tags.TagMessage
import app.stikling.core.tags.TagPageRules
import app.stikling.plantform.GuardForm
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.rememberKeptListState
import kotlin.uuid.Uuid

/** Tags are names attached to plants, not the printable plant labels. */
@Composable
internal fun TagsScreen(collection: CollectionView, active: ActiveRecords, onBack: () -> Unit,
                        model: TagsViewModel = viewModel(key = "tags|${active.space.owner.name}|${active.space.id}", factory = TagsViewModel.Factory)) {
    val language = stringResource(R.string.today_language)
    LaunchedEffect(collection, active, language) { model.load(active, language) }
    val page = model.data(active)
    val busy = model.busy(active)
    var form by rememberSaveable(active.space.id) { mutableStateOf<String?>(null) }
    var opened by rememberSaveable(active.space.id) { mutableStateOf<String?>(null) }
    var targets by rememberSaveable(active.space.id) { mutableStateOf(arrayListOf<String>()) }
    var name by rememberSaveable(active.space.id) { mutableStateOf("") }
    var search by rememberSaveable(active.space.id) { mutableStateOf("") }
    var picked by rememberSaveable(active.space.id) { mutableStateOf(arrayListOf<String>()) }
    var ask by rememberSaveable(active.space.id) { mutableStateOf(false) }
    var receiptForm by rememberSaveable(active.space.id) { mutableStateOf<String?>(null) }
    fun close() { form = null; ask = false }
    fun start(tag: String?) {
        model.clear()
        receiptForm = null
        targets = ArrayList(tag?.let { page?.renameTargets(it) }.orEmpty())
        opened = tag
        name = tag.orEmpty()
        search = ""
        picked = arrayListOf()
        ask = false
        form = Uuid.random().toString()
    }
    val notice = model.notice(active, form ?: receiptForm)
    val list = rememberKeptListState(collection.space.id, ready = page != null && !model.failed(active))
    LaunchedEffect(form, notice) {
        if (form != null && notice is TagNotice.Saved) {
            receiptForm = form
            close()
            list.scrollToItem(0)
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("tags-page"), state = list, contentPadding = PaddingValues(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(line) { BackButton(stringResource(LocalMenuLabel.current), onBack, !busy) } }
        item { Row(line) { Title(stringResource(R.string.plant_form_tags)) } }
        if (!active.canEdit) {
            item {
                Text(stringResource(R.string.tags_cant_change_title))
                val sync by model.syncState.collectAsStateWithLifecycle()
                sync.memberships.firstOrNull { it.id == active.collectionId && !it.gone }?.let {
                    val name = collectionName(it)
                    Text(if (it.ownerName.isNullOrBlank()) stringResource(R.string.tags_cant_change_here_no_owner, name)
                        else stringResource(R.string.tags_cant_change_here, name, it.ownerName.orEmpty()))
                }
            }
        } else {
            if (notice is TagNotice.Saved && form == null) item { Announced(line) { Receipt(notice.receipt) } }
            if (model.failed(active)) {
                item { Announced { Text(stringResource(R.string.tags_read_failed)) } }
                item { OutlineButton(stringResource(R.string.photos_retry), { model.load(active, language) }) }
            }
            if (page != null) {
                item { Muted(stringResource(R.string.tags_rooms_tags_hint), line) }
                item { Row(line) { PrimaryButton(stringResource(R.string.plant_form_tag_new_label), !busy, { start(null) }) } }
                if (page.tags.isEmpty()) {
                    item { Text(stringResource(R.string.tags_rooms_tags_empty), line) }
                    item { Text(stringResource(R.string.tags_rooms_tags_empty_hint), line) }
                }
                items(page.tags, key = { "tag:" + it.name }) { tag ->
                    val label = stringResource(R.string.tags_rename_named, tag.name)
                    Row(line) { Panel { FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Heading(tag.name, Modifier)
                            Muted(pluralStringResource(R.plurals.ci_plants, tag.plants, tag.plants))
                        }
                        OutlineButton(stringResource(R.string.rooms_rename), { start(tag.name) },
                            Modifier.semantics { contentDescription = label }, enabled = !busy)
                    } } }
                }
            } else if (!model.failed(active)) item { Text(stringResource(R.string.tags_loading)) }
        }
    }

    val id = form ?: return
    if (!active.canEdit) return
    val dirty = name != opened.orEmpty() || picked.isNotEmpty()
    val missing = if (page == null) emptyList() else picked.filter { p -> page.activePlants.none { it.id == p } }
    val gone = opened?.let { old -> page?.tags?.none { TagPageRules.same(old, it.name) } } == true
    val savingAllowed = page != null && !gone && missing.isEmpty() && !model.failed(active) &&
        if (opened == null) TagPageRules.canAdd(busy, name, picked.toSet()) else TagPageRules.canRename(busy, name)
    GuardForm("tags-" + id, collection.space.id, makes = null, unsaved = dirty || busy,
        photos = false, leave = ::close, saving = busy)
    FormSheet(close = ::close, changed = dirty, saving = busy) {
        val focus = remember(id) { FocusRequester() }
        var focusedOnce by rememberSaveable(id) { mutableStateOf(false) }
        val title = opened?.let { stringResource(R.string.rooms_new_name, it) } ?: stringResource(R.string.plant_form_tag_new_label)
        val choices = page?.matchingPlants(search).orEmpty()
        LazyColumn(line.imePadding().testTag("tags-form"), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Heading(title)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    enabled = !busy, label = { Text(if (opened == null) stringResource(R.string.tags_rooms_tag_label) else title) },
                    placeholder = if (opened == null) ({ Text(stringResource(R.string.tags_rooms_tag_placeholder)) }) else null)
                LaunchedEffect(id) {
                    if (!focusedOnce) { focusedOnce = true; focus.requestFocus() }
                }
            }
            if (opened == null && page != null) {
                item { Heading(stringResource(R.string.tags_rooms_put_it_on)) }
                if (page.showSearch) item {
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                        label = { Text(stringResource(R.string.plants_search)) })
                }
                if (choices.isEmpty()) item {
                    Text(stringResource(if (page.activePlants.isEmpty()) R.string.tags_rooms_no_plants_to_tag else R.string.tags_rooms_no_plant_matches))
                }
                items(choices, key = { "plant:" + it.id }) { plant ->
                    val checked = plant.id in picked
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(checked, enabled = !busy, role = Role.Checkbox) { on ->
                            picked = ArrayList(if (on) (picked + plant.id).distinct() else picked - plant.id)
                        }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, enabled = !busy)
                        Text(plant.name, Modifier.padding(start = 12.dp))
                    }
                }
            } else if (opened != null && active.login != null) item { Text(stringResource(R.string.tags_public_note)) }
            item {
                Announced { when {
                    gone || missing.isNotEmpty() || notice == TagNotice.Gone -> Text(stringResource(R.string.tags_selection_gone))
                    model.failed(active) -> Text(stringResource(R.string.tags_read_failed))
                    notice is TagNotice.Changed -> Text(stringResource(R.string.tags_changed, notice.spelling))
                    notice == TagNotice.Failed -> Text(stringResource(R.string.away_edit_save_failed))
                } }
            }
            if (missing.isNotEmpty()) item {
                OutlineButton(stringResource(R.string.tags_unselect_missing), { picked = ArrayList(picked - missing.toSet()); model.clear() }, enabled = !busy)
            }
            if (model.failed(active)) item { OutlineButton(stringResource(R.string.photos_retry), { model.load(active, language) }) }
            item {
                val changed = notice as? TagNotice.Changed
                OutlineButton(stringResource(if (changed == null) R.string.away_save else R.string.tags_rename_anyway), {
                    model.save(active, id, opened, name, picked.toSet(), language, changed?.targets ?: targets)
                }, Modifier.fillMaxWidth(), enabled = savingAllowed)
            }
            item { OutlineButton(stringResource(R.string.plant_actions_cancel), { if (dirty) ask = true else close() },
                Modifier.fillMaxWidth(), enabled = !busy) }
        }
    }
    if (ask && !busy) LeaveDialog(stay = { ask = false }, leave = ::close)
}

private val line = Modifier.widthIn(max = 600.dp).fillMaxWidth()

@Composable
private fun Heading(label: String, modifier: Modifier = line) {
    Text(label, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Receipt(result: TagReceipt) {
    if (result.pageFailed) Text(stringResource(R.string.tags_public_failed))
    val plants = pluralStringResource(R.plurals.ci_plants, result.count, result.count)
    Text(when (result.message) {
        TagMessage.Already -> stringResource(R.string.tags_rooms_tag_already, plants, result.name)
        TagMessage.Added -> stringResource(R.string.tags_rooms_tagged, plants)
        TagMessage.Unchanged -> stringResource(R.string.tags_rooms_tag_nothing_changed, result.name)
        TagMessage.Merged -> stringResource(R.string.tags_rooms_tag_merged, plants, result.name)
        TagMessage.Renamed -> stringResource(R.string.tags_rooms_tag_renamed, result.name, plants)
    })
}
