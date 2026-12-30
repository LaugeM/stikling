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
import app.stikling.core.rooms.LightChecks
import app.stikling.rooms.LightAnswers
import app.stikling.rooms.LightDraft
import app.stikling.rooms.LightForm
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PlaceOutcome
import app.stikling.rooms.PlaceSession
import app.stikling.rooms.PlaceSheet
import app.stikling.rooms.PlaceWriter
import app.stikling.rooms.RoomsAccess
import app.stikling.rooms.light
import app.stikling.rooms.lightLevel
import app.stikling.rooms.refusalText
import kotlin.uuid.Uuid

/**
 * Under the light field: what the light check of the place the form has picked says, with a button that only fills the
 * field, or a link to answer the three questions when the place has no answer. The answers are saved on the place, the
 * way the room page saves them. Nothing here sets a light level by itself. `LightCheckOffer` on the web.
 */
@Composable
internal fun ColumnScope.LightCheckOffer(ui: FormUi, form: FormView<PlantFormDraft>, app: StiklingApplication, active: ActiveRecords) {
    val draft = ui.draft
    // A place typed as new, or one that isn't stored, has no light check to offer
    val place = draft.placeId?.takeIf { draft.newRoom == null && draft.newSpot == null }?.let { ui.records.places.find(it) } ?: return
    val name = ui.records.places.nameOf(place.id) ?: place.name
    // Read from what the form already has loaded, once for this place and again when the records are read again
    val details = remember(ui.records, place.id) { ui.records.lightCheck(place.id) }
    val check = remember(ui.records, place.id) {
        val own = ui.records.lightCheck(place.id) ?: return@remember null
        val room = place.roomId?.let { ui.records.places.find(it) }?.let { ui.records.lightCheck(it.id) }
        LightChecks.of(own, room)
    }
    val savedLight = details?.light ?: LightAnswers()
    val resources = LocalResources.current
    var open by rememberSaveable(place.id) { mutableStateOf(false) }
    var light by rememberSaveable(place.id) { mutableStateOf(LightDraft()) }
    var message by rememberSaveable(place.id) { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val writer = viewModel<PlaceWriter>(key = "plant-form-light|${draft.id}|${active.space.owner}|${active.space.id}")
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
                open = false
                message = null
                // The line comes from the records read again, and what is typed on the form stays
                form.retry()
            }
            is PlaceOutcome.Refused -> message = resources.getString(R.string.rooms_save_error, refusalText(resources, outcome.why))
            else -> message = resources.getString(R.string.rooms_save_error, resources.getString(R.string.rooms_try_later))
        }
    }

    if (check != null) {
        val level = check.first
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.plant_form_light_check_says, name, lightLevel(level)), style = MaterialTheme.typography.bodyLarge)
            OutlineButton(stringResource(R.string.plant_form_light_check_use)) { ui.update { it.pick("light", level.name) } }
        }
    } else if (form.canEdit) {
        LinkButton(stringResource(R.string.plant_form_light_check_not_sure)) {
            light = LightDraft()
            message = null
            open = true
        }
    }

    if (open) PlaceSheet(
        stringResource(R.string.rooms_light_check), onDismiss = { open = false },
        changed = light.over(savedLight) != savedLight, saving = busy,
    ) {
        LightForm(
            name, light.over(savedLight),
            onAnswers = { light = light.answer(it, savedLight) },
            message = message, busy = busy,
            onSave = {
                val answers = light
                val request = Uuid.random().toString()
                val access = RoomsAccess(active, isCurrent = { app.sync.state.value.active == active }, saved = { app.sync.localWrite(active) })
                if (writer.run(request) {
                    PlaceSession(app.records.open(), access).change {
                        setLightCheck(place.id) { stored ->
                            answers.over(stored.light).let { stored.copy(sunHours = it.sun, fromWindow = it.distance, inTheWay = it.shade) }
                        }
                    }
                }) {
                    pending = request
                    message = null
                }
            },
        )
    }
}
