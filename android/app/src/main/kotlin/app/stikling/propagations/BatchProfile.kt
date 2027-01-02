package app.stikling.propagations

import app.stikling.core.propagations.batchWaterFacts
import app.stikling.core.tour.TourStop
import app.stikling.tour.tourMark
import app.stikling.mentions.*

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.FormSheet
import app.stikling.labels.labelsPage
import androidx.compose.ui.semantics.stateDescription
import app.stikling.R
import app.stikling.guides.CuttingGuideLink
import app.stikling.core.shelves.ShelfHistoryRow
import app.stikling.core.shelves.mergeShelfHistory
import app.stikling.shelves.HistoryShelfRow
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.model.TimelineEvent
import app.stikling.core.plants.PlantPicture
import app.stikling.core.propagations.*
import app.stikling.growing.GrowingSheets
import app.stikling.growing.LeafCard
import app.stikling.growing.rememberGrowing
import app.stikling.measures.measureLine
import app.stikling.plants.ProfileGenerationLine
import app.stikling.plants.ControlShape
import app.stikling.plants.EntryMenu
import app.stikling.plants.HistoryTarget
import app.stikling.plants.rememberHistoryJump
import app.stikling.plants.PhotoViewer
import app.stikling.plants.ReferencePhotos
import app.stikling.promises.PromisesCard
import app.stikling.promises.PromisesSheets
import app.stikling.promises.rememberPromises

/** What the person may do on a profile, and the line about what was just done. */
internal class ProfileActions(
    val canLog: Boolean,
    val canEdit: Boolean,
    val notice: Notice?,
    val open: (SheetKind) -> Unit,
    val openPlant: (String) -> Unit,
    val dismissNotice: () -> Unit,
    val addPhoto: @Composable () -> Unit = {},
    /** What the menu behind the three dots has marked, and how its last save went. */
    val doing: BatchDoing? = null,
    /** Behind the three dots on an entry of the history that the person may change. */
    val correct: (BatchEntry) -> Unit = {},
    val delete: (BatchEntry) -> Unit = {},
    val breeding: @Composable () -> Unit = {},
    val onMap: ((String) -> Unit)? = null,
    val openShelf: (String) -> Unit = {},
    val openPage: (String) -> Unit = {},
    val editWater: (() -> Unit)? = null,
    /** Opens the offer to send whoever got a unit its history. Shown once a unit was given away. */
    val openPassOn: (() -> Unit)? = null,
    val editMilestone: ((CuttingProfileField) -> Unit)? = null,
    val dismissMade: (() -> Unit)? = null,
)

@Composable
internal fun BatchProfile(
    batch: Batch, history: BatchHistory, text: PropagationText, photos: LocalPhotos, actions: ProfileActions,
    list: LazyListState = rememberLazyListState(), growth: (@Composable ((String) -> Unit) -> Unit)? = null,
    /** A photo to open full screen once the profile is read, from All photos. Nothing happens if it isn't on it. */
    openPhoto: String? = null,
    files: app.stikling.orders.ProfileFiles? = null,
    rooting: @Composable () -> Unit = {},
) = Column(Modifier.fillMaxSize()) {
    val mentionedIn = mentionedInRows()
    val latest = remember(history) { history.entries.firstOrNull { it.kind == TimelineKind.Note && it.text != null } }
    val otherEntries = remember(history) { history.entries.filterNot { it == latest } }
    val rows = remember(otherEntries, history.shelfPhotos) { mergeShelfHistory(otherEntries, history.shelfPhotos) { it.occurred } }
    fun rowKey(row: ShelfHistoryRow<BatchEntry>): String = when (row) {
        is ShelfHistoryRow.Written -> row.entry.id
        is ShelfHistoryRow.Shelf -> "shelf:" + row.shot.id
    }
    val details = remember(batch, text) { text.details(batch) }
    var detailsOpen by rememberSaveable(batch.id) { mutableStateOf(true) }
    var childrenOpen by rememberSaveable(batch.id) { mutableStateOf(false) }
    if (childrenOpen && batch.propagation.isActive && history.children.isNotEmpty()) {
        FormSheet({ childrenOpen = false }) {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                item { Section(R.string.batch_plants) }
                items(history.children, key = { it.id }) { child ->
                    BatchChildLink(child, false) { id -> childrenOpen = false; actions.openPlant(id) }
                }
            }
        }
    }
    // The curve keeps its place while it is read again, so a saved scroll position still points at the same day
    var hadGrowth by rememberSaveable(batch.id) { mutableStateOf(false) }
    LaunchedEffect(growth != null) { if (growth != null) hadGrowth = true }
    val (selectedEntry, historyJump) = rememberHistoryJump(batch.id)
    // Bring a new notice into view once. This state returns with the profile's saved list position,
    // so covering the diary with another page (or turning the phone there) does not jump to it again.
    var shownNoticeId by rememberSaveable(batch.id) { mutableStateOf<String?>(null) }
    val notice = actions.notice
    LaunchedEffect(notice?.id) {
        if (notice != null && notice.id != shownNoticeId) {
            list.scrollToItem(0)
            shownNoticeId = notice.id
        }
    }
    // Outside the list, so a sheet stays when the card scrolls away
    val promises = rememberPromises(PromiseOf.Propagation, batch.id, asksCount = true, showWhenEmpty = true)
    PromisesSheets(promises)
    val growing = rememberGrowing(SubjectType.Propagation, batch.id)
    GrowingSheets(growing)
    val identify = if (actions.canEdit && batch.propagation.isActive) {
        app.stikling.identify.profileIdentification(batch.propagation, batch.parentId)
    } else null
    val references = remember(batch) { batch.references.map { PlantPicture(it.id, it.takenAt, it.description, it.crop) } }
    val pictures = remember(batch) { batch.photos.map { PlantPicture(it.id, it.takenAt, it.description, it.crop) } }
    val picturesById = remember(pictures) { pictures.associateBy { it.id } }
    val reference = stringResource(R.string.prop_reference)
    var viewer by rememberSaveable { mutableStateOf<String?>(null) }
    // A photo asked for from All photos opens once the profile is read, and not again once it is closed,
    // so a closed viewer stays closed through a turn of the phone
    var photoOpened by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openPhoto) {
        val wanted = openPhoto ?: return@LaunchedEffect
        if (photoOpened == wanted) return@LaunchedEffect
        photoOpened = wanted
        // As on the web, nothing happens when the photo isn't on this page
        if (pictures.any { it.id == wanted } || references.any { it.id == wanted }) viewer = wanted
    }
    viewer?.let { id ->
        // It closes itself when the photo is gone, unless something was being written about it
        val others = references.any { it.id == id }
        val row = if (others) references else pictures
        PhotoViewer(row, id, batch.displayName, text.diary, photos.pages, reference.takeIf { others },
            owner = app.stikling.core.storage.RecordKey(photos.pages.space, "propagations", batch.id), onPage = { viewer = it }) { viewer = null }
    }
    @Composable fun historyEntry(entry: BatchEntry, modifier: Modifier) {
        Column(modifier) {
            Entry(entry, text, actions, Modifier.fillMaxWidth())
            if (entry.pictureIds.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(entry.pictureIds, key = { it }) { id ->
                    picturesById[id]?.let { photo ->
                        photos.pages.Show(photo, batch.displayName, Modifier.size(80.dp)) { viewer = id }
                    }
                }
            }
        }
    }
    LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        actions.dismissMade?.let { dismiss ->
            item(key = "created-receipt") {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.cutting_made_saved), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        LinkButton(stringResource(R.string.cutting_made_label)) { actions.openPage(labelsPage(cuttings = batch.id)) }
                        TextButton(dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cutting_made_close)) }
                    }
                }
            }
        }
        actions.notice?.let { item(key = "notice") { NoticeCard(it, actions) } }
        if (batch.cover != null) item { Gallery(batch, photos, text) { viewer = it } }
        item {
            Column {
                Identity(batch, text, Modifier.fillMaxWidth(), compact = false)
                BatchOutcome(batch, history.profile, actions)
                if (batch.propagation.isActive && history.children.isNotEmpty()) {
                    val n = history.children.size
                    LinkButton(stringResource(if (n == 1) R.string.cutting_children_one else R.string.cutting_children_many, n)) {
                        childrenOpen = true
                    }
                }
                if (batch.propagation.isActive) {
                    val water = history.care.firstOrNull { it.kind == PropagationCareKind.Watered }
                    val change = history.care.firstOrNull { it.kind == PropagationCareKind.ChangedWater }
                    val last = if (water != null && (change == null || water.day >= change.day)) water else change
                    last?.let { Text(stringResource(if (it.kind == PropagationCareKind.Watered)
                        R.string.cutting_last_water else R.string.cutting_last_change, text.diary.ago(it.day, batch.today))) }
                }
                ProfileGenerationLine(history.generation)
                app.stikling.plants.CollectorFact(history.origin)
                identify?.invoke()
                if (batch.propagation.givenAwayCount > 0) actions.openPassOn?.let { passOn ->
                    LinkButton(stringResource(R.string.pass_on_send), onClick = passOn)
                }
                rooting()
            }
        }
        actions.doing?.takeIf { it.hasMarks }?.let { item(key = "marks") { BatchMarks(it) } }
        if (actions.canLog) item { actions.addPhoto() }
        history.failedComparison?.takeIf { it.batchId == batch.id && batch.stage == PropagationStage.Failed }?.let {
            item(key = "failed-comparison") { FailedBatchPanel(it, text) }
        }
        batch.notes?.let { item { Text(it) } }
        mentionedIn()
        if (references.isNotEmpty()) item(key = "references") {
            ReferencePhotos(references, reference, batch.displayName, photos.pages) { viewer = it }
        }
        if (growth != null || hadGrowth) item(key = "batch-growth") {
            growth?.invoke { id ->
                val base = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "batch-growth" }?.index
                val offset = batchGrowthTarget(id, latest?.id, rows.map(::rowKey))
                if (base != null && offset != null) historyJump.to(id) { list.scrollToItem(base + offset) }
            }
        }
        if (latest != null) item {
            Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                HistoryTarget(latest.id, selectedEntry) { historyEntry(latest, Modifier.padding(14.dp)) }
            }
        }
        if (rows.isNotEmpty() || latest == null) item { Section(R.string.prop_history) }
        if (history.entries.isEmpty() && history.shelfPhotos.isEmpty()) item { Text(stringResource(R.string.prop_no_history)) }
        items(rows, key = ::rowKey) { row ->
            when (row) {
                is ShelfHistoryRow.Written -> HistoryTarget(row.entry.id, selectedEntry) {
                    historyEntry(row.entry, Modifier.fillMaxWidth())
                }
                is ShelfHistoryRow.Shelf -> HistoryShelfRow(row.shot, text.diary, photos.pages, showDay = true, open = actions.openShelf)
            }
            HorizontalDivider(Modifier.padding(top = 12.dp))
        }
        if (history.care.isNotEmpty()) {
            item { Section(R.string.prop_care) }
            items(history.care) { log ->
                Text(stringResource(R.string.prop_pair, text.date(log.day), text.care(log)))
            }
        }
        item(key = "about-toggle") {
            val state = stringResource(if (detailsOpen) R.string.cutting_details_expanded else R.string.cutting_details_collapsed)
            TextButton(onClick = { detailsOpen = !detailsOpen }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = state }) {
                Text(stringResource(R.string.cutting_detail_about), style = MaterialTheme.typography.titleLarge)
            }
        }
        if (detailsOpen) {
            item { Section(R.string.prop_det_details) }
            item(key = "water-details") {
                val p = batch.propagation
                BatchWaterDetails(batchWaterFacts(history.care, p.medium, p.waterChangeDays, p.isActive, actions.canEdit),
                    text::date, actions.editWater.takeIf { actions.canEdit })
            }
            if (history.children.isNotEmpty()) item(key = "children-heading") { Section(R.string.batch_plants) }
            items(history.children, key = { "child:" + it.id }) { child ->
                BatchChildLink(child, !batch.propagation.isActive, actions.openPlant)
            }
            if (history.generation != null) item(key = "generation") { ProfileGenerationLine(history.generation, actions.openPlant) }
            item(key = "breeding") { actions.breeding() }
            item(key = "profile-links") { BatchLinks(batch, history.profile, text, actions) }
            val placeId = batch.standingId
            if (batch.propagation.isActive && batch.place != null && placeId != null && actions.onMap != null) {
                item(key = "room-map") {
                    OutlineButton(stringResource(R.string.map_show_on_map), { actions.onMap.invoke(placeId) })
                }
            }
            item(key = "medium") {
                Column {
                    Text(stringResource(R.string.act_potup_grows_in), style = MaterialTheme.typography.labelLarge)
                    Text(text.medium(batch.propagation.medium))
                    CuttingGuideLink(batch.propagation, batch.displayName)
                }
            }
            item(key = "milestones") {
                BatchMilestones(batch, text, actions.editMilestone.takeIf { actions.canEdit })
            }
            items(details) { (label, value) ->
                Column {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(value)
                }
            }
            if (!batch.propagation.genus.isNullOrBlank()) item(key = "species-care") {
                app.stikling.plantcare.ProfilePetCare(batch.propagation)
            }
            if (growing.read?.leaves?.isNotEmpty() == true) item(key = "leaves") { LeafCard(growing) }
            item(key = "promises") { PromisesCard(promises) }
            if (files != null) item(key = "profile-files") { files.card() }
        }
    }
    actions.doing?.let { BatchStatusLine(it) }
    Dock(batch, actions)
}

/** The things to do with a batch, within reach of the thumb. */
@Composable
private fun Dock(batch: Batch, actions: ProfileActions) {
    if (!actions.canLog) return
    val active = batch.propagation.isActive
    val name = stringResource(R.string.act_dock, batch.displayName)
    HorizontalDivider()
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = name },
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        OutlineButton({ actions.open(SheetKind.Note) }) {
            Text(stringResource(R.string.prop_tl_kind_note))
        }
        if (!active) return@FlowRow
        OutlineButton({ actions.open(SheetKind.Care) }) {
            Text(stringResource(R.string.prop_care))
        }
        val stage = batch.stage
        if (actions.canEdit && stage != null) {
            val seed = batch.propagation.type == PropagationType.Seed
            val next = stringResource(when {
                stage == PropagationStage.Started -> if (seed) R.string.act_next_sprouting else R.string.act_next_rooting
                stage == PropagationStage.Rooting -> if (seed) R.string.act_next_ready else R.string.act_next_rooted
                PotUpSheetRules.inPlantMedium(batch.propagation.medium) -> R.string.act_plant_now
                else -> R.string.act_pot_up
            })
            val spoken = stringResource(R.string.act_stage_button, PropagationText(LocalResources.current).stage(stage, seed))
            Button(
                shape = ControlShape,
                onClick = { actions.open(SheetKind.Stage) },
                modifier = Modifier.tourMark(TourStop.Cutting).heightIn(min = 48.dp).semantics { contentDescription = spoken },
            ) { Text(next) }
        }
    }
}

@Composable
private fun NoticeCard(notice: Notice, actions: ProfileActions) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val title = MaterialTheme.typography.titleLarge
            notice.moment?.let {
                val words = when (it.kind) {
                    MomentKind.Root -> R.string.act_moment_root
                    MomentKind.Leaf -> R.string.act_moment_leaf
                    MomentKind.Seedling -> R.string.act_moment_seedling
                }
                Text(stringResource(words, it.day), Modifier.semantics { heading() }, style = title)
            }
            notice.potted?.let { made ->
                val count = made.plants.size
                if (made.first && count > 0) {
                    Text(
                        if (count == 1) stringResource(R.string.act_now_plant)
                        else stringResource(R.string.act_now_plants, count),
                        Modifier.semantics { heading() }, style = title,
                    )
                    Text(stringResource(
                        if (made.days == 1) R.string.act_after_days_one else R.string.act_after_days_other, made.days,
                    ))
                }
                if (count > 0) {
                    Text(
                        if (count == 1) stringResource(R.string.act_potted_up_one)
                        else stringResource(R.string.act_potted_up_many, count),
                    )
                    for ((id, plant) in made.plants) LinkButton(plant) { actions.openPlant(id) }
                    LinkButton(stringResource(if (count == 1) R.string.cutting_outcome_label else R.string.cutting_outcome_labels)) {
                        actions.openPage(labelsPage(plants = made.plants.joinToString(",") { it.first }))
                    }
                }
            }
            notice.action?.let { action ->
                val count = notice.count
                val words = when (action) {
                    BatchUnitAction.Failed -> R.plurals.batch_end_marked_failed
                    else -> R.plurals.batch_end_marked_given
                }
                Text(pluralStringResource(words, count, count), Modifier.semantics { heading() }, style = title)
            }
            TextButton(onClick = actions.dismissNotice, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.act_close))
            }
        }
    }
}

@Composable
private fun Gallery(batch: Batch, photos: LocalPhotos, text: PropagationText, open: (String) -> Unit) {
    var picked by rememberSaveable(batch.cover?.id) { mutableStateOf<String?>(null) }
    val current = remember(batch, picked) { batch.photos.find { it.id == picked } ?: batch.cover } ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.pages.Show(PlantPicture(current.id, current.takenAt, current.description, current.crop), batch.displayName,
            Modifier.fillMaxWidth().heightIn(max = 320.dp).aspectRatio(1.6f), large = true) { open(current.id) }
        val caption = listOfNotNull(photos.day(current)?.let(text::date), current.description)
        if (caption.isNotEmpty()) Text(caption.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        if (batch.photos.size > 1) {
            val label = stringResource(R.string.prop_photos)
            LazyRow(Modifier.semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(batch.photos, key = { it.id }) { photo ->
                    val chosen = photo.id == current.id
                    val border = if (chosen) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
                        MaterialTheme.shapes.medium) else Modifier
                    photos.Show(photo, batch.displayName, Modifier.size(68.dp).then(border)
                        .selectable(chosen, role = Role.Button, onClick = { picked = photo.id }).padding(4.dp),
                        thumbnail = true)
                }
            }
        }
    }
}

@Composable
private fun Section(label: Int) {
    Text(stringResource(label), Modifier.padding(top = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Entry(entry: BatchEntry, text: PropagationText, actions: ProfileActions, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val title = listOfNotNull(entry.day?.let(text::date), text.diary.entryTime(entry.occurred, entry.kind), text.title(entry)).joinToString(" · ")
        Row(verticalAlignment = Alignment.Top) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
            // The day is in the name of the menu, or two notes would have the same one
            if (entry.canChange) EntryMenu(title, entry.canCorrect, { actions.correct(entry) }, { actions.delete(entry) })
        }
        val measured = measureLine(entry.measures)
        val body = remember(entry, text) { if (entry.mentions.isEmpty()) text.body(entry) else entry.text }
        // The line of an entry of measurements says what the values below it say
        if (entry.event != TimelineEvent.Measured || measured == null) body?.let { LinkedNote(it, entry.mentions) }
        measured?.let { Text(it) }
        entry.comesBackOn?.let {
            val label = if (entry.cameBack) R.string.plant_page_came_back else R.string.plant_page_comes_back
            Text(stringResource(label, text.date(it)), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
