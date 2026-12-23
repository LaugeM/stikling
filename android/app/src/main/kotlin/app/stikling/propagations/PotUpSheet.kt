package app.stikling.propagations

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.propagations.*
import app.stikling.plants.ControlShape
import app.stikling.core.rooms.Room
import java.text.Collator
import java.util.Locale

/** Pot up, as the web's sheet asks it. What is picked stays in [input] until the sheet closes. */
@Composable
internal fun PotUpSheet(
    model: PropagationActionsViewModel, input: PotUpInput, data: PropagationSheetData, text: PropagationText,
) {
    val batch = data.batch
    val remaining = batch.remainingCount
    val mode = input.effectiveMode(remaining)
    val count = input.countIn(remaining)
    val inMedium = PotUpSheetRules.inPlantMedium(batch.medium)
    val intro = if (inMedium) {
        stringResource(if (remaining > 1) R.string.act_potup_each_medium else R.string.act_potup_one_medium,
            mediumWord(text.medium(batch.medium)))
    } else {
        stringResource(if (remaining > 1) R.string.act_potup_each else R.string.act_potup_one)
    }
    Text("$intro ${stringResource(R.string.act_potup_keeps)}", style = MaterialTheme.typography.bodyMedium)

    var help by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.act_potup_how), style = MaterialTheme.typography.labelLarge)
    Column(Modifier.selectableGroup()) {
        if (remaining > 1) {
            Choice(mode == PotMode.Each, stringResource(R.string.act_potup_mode_each)) { input.mode = PotMode.Each }
            Choice(mode == PotMode.OnePot, stringResource(R.string.act_potup_mode_one)) { input.mode = PotMode.OnePot }
        } else {
            Choice(mode == PotMode.Each, stringResource(R.string.act_potup_mode_own)) { input.mode = PotMode.Each }
        }
        Choice(mode == PotMode.Into, stringResource(R.string.act_potup_mode_into)) { input.mode = PotMode.Into }
    }
    LinkButton(stringResource(R.string.act_potup_what)) { help = !help }
    if (help) Text(stringResource(R.string.act_potup_help), style = MaterialTheme.typography.bodyMedium)

    if (mode == PotMode.Into) PlantPicker(input, data)

    if (remaining > 1) {
        OutlinedTextField(
            input.count, { input.count = it }, Modifier.fillMaxWidth(), singleLine = true, isError = count == null,
            label = { Text(stringResource(R.string.act_potup_count, remaining)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    OutlinedTextField(
        input.nickname, { input.nickname = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.act_potup_nickname)) },
        placeholder = botanical(data)?.let { name -> { Text(name) } },
    )
    if (mode == PotMode.Each && ((count ?: 0) > 1 || batch.pottedUpCount > 0)) {
        Text(stringResource(R.string.act_potup_numbered, input.nickname.trim().ifEmpty { "Coleus" },
            batch.pottedUpCount + 1), style = MaterialTheme.typography.bodyMedium)
    }

    if (mode != PotMode.Into) {
        if (inMedium && !input.changeMedium) {
            LinkButton(stringResource(R.string.act_potup_moved)) { input.changeMedium = true }
        } else {
            Dropdown(stringResource(R.string.act_potup_grows_in), text.medium(input.medium)) { close ->
                for (medium in GrowingMedium.entries) {
                    DropdownMenuItem({ Text(text.medium(medium)) }, {
                        input.pickMedium(medium)
                        close()
                    })
                }
            }
            if (input.medium == GrowingMedium.Soil) MixPicker(input, data, text)
        }
        PotPicker(input, data)
    }

    DateField(stringResource(R.string.act_date), input.date, batch.startedOn, model.today(), text) { input.date = it }
    if (mode != PotMode.Into) RoomPicker(input, data.rooms)

    val word = stringResource(if (inMedium) R.string.act_plant_now else R.string.act_pot_up)
    Button(
        shape = ControlShape,
        onClick = model::potUp,
        enabled = !model.busy && count != null && !(mode == PotMode.Into && input.intoPlantId == null),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(when {
            count == null || count == 1 -> word
            inMedium -> stringResource(R.string.act_potup_make_n, count.toString())
            else -> stringResource(R.string.act_potup_word_n, count.toString())
        })
    }
    TextButton(onClick = model::backFromPotUp, enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.back))
    }
}

/** A word in the middle of a sentence is lower case, unless it is an abbreviation like LECA. */
private fun mediumWord(label: String) = if (label == label.uppercase()) label else label.lowercase()

private fun botanical(data: PropagationSheetData): String? = with(data.batch) {
    listOfNotNull(genus?.trim(), species?.trim()?.lowercase(), cultivar?.trim()?.takeIf { it.isNotEmpty() }?.let { "'$it'" })
        .filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null }
}

@Composable
private fun Choice(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected, onClick = null)
        Text(label)
    }
}

@Composable
private fun Dropdown(label: String, value: String, items: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(
                shape = ControlShape,
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .semantics { contentDescription = "$label: $value" },
            ) {
                // The button already says it
                Text(value, Modifier.weight(1f).clearAndSetSemantics {})
                Icon(painterResource(R.drawable.ic_chevron_down), contentDescription = null, Modifier.size(20.dp))
            }
            DropdownMenu(open, { open = false }) { items { open = false } }
        }
    }
}

@Composable
private fun PlantPicker(input: PotUpInput, data: PropagationSheetData) {
    val picked = data.plants.find { it.id == input.intoPlantId }
    Dropdown(stringResource(R.string.act_potup_plant_pot),
        picked?.name ?: stringResource(R.string.act_potup_pick_plant)) { close ->
        val (same, others) = data.plants.partition { it.sameGenus }
        for ((heading, plants) in listOf(R.string.act_potup_same_genus to same, R.string.act_potup_other_plants to others)) {
            if (plants.isEmpty()) continue
            Text(stringResource(heading), Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            for (plant in plants) {
                DropdownMenuItem({ Text(plant.name) }, {
                    input.intoPlantId = plant.id
                    close()
                })
            }
        }
    }
    Text(stringResource(if (data.plants.isEmpty()) R.string.act_potup_no_plants else R.string.act_potup_into_hint),
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun MixPicker(input: PotUpInput, data: PropagationSheetData, text: PropagationText) {
    val choices = data.mixes.filter { !it.retired || it.id == input.soilMixId }
    Text(stringResource(R.string.act_potup_mix), style = MaterialTheme.typography.labelLarge)
    if (choices.isEmpty()) {
        Text(stringResource(R.string.act_potup_no_mixes), style = MaterialTheme.typography.bodyMedium)
        return
    }
    val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
    fun pick(mixId: String?) {
        input.soilMixId = mixId
        input.soilBatchId = mixId?.let { PotUpSheetRules.newestBatch(it, data.soilBatches, data.mixings, zone) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(input.soilMixId == null, stringResource(R.string.act_potup_no_mix)) { pick(null) }
        for (mix in choices) Chip(input.soilMixId == mix.id, mix.name) { pick(mix.id) }
    }
    val mixId = input.soilMixId ?: return
    choices.find { it.id == mixId }?.recipe?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium)
    }
    val batches = remember(data, mixId, input.soilBatchId) {
        PotUpSheetRules.soilBatches(mixId, input.soilBatchId, data.soilBatches, data.mixings, zone)
    }
    if (batches.isEmpty()) return
    Text(stringResource(R.string.act_potup_batch), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(input.soilBatchId == null, stringResource(R.string.act_potup_no_batch)) { input.soilBatchId = null }
        for (batch in batches) {
            val litres = stringResource(R.string.act_potup_litres, decimals(batch.litres))
            val day = batch.mixedOn?.let(text::date).orEmpty()
            Chip(input.soilBatchId == batch.id, stringResource(
                if (batch.usedUp) R.string.act_potup_batch_used else R.string.act_potup_batch_chip, day, litres,
            )) { input.soilBatchId = batch.id }
        }
    }
}

@Composable
private fun PotPicker(input: PotUpInput, data: PropagationSheetData) {
    val resources = LocalResources.current
    Text(stringResource(R.string.act_potup_pot), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(input.potId == null, stringResource(R.string.act_potup_no_pot)) { input.pickPot(null) }
        for ((pot, name) in potsBySize(data.pots, data.inches, resources)) {
            Chip(input.potId == pot.id, name) { input.pickPot(pot) }
        }
    }
}

/** The smallest first and those without a size last, then by the name shown, as the web's pot picker lists them. */
internal fun potsBySize(pots: List<PotChoice>, inches: Boolean, resources: Resources): List<Pair<PotChoice, String>> {
    val names = Collator.getInstance(Locale.forLanguageTag(resources.getString(R.string.today_language)))
        .apply { strength = Collator.SECONDARY }
    return pots.map { it to potName(it, inches, resources) }.sortedWith(
        compareBy<Pair<PotChoice, String>> { it.first.topCm ?: Double.MAX_VALUE }.thenBy(names) { it.second },
    )
}

/** At most two decimals, with the comma the app's language uses. */
@Composable
private fun decimals(value: Double) = localDecimals(value, LocalResources.current)

private fun localDecimals(value: Double, resources: Resources): String {
    val danish = resources.getString(R.string.today_language).startsWith("da")
    return twoDecimals(value).let { if (danish) it.replace('.', ',') else it }
}

/** `Pot.DisplayName`: the name, or words made from its colour and material, with the size. */
internal fun potName(pot: PotChoice, inches: Boolean, resources: Resources): String {
    val name = pot.name ?: generatedPotName(pot, resources)
    val top = pot.topCm ?: return name
    return if (inches) resources.getString(R.string.act_pot_size_in, name, localDecimals(top / 2.54, resources))
    else resources.getString(R.string.act_pot_size_cm, name, localDecimals(top, resources))
}

private fun generatedPotName(pot: PotChoice, resources: Resources): String {
    val kind = resources.getString(
        when (pot.group) {
            "Standalone" -> R.string.act_pot_plain
            "Outer" -> R.string.plant_form_pot_cover
            else -> R.string.act_pot_nursery
        },
    )
    val colour = when (pot.colour) {
        "White" -> R.string.act_pot_colour_white
        "Black" -> R.string.act_pot_colour_black
        "Grey" -> R.string.act_pot_colour_grey
        "Clear" -> R.string.act_pot_colour_clear
        "Beige" -> R.string.act_pot_colour_beige
        "Brown" -> R.string.act_pot_colour_brown
        "Green" -> R.string.act_pot_colour_green
        "Blue" -> R.string.act_pot_colour_blue
        "Pink" -> R.string.act_pot_colour_pink
        "Patterned" -> R.string.act_pot_colour_patterned
        else -> null
    }?.let(resources::getString)
    // A pot with no material written is a plastic one
    val material = when (pot.material ?: "Plastic") {
        "Plastic" -> R.string.act_pot_material_plastic
        "Ceramic" -> R.string.act_pot_material_ceramic
        "Terracotta" -> R.string.act_pot_material_terracotta
        "Glass" -> R.string.act_pot_material_glass
        "Metal" -> R.string.act_pot_material_metal
        else -> null
    }?.let(resources::getString)
    val words = when {
        colour != null && material != null ->
            resources.getString(R.string.act_pot_colour_material_kind, colour, material, kind)
        colour != null -> resources.getString(R.string.act_pot_colour_kind, colour, kind)
        material != null -> resources.getString(R.string.act_pot_material_kind, material, kind)
        else -> kind
    }
    return words.replaceFirstChar { it.uppercaseChar() }
}

@Composable
private fun RoomPicker(input: PotUpInput, rooms: List<Room>) {
    // "Kitchen / Window", the way the web keeps a picked room and spot
    val place = input.place?.trim().orEmpty()
    val room = place.substringBefore(" / ").trim().ifEmpty { null }
    val spot = if (" / " in place) place.substringAfter(" / ").trim().ifEmpty { null } else null
    fun same(a: String?, b: String?) = a?.trim().equals(b?.trim(), ignoreCase = true)
    fun combine(room: String?, spot: String?) =
        room?.takeIf { it.isNotBlank() }?.let { if (spot.isNullOrBlank()) it else "$it / $spot" }

    Text(stringResource(R.string.act_potup_where), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(input.place == null && !input.typingRoom, stringResource(R.string.act_potup_no_room)) {
            input.typingRoom = false
            input.typingSpot = false
            input.place = null
        }
        // A room the batch is already in stays on offer, even when it isn't one of the rooms any more
        val names = rooms.map { it.name } +
            listOfNotNull(room.takeIf { !input.typingRoom && rooms.none { known -> same(known.name, it) } })
        for (name in names) {
            Chip(!input.typingRoom && same(name, room), name) {
                input.typingRoom = false
                input.typingSpot = false
                input.place = name
            }
        }
        Chip(input.typingRoom, stringResource(R.string.act_potup_new_room)) {
            input.typingRoom = true
            input.typingSpot = false
            input.draft = ""
            input.place = null
        }
    }
    if (input.typingRoom) {
        OutlinedTextField(
            input.draft, {
                input.draft = it
                input.place = it.trim().ifEmpty { null }
            }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.act_potup_new_room_label)) },
            placeholder = { Text(stringResource(R.string.act_potup_room_example)) },
        )
    }
    if (room != null) {
        Text(stringResource(R.string.act_potup_spot_in, room), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(spot == null && !input.typingSpot, stringResource(R.string.act_potup_anywhere, room)) {
                input.typingRoom = false
                input.typingSpot = false
                input.place = room
            }
            val known = rooms.find { same(it.name, room) }?.spots?.map { it.name }.orEmpty()
            val spots = known + listOfNotNull(spot.takeIf { !input.typingSpot && known.none { other -> same(other, it) } })
            for (name in spots) {
                Chip(!input.typingSpot && same(name, spot), name) {
                    input.typingRoom = false
                    input.typingSpot = false
                    input.place = combine(room, name)
                }
            }
            Chip(input.typingSpot, stringResource(R.string.act_potup_new_spot)) {
                input.typingRoom = false
                input.typingSpot = true
                input.draft = ""
                input.place = room
            }
        }
        if (input.typingSpot) {
            OutlinedTextField(
                input.draft, {
                    input.draft = it
                    input.place = combine(room, it.trim())
                }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.act_potup_new_spot_label, room)) },
                placeholder = { Text(stringResource(R.string.act_potup_spot_example)) },
            )
        }
    }
    Text(stringResource(R.string.act_potup_spot_hint), style = MaterialTheme.typography.bodyMedium)
}
