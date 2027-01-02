package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.SpeciesLikesOffer
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.wishFor
import app.stikling.plants.DiaryText
import app.stikling.problems.QuietButton
import app.stikling.today.SubjectNames

private val drafts = draftSaver<PlantFormDraft>()
private val offers = draftSaver<SpeciesLikesOffer>()

private val words = FormWords(R.string.plant_form_add, R.string.plant_form_edit, R.string.plants_missing, R.string.plant_form_not_allowed,
    R.string.plant_form_gone, R.string.plant_form_photo_of_new)

/** The form for a plant. [formId] is new each time a form is opened, so one that was saved or left never comes back. */
@Composable
internal fun PlantFormRoute(
    app: StiklingApplication, subject: PlantFormSubject, formId: String, active: ActiveRecords, revision: Long, backLabel: Int,
    openFeeds: (() -> Unit)? = null, quickAdd: ((Boolean) -> Unit)? = null, importPlants: (() -> Unit)? = null, startCutting: ((String) -> Unit)? = null, leave: () -> Unit, saved: () -> Unit,
) {
    val language = stringResource(R.string.today_language)
    // Another person, role or collection gets a session of its own, so a save can't end up in the wrong one
    val model: PlantFormViewModel = viewModel(key = "plant-form|$formId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { PlantFormViewModel(app, subject, formId, active, language) } })
    val parentState = rememberSaveableStateHolder()
    var offer by rememberSaveable(formId, active.space.id, stateSaver = offers) { mutableStateOf<SpeciesLikesOffer?>(null) }
    FormRoute(app, model, formId, drafts, active, revision, leave, saved,
        wish = { draft, state -> state.records?.wishFor(draft, state.dictionary::current)?.key?.id },
        withoutWish = { it.copy(markWishGot = false) },
        afterSave = { state -> if (state.likesOffer != null) offer = state.likesOffer else saved() }) { form ->
        val ui = plantForm(form, language, openFeeds)
        if (ui != null) offer?.let { shown -> SpeciesLikesSheet(app, active, shown, ui.text) { offer = null; saved() } }
        FormFrame(form, words, backLabel, if (ui == null) null else ({ save, modifier ->
            Form(ui, form, save, modifier, quickAdd, importPlants, app, active, startCutting, parentState, startsFromPhotos = model.startsFromPhotos)
        }))
    }
}

/** Null until everything it shows has been read. */
@Composable
private fun plantForm(form: FormView<PlantFormDraft>, language: String, openFeeds: (() -> Unit)?): FormUi? {
    val resources = LocalResources.current
    val draft = form.draft ?: return null
    val records = form.state.records ?: return null
    val choices = form.state.choices ?: return null
    val units = choices.settings.units
    val text = remember(resources, language, units) { PlantFormText(resources, language == "da", units) }
    val names = remember(resources) { SubjectNames(resources) }
    val days = remember(resources, language) { DiaryText(resources, language) }
    return FormUi(draft, form.state, records, choices, text, names, days, openFeeds = openFeeds, update = form.update)
}

@Composable
private fun Form(ui: FormUi, form: FormView<PlantFormDraft>, save: (() -> Unit)?, modifier: Modifier, quickAdd: ((Boolean) -> Unit)?, importPlants: (() -> Unit)?,
    app: StiklingApplication, active: ActiveRecords, startCutting: ((String) -> Unit)?, parentState: SaveableStateHolder, startsFromPhotos: Boolean = false) {
    val draft = ui.draft
    // Decided when the form opens, so nothing moves while it is filled in
    val numberOnTop = rememberSaveable { ui.choices.numbersInUse || draft.text("collectionNumber").isNotBlank() }
    val openSure = rememberSaveable { draft.choice("nameQualifier") != null || draft.text("nameNote").isNotBlank() }
    val open = rememberFolds { foldsInUse(draft, ui) }
    FormBody(form, words, save, modifier, form.state.errors.map { ui.text.problem(it, ui.choices.fields) }.distinct(), reveal = { wrong ->
        open.value += Fold.entries.filter { fold ->
            fold.fields.any { it in wrong } || fold == Fold.Fields && ui.choices.fields.any { it.id in wrong }
        }
    }, edits = PlantFormWords(ui.text, ui), first = {
        if (form.canEdit && !form.state.saved) {
            quickAdd?.let { open -> QuietButton(stringResource(R.string.quick_title), !form.state.busy, { open(form.unsaved) }) }
            importPlants?.let { open -> QuietButton(stringResource(R.string.plant_form_import_sheet), !form.state.busy, open) }
        }
        // Starting from old photos puts them first, so the plant's history begins on the first day
        if (startsFromPhotos) PhotosGroup(form, words, hint = R.string.plant_from_photos_hint)
        NameGroup(ui, numberOnTop, openSure)
        if (form.offeredWishId != null) Tick(stringResource(R.string.plant_wish_mark_got), draft.markWishGot) { on ->
            form.update { it.copy(markWishGot = on) }
        }
        PlaceGroup(ui)
        OriginGroup(ui) {
            parentState.SaveableStateProvider("parent:" + active.space.id + ":" + draft.id) { PlantParentActions(app, active, ui, form, startCutting) }
        }
        if (!startsFromPhotos) PhotosGroup(form, words)
        if (!draft.isNew) Group(R.string.plant_form_about) { AboutBox(ui) }
    }) {
        CompositionLocalProvider(LocalOwnFieldOffer provides { OwnFieldAdd(ui, form, active) }) {
            MoreDetails(ui, numberOnTop, open.value, { open.toggle(it) }) { LightCheckOffer(ui, form, app, active) }
        }
    }
}
