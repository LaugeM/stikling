package app.stikling.growing

import android.content.res.Resources
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.FormSheet
import app.stikling.MainActivity
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditUnit
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.flowering.PastFloweringError
import app.stikling.core.leaves.LeafError
import app.stikling.core.leaves.LeafForm
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.shelves.Variegation
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.RecordKinds
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.photos.AddPhoto
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.TextBox
import app.stikling.plantform.WaitingPhotoTile
import app.stikling.plants.Choice
import app.stikling.plants.Choices
import app.stikling.plants.ControlShape
import app.stikling.plants.DayField
import app.stikling.plants.ProblemLine
import app.stikling.plants.SaveProblem
import app.stikling.plants.Sheet
import app.stikling.plants.inMenu
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Reads the records and shows the open sheet. [checkName] opens the check of an unsure name, when there is one to do. */
@Composable
internal fun GrowingSheets(growing: Growing, checkName: (() -> Unit)? = null) {
    LoadGrowing(growing)
    val model = growing.model ?: return
    val draft = growing.draft
    LaunchedEffect(model.requested) {
        val requested = model.requested ?: return@LaunchedEffect
        if (growing.canEdit) if (requested == Growing.LEAF) growing.openNewLeaf() else growing.openMark()
        model.requested = null
    }
    val current by rememberUpdatedState(draft)
    LaunchedEffect(model.done) {
        val done = model.done ?: return@LaunchedEffect
        val open = current
        when (done) {
            is GrowingAction.Mark -> if (open?.sheet == GrowingDraft.Sheets.Mark) growing.draft = open.copy(sheet = GrowingDraft.Sheets.Marked, saved = done.stage)
            GrowingAction.Past -> if (open?.sheet == GrowingDraft.Sheets.Past) growing.shut()
            GrowingAction.SaveLeaf, GrowingAction.RemoveLeaf -> if (open?.sheet == GrowingDraft.Sheets.Leaf) growing.shut()
            GrowingAction.Still, GrowingAction.RemoveMark -> {}
        }
        model.clearDone()
    }
    if (draft == null) return
    // Someone who became a helper or a viewer has nothing to change here any more
    if (!growing.canEdit) {
        LaunchedEffect(Unit) { growing.close() }
        return
    }
    val today = Clock.System.now().toLocalDateTime(model.zone).date
    when (draft.sheet) {
        GrowingDraft.Sheets.Mark -> MarkSheet(growing, model, draft, today)
        GrowingDraft.Sheets.Marked -> MarkedSheet(growing, draft, checkName)
        GrowingDraft.Sheets.Past -> PastSheet(growing, model, draft, today)
        GrowingDraft.Sheets.Period -> PeriodSheet(growing, model, draft)
        GrowingDraft.Sheets.Leaf -> LeafSheet(growing, model, draft, today)
    }
}

/** A sheet of buttons, without one that saves. */
@Composable
private fun PlainSheet(title: String, saving: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    FormSheet(close, saving = saving) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, Modifier.focusable().semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

/** What comes after where the plant is now. The first one is the most likely. */
internal fun nextStages(now: FloweringStage?) = when (now) {
    FloweringStage.Buds -> listOf(FlowerStage.InFlower, FlowerStage.Done)
    FloweringStage.InFlower -> listOf(FlowerStage.Done)
    else -> listOf(FlowerStage.Buds, FlowerStage.InFlower)
}

private val FlowerStage.stored get() = when (this) {
    FlowerStage.Buds -> FloweringStage.Buds
    FlowerStage.InFlower -> FloweringStage.InFlower
    FlowerStage.Done -> FloweringStage.Done
}

@Composable
private fun MarkSheet(growing: Growing, model: GrowingViewModel, draft: GrowingDraft, today: LocalDate) {
    val words = growing.words
    PlainSheet(stringResource(R.string.prop_tl_kind_flowering), model.busy, growing::close) {
        val day = draft.day?.let(LocalDate::parse) ?: today
        DayField(stringResource(R.string.growing_when), words.days.picked(day, today), day, today, today) {
            growing.draft = draft.copy(day = it.toString().takeIf { _ -> it != today })
        }
        model.problem?.takeIf { it.first is GrowingAction.Mark }?.let { ProblemLine(stringResource(it.second.inMenu)) }
        // Which stages come next isn't known before the flowerings have been read
        val read = growing.read
        if (read != null) nextStages(read.now?.stage).forEachIndexed { i, stage ->
            val mark = { model.write(GrowingAction.Mark(stage)) { mark(growing.subjectId, stage, day, "${draft.token}|$stage") } }
            val name = words.stage(stage.stored)
            if (i == 0) Button(mark, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !model.busy, shape = ControlShape) { Text(name) }
            else OutlineButton(name, mark, Modifier.fillMaxWidth(), enabled = !model.busy)
        }
        LinkButton(stringResource(R.string.growing_add_past), growing::openPast, enabled = !model.busy)
    }
}

@Composable
private fun MarkedSheet(growing: Growing, draft: GrowingDraft, checkName: (() -> Unit)?) {
    PlainSheet(stringResource(R.string.prop_tl_kind_flowering), false, growing::close) {
        draft.saved?.let { Text(growing.words.marked(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        // A flowering is often what settles an unsure name, so the check is offered here too
        checkName?.let { check ->
            LinkButton(stringResource(R.string.name_check_link), {
                growing.close()
                check()
            })
        }
        AddPhoto(PhotoTarget(growing.view.space, SubjectType.Plant, growing.subjectId), Modifier.fillMaxWidth())
        OutlineButton(stringResource(R.string.act_close), growing::close, Modifier.fillMaxWidth())
    }
}

@Composable
private fun PastSheet(growing: Growing, model: GrowingViewModel, draft: GrowingDraft, today: LocalDate) {
    val typed = draft.buds != null || draft.flower != null || draft.until != null
    GuardForm("growing|${draft.token}", growing.view.space.id, makes = null, unsaved = typed, photos = false, leave = growing::close, saving = model.busy)
    val errors = draft.flower?.let {
        PastFloweringError.of(draft.buds?.let(::LooseDate), LooseDate(it), draft.until?.let(::LooseDate), today)
    }.orEmpty()
    Sheet(stringResource(R.string.growing_add_past), stringResource(R.string.own_kinds_add), draft.flower != null && errors.isEmpty(), model.busy,
        model.problem?.takeIf { it.first == GrowingAction.Past }?.second, growing::close, {
            draft.flower?.let { flower -> model.write(GrowingAction.Past) { addPast(growing.subjectId, draft.buds, flower, draft.until, draft.token) } }
        }, changed = typed, holds = true) {
        LooseDateField(stringResource(R.string.growing_past_from), draft.flower, today, growing.words, !model.busy) { growing.draft = draft.copy(flower = it) }
        LooseDateField(stringResource(R.string.growing_past_until), draft.until, today, growing.words, !model.busy) { growing.draft = draft.copy(until = it) }
        LooseDateField(stringResource(R.string.growing_past_buds), draft.buds, today, growing.words, !model.busy) { growing.draft = draft.copy(buds = it) }
        Hint(stringResource(R.string.growing_past_hint))
        for (error in errors) ProblemLine(stringResource(when (error) {
            PastFloweringError.InFuture -> R.string.growing_past_in_future
            PastFloweringError.BudsAfterFlowers -> R.string.growing_past_buds_after
            PastFloweringError.EndBeforeBegin -> R.string.growing_past_end_before
        }))
    }
}

/** The marks of one flowering. It follows the flowering as marks go, and closes with the last one. */
@Composable
private fun PeriodSheet(growing: Growing, model: GrowingViewModel, draft: GrowingDraft) {
    val read = growing.read ?: return
    val period = read.flowerings.firstOrNull { one -> one.marks.any { it.id in draft.marks } }
    val ids = period?.marks?.map { it.id }.orEmpty()
    LaunchedEffect(ids) { if (period == null) growing.shut() else if (ids != draft.marks) growing.draft = draft.copy(marks = ids) }
    if (period == null) return
    PlainSheet(stringResource(R.string.growing_this), false, growing::close) {
        model.problem?.takeIf { it.first == GrowingAction.RemoveMark }?.let { ProblemLine(stringResource(it.second.inMenu)) }
        for (mark in period.marks.sortedWith(compareBy({ it.on!!.start }, { it.createdAt }))) key(mark.id) {
            val line = stringResource(R.string.growing_mark_line, growing.words.stage(checkNotNull(mark.stage)), growing.words.written(checkNotNull(mark.on)))
            val remove = stringResource(R.string.growing_mark_remove, line)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(line, Modifier.weight(1f))
                // A mark that is removed can be made again, so nothing is asked
                TextButton({ model.write(GrowingAction.RemoveMark) { removeMark(mark.id) } },
                    Modifier.heightIn(min = 48.dp), enabled = !model.busy) {
                    Text(stringResource(R.string.own_kinds_remove), Modifier.clearAndSetSemantics { contentDescription = remove })
                }
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeafSheet(growing: Growing, model: GrowingViewModel, draft: GrowingDraft, today: LocalDate) {
    val space = growing.view.space
    val form = draft.leaf ?: LeafForm(today.toString(), null)
    val isNew = draft.opened == null
    val target = growing.photosOf(draft)
    val waits = isNew && waitFor(growing, target)
    val before = draft.opened?.let { LeafForm.of(RawRecord.read(space, RecordKinds.leaves.name, it)) }
    val changed = waits || if (before == null) draft.leaf != null && (form.rating != null || form.on != today.toString() || !form.note.isNullOrBlank()) else form != before
    GuardForm(draft.token, space.id, makes = growing.type.takeIf { isNew }, unsaved = changed, photos = waits, leave = growing::close, saving = model.busy)
    fun change(next: LeafForm) {
        if (!model.busy) growing.draft = draft.copy(leaf = next)
    }
    val day = LocalDate.parse(form.on)
    fun save() {
        if (form.rating == null || day > today) return
        val answers = model.question.answers
        model.write(GrowingAction.SaveLeaf) {
            if (draft.opened == null) addLeaf(growing.type, growing.subjectId, form, draft.token, target) else editLeaf(draft.opened, form, answers)
        }
    }
    val problem = model.problem?.takeIf { it.first == GrowingAction.SaveLeaf || it.first == GrowingAction.RemoveLeaf }?.second
    val gone = problem == SaveProblem.Gone && growing.type == SubjectType.Propagation
    Sheet(stringResource(if (isNew) R.string.growing_leaf_new else R.string.growing_this_leaf), stringResource(R.string.plant_page_save),
        form.rating != null && day <= today, model.busy, if (gone) SaveProblem.BatchGone else problem, growing::close, ::save, changed, holds = true) {
        if (isNew) LeafPhotos(growing, target, !model.busy)
        Choices(R.string.growing_leaf_how) {
            for (rating in Variegation.entries) Choice(form.rating == rating, growing.words.rating(rating)) { change(form.copy(rating = rating)) }
        }
        DayField(stringResource(R.string.growing_leaf_day), growing.words.days.picked(day, today), day, today, today) { change(form.copy(on = it.toString())) }
        if (day > today) ProblemLine(stringResource(R.string.growing_leaf_in_future))
        if (draft.noteOpen) TextBox(form.note.orEmpty(), { change(form.copy(note = it)) }, stringResource(R.string.plant_page_note), lines = 2, enabled = !model.busy)
        else LinkButton(stringResource(R.string.growing_leaf_add_note), { growing.draft = draft.copy(noteOpen = true) }, enabled = !model.busy)
        draft.opened?.let { opened ->
            if (!draft.removing) TextButton({ growing.draft = draft.copy(removing = true) }, Modifier.heightIn(min = 48.dp), enabled = !model.busy) {
                Text(stringResource(R.string.own_kinds_remove), color = MaterialTheme.colorScheme.error)
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.growing_leaf_remove_confirm), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val id = RawRecord.read(space, RecordKinds.leaves.name, opened).key.id
                    OutlineButton({ model.write(GrowingAction.RemoveLeaf) { removeLeaf(id) } }, enabled = !model.busy, color = MaterialTheme.colorScheme.error) {
                        Text(stringResource(R.string.own_kinds_remove))
                    }
                    TextButton({ growing.draft = draft.copy(removing = false) }, Modifier.heightIn(min = 48.dp), enabled = !model.busy) {
                        Text(stringResource(R.string.plant_page_cancel))
                    }
                }
            }
        }
        NewerVersion(model.question, LeafWords(LocalResources.current, growing.words, today), !model.busy, ::save, growing::shut)
    }
}

/** Whether photos wait for the form, or are on their way to it. */
@Composable
private fun waitFor(growing: Growing, target: PhotoTarget): Boolean {
    LaunchedEffect(target) { growing.app.photos.load() }
    val state by growing.app.photos.state.collectAsStateWithLifecycle()
    return state.waiting.orEmpty().any { it.draft == target.id } || target in state.busy || target in state.later ||
        (state.waiting == null && LocalUnsavedForms.current?.hasPhotos(target.id) == true)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeafPhotos(growing: Growing, target: PhotoTarget, enabled: Boolean) {
    val photos = growing.app.photos
    val state by photos.state.collectAsStateWithLifecycle()
    val waiting = state.waiting.orEmpty().filter { it.draft == target.id }
    val busy = target in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (waiting.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (photo in waiting) key(photo.id) {
                WaitingPhotoTile(photo, enabled && !busy, { photos.drop(target, listOf(photo.id)) }, R.string.growing_leaf_photo_to_add)
            }
        }
        (LocalActivity.current as? MainActivity)?.photoLaunchers?.let { launchers ->
            AddPhotoButton(busy, state.button?.takeIf { it.target == target }, { launchers.takePhoto(target) }, { launchers.chooseFromGallery(target) },
                enabled = enabled, missing = state.missingFor(target), onMissingSeen = photos::missingSeen)
        }
        Hint(stringResource(R.string.growing_leaf_photo_hint))
    }
}

/** What the question about a newer version calls the parts of a leaf, which is what the form calls them. */
private class LeafWords(private val resources: Resources, private val words: FloweringWords, private val today: LocalDate) : EditWords {
    override fun heading(unit: EditUnit): String = resources.getString(when (unit.name) {
        "on" -> R.string.growing_leaf_day
        "rating" -> R.string.growing_leaf_how
        else -> R.string.plant_page_note
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val value = values[unit.name]?.jsonPrimitive?.contentOrNull ?: return null
        return when (unit.name) {
            "on" -> words.days.date(LocalDate.parse(value), today)
            "rating" -> words.rating(Variegation.valueOf(value))
            else -> value
        }
    }

    override fun reason(reason: Any) = resources.getString(when (reason as LeafError) {
        LeafError.InFuture -> R.string.growing_leaf_in_future
        LeafError.NoRating -> R.string.growing_leaf_no_rating
    })
}
