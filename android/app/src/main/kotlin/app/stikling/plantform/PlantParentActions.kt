package app.stikling.plantform

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.plantform.createForPlant
import app.stikling.core.propagations.OtherParent
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.WriteContext
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.SheetBody
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

private val parentDrafts = draftSaver<PlantFormDraft>()

@Composable
internal fun PlantParentActions(app: StiklingApplication, active: ActiveRecords, ui: FormUi, form: FormView<PlantFormDraft>,
    startCutting: ((String) -> Unit)?) {
    val allowed = form.canEdit && !form.state.busy && !form.state.saved
    var adding by rememberSaveable(active.space.id, ui.draft.id) { mutableStateOf(false) }
    if (form.canEdit) LinkButton(stringResource(R.string.batch_form_parent_not_mine), { adding = true }, enabled = allowed)
    val parentId = ui.draft.choice("parentPlantId")
    if (form.canEdit && ui.draft.isNew && parentId != null && startCutting != null)
        LinkButton(stringResource(R.string.plant_form_instead_rooting), { startCutting(parentId) }, enabled = allowed)
    if (!adding) return
    var typed by rememberSaveable(stateSaver = parentDrafts) {
        mutableStateOf<PlantFormDraft?>(PlantFormDraft(Uuid.random().toString(), true, JsonObject(emptyMap()), JsonObject(emptyMap())))
    }
    val draft = typed ?: return
    var refused by rememberSaveable(stateSaver = parentDrafts) { mutableStateOf<PlantFormDraft?>(null) }
    var failure by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sub = FormUi(draft, PlantFormState(ui.today, names = ui.suggester,
        errors = listOf(PlantFormError(PlantFormProblem.NameNeeded, "genus")), refused = refused), ui.records, ui.choices,
        ui.text, ui.names, ui.days) { change -> if (!busy) { typed = typed?.let(change); failure = false } }
    val close = { if (!busy) adding = false }
    GuardForm("plant-outside-parent:" + draft.id, active.space.id, null, draft.changed || busy, false, close, saving = busy)
    FormSheet(close, changed = draft.changed, saving = busy) {
        SheetBody(stringResource(R.string.batch_form_parent_sheet)) {
            Hint(stringResource(R.string.batch_form_parent_sheet_text))
            BotanicalBoxes(sub)
            PlainBox(sub, "nickname", R.string.plant_form_nickname, R.string.batch_form_parent_example, R.string.plant_form_name_hint)
            PlainBox(sub, "livesWith", R.string.plant_form_whose, R.string.plant_form_whose_example)
            if (failure) Text(stringResource(R.string.list_failed), color = MaterialTheme.colorScheme.error)
            MainButton(stringResource(R.string.plant_form_tag_add), add@{
                if (busy) return@add
                val parent = OtherParent.of(draft.id, draft.text("genus"), draft.text("species"), draft.text("cultivar"),
                    draft.text("nickname"), draft.text("livesWith"))
                if (parent == null) { refused = draft; return@add }
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val store = app.records.open()
                            store.saveWrites(isCurrent = { active.canEdit && app.sync.state.value.active == active },
                                saved = { app.sync.localWrite(active) }) {
                                val ctx = WriteContext(active.space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) { Uuid.random().toString() }
                                val existing = store.find(RecordKey(active.space, RecordKinds.plants.name, parent.id))
                                parent.createForPlant(existing, CollectionRole.Editor, ctx) to Unit
                            }
                        }
                        if (app.sync.state.value.active == active) {
                            form.update { it.pick("parentPlantId", parent.id) }
                            form.retry()
                            adding = false
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failure = true }
                    finally { busy = false }
                }
            }, enabled = allowed && !busy)
        }
    }
}
