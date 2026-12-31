package app.stikling.plantform

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.PlaceRefusal
import app.stikling.rooms.CheckedLightSheet
import app.stikling.rooms.LightDraft
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PlaceOutcome
import app.stikling.rooms.PlaceSession
import app.stikling.rooms.PlaceWriter
import app.stikling.rooms.RoomsAccess
import app.stikling.rooms.light
import app.stikling.rooms.lightLevel
import app.stikling.rooms.refusalText
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The place as named when opened and its three answers, never a whole room record or a replacement place. */
private data class LightSheet(val id: String, val name: String, val opened: String, val draft: LightDraft = LightDraft()) : java.io.Serializable

/**
 * Under the light field: what the light check of the place the form has picked says, with a button that only fills the
 * field, or a link to answer the three questions when the place has no answer. The answers are saved on the place, the
 * way the room page saves them. Nothing here sets a light level by itself. `LightCheckOffer` on the web.
 */
@Composable
internal fun ColumnScope.LightCheckOffer(ui: FormUi, form: FormView<PlantFormDraft>, app: StiklingApplication, active: ActiveRecords) {
    val draft = ui.draft
    val place = remember(ui.records, draft.placeId, draft.newRoom, draft.newSpot) { ui.records.lightOffer(draft) }
    val formKey = "plant-form-light|${draft.id}|${active.space.owner}|${active.space.id}"
    // A pull can remove the offer or make it point somewhere else. Neither closes the sheet the person opened.
    var sheet by rememberSaveable(formKey) { mutableStateOf<LightSheet?>(null) }
    if (place == null && sheet == null) return
    val resources = LocalResources.current
    var message by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var pending by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    val writer = viewModel<PlaceWriter>(key = formKey)
    val busy = writer.busy

    val done = writer.done
    LaunchedEffect(done) {
        if (done == null) return@LaunchedEffect
        if (done.request != pending) {
            writer.taken()
            return@LaunchedEffect
        }
        pending = null
        writer.taken()
        when (val outcome = done.outcome) {
            PlaceOutcome.Saved -> {
                sheet = null
                writer.lightQuestion.clear()
                message = null
                // The line comes from the records read again, and what is typed on the form stays
                form.retry()
            }
            is PlaceOutcome.Asks -> writer.lightQuestion.ask(outcome.question)
            is PlaceOutcome.Refused -> {
                message = resources.getString(R.string.rooms_save_error, refusalText(resources, outcome.why))
                // The locked write may have learned about the missing target before this screen did.
                if (outcome.why.reason == PlaceRefusal.Gone) form.retry()
            }
            else -> message = resources.getString(R.string.rooms_save_error, resources.getString(R.string.rooms_try_later))
        }
    }

    val enabled = form.canEdit && !form.state.busy && !form.state.saved
    val level = place?.guess
    if (place != null && level != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.plant_form_light_check_says, place.name, lightLevel(level)), style = MaterialTheme.typography.bodyLarge)
            OutlineButton(stringResource(R.string.plant_form_light_check_use), onClick = { ui.update { it.pick("light", level.name) } }, enabled = enabled)
        }
    } else if (place != null && form.canEdit) {
        LinkButton(stringResource(R.string.plant_form_light_check_not_sure), onClick = {
            writer.lightQuestion.clear()
            message = null
            sheet = LightSheet(place.id, place.name, place.opened.toString())
        }, enabled = enabled)
    }

    val editing = sheet ?: return
    val unavailable = when {
        !form.canEdit -> R.string.plant_form_not_allowed
        place?.id != editing.id -> R.string.plant_form_err_place
        else -> null
    }
    val canAnswer = enabled && unavailable == null && !busy
    val opened = remember(editing.opened) { Json.parseToJsonElement(editing.opened).jsonObject }
    val start = remember(opened) { PlaceDetails.of(opened).light }
    val shown = editing.draft.over(start)
    val inches = ui.choices.settings.units.inches
    fun close() {
        writer.lightQuestion.clear()
        sheet = null
    }
    fun save() {
        if (!canAnswer) return
        val request = Uuid.random().toString()
        val picks = writer.lightQuestion.answers
        val access = RoomsAccess(active, isCurrent = { app.sync.state.value.active == active }, saved = { app.sync.localWrite(active) })
        if (writer.run(request) {
            PlaceSession(app.records.open(), access).change { editing.draft.save(this, editing.id, opened, picks) }
        }) {
            pending = request
            message = null
        }
    }
    CheckedLightSheet(
        formKey = "$formKey|${editing.id}", placeName = editing.name, answers = shown,
        onEdit = { action ->
            val latest = place?.takeIf { it.id == editing.id }?.opened ?: opened
            sheet = editing.copy(draft = editing.draft.edit(action, opened, latest, writer.lightQuestion.question))
        },
        changed = editing.draft.changed,
        busy = busy, enabled = canAnswer, unavailable = unavailable, message = message,
        inches = inches, question = writer.lightQuestion, onSave = ::save, onDismiss = ::close,
    )
}
