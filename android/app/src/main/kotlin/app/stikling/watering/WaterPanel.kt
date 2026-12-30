package app.stikling.watering

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.WateringForm
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.WaterCheck
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.PassAnswer
import app.stikling.core.watering.WaterBook
import app.stikling.core.watering.WaterCard
import app.stikling.core.watering.WaterTap
import app.stikling.core.watering.WaterVisit
import app.stikling.plants.LocalPhoto
import app.stikling.problems.*
import app.stikling.settings.LocalUnits
import app.stikling.takesFocus
import app.stikling.today.LocalRowPhotos
import app.stikling.today.SubjectNames
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun WaterPanel(book: WaterBook, v: WaterVisit, card: WaterCard, names: SubjectNames, mayEdit: (RawRecord?) -> Boolean,
    check: WaterCheck, editor: Boolean, enabled: Boolean, focus: Boolean, change: (WaterVisit) -> Unit,
    tap: (WaterCard, WaterTap) -> Unit, open: (String) -> Unit) {
    val name = card.name(names)
    val answer = card.answer(v, check, editor)
    val done = card.done != null
    val result = if (done) doneText(card, book) else null
    val feed = card.row?.let { v.choices.feed(it, book.options) }
    Panel {
        // The name and its description form a single accessible link; the choices remain separate controls.
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).takesFocus(focus)
            .clickable(enabled = enabled, role = Role.Button) { open(card.key) }.semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val photos = LocalRowPhotos.current
            if (photos != null) LocalPhoto(photos.media, photos.space, book.covers[card.subject.id]?.let { PlantPicture(it, null, null) },
                name, Modifier.size(48.dp), inRow = true, revision = photos.revision)
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (result != null) Muted(result) else CardFacts(book, card, check, answer)
            }
        }
        if (done) {
            if (book.mayUndo(card, mayEdit)) {
                val description = stringResource(R.string.wp_card_undo_for, result.orEmpty().lowercase(), name)
                QuietButton(stringResource(R.string.wp_card_undo), enabled, { tap(card, WaterTap.Undo) },
                    modifier = Modifier.semantics { contentDescription = description })
            }
        } else {
            if (card.top) {
                if (check == WaterCheck.Meter) {
                    Label(stringResource(R.string.wp_water_meter_for, name))
                    Chips((0..10).map { it to it.toString() }, { it == card.reading?.value }, { tap(card, WaterTap.Reading(it)) },
                        enabled && (card.reading == null || mayEdit(book.raw(card, card.reading?.id))))
                } else {
                    Label(stringResource(R.string.wp_water_soil_of, name))
                    Chips(listOf(true to stringResource(R.string.wp_water_dry), false to stringResource(R.string.wp_water_still_damp)),
                        { it == answer?.dry }, { tap(card, if (it) WaterTap.Dry else WaterTap.Damp) }, enabled)
                }
            }
            val watered = stringResource(if (answer?.dry == false) R.string.wp_water_watered_anyway else doneLabel(card))
            val action = feed?.name?.let { stringResource(R.string.wp_water_done_with_feed, watered, it) } ?: watered
            if (!card.top || answer?.dry == true) PrimaryButton(action, enabled, { tap(card, WaterTap.Water) })
            else QuietButton(action, enabled, { tap(card, WaterTap.Water) })
            if (card.row != null && book.options.isNotEmpty()) {
                FeedPicker(stringResource(if (feed == null) R.string.wp_water_add_feed_for else R.string.wp_water_change_feed_for, name),
                    book.options, feed, false, v.picker == card.key, enabled,
                    { change(v.copy(picker = if (v.picker == card.key) null else card.key)) },
                    { pick -> change(v.copy(picker = null, choices = v.choices.copy(overrides = v.choices.overrides + (card.subject.id to pick)))) })
            }
        }
    }
}

@Composable
private fun CardFacts(book: WaterBook, card: WaterCard, check: WaterCheck, answer: PassAnswer?) {
    val units = LocalUnits.current
    val raw = card.row?.let { book.rawPlants[it.plant.id]?.data }
    val type = raw?.webField("waterType") as? JsonPrimitive
    when (type?.takeIf { it.isString }?.content?.lowercase()) {
        "rain" -> Muted(stringResource(R.string.wp_water_type_rain))
        "demineralised" -> Muted(stringResource(R.string.wp_water_type_demineralised))
    }
    val dry = units.boxed("dryWeightGrams", raw?.webField("dryWeightGrams"))
    if (dry.isNotEmpty()) Muted(stringResource(R.string.wp_weight_dry_at,
        stringResource(if (units.inches) R.string.wp_pot_ounces else R.string.wp_pot_grams, dry)))
    if (!card.top) {
        Muted(stringResource(if (card.row?.form == WateringForm.Reservoir) R.string.wp_water_check_reservoir else R.string.wp_water_check_water))
        val fill = units.boxed("reservoirFillCm", raw?.webField("reservoirFillCm"))
        if (card.row?.form == WateringForm.Reservoir && fill.isNotEmpty()) Muted(stringResource(R.string.wp_reservoir_fill_meta,
            stringResource(if (units.inches) R.string.wp_fill_inches else R.string.wp_fill_centimetres, fill)))
    } else if (answer != null) {
        Muted(if (answer.reading != null) stringResource(if (answer.dry) R.string.wp_water_meta_dry_reading else R.string.wp_water_meta_damp_reading,
            checkNotNull(answer.reading)) else stringResource(if (answer.dry) R.string.wp_water_meta_dry_touch else R.string.wp_water_meta_damp))
        return
    } else if (card.row != null && check == WaterCheck.Meter) {
        book.lastReading(card)?.let { Muted(stringResource(R.string.wp_round_last_reading, checkNotNull(it.moisture), ago(it.occurredOn.daysUntil(book.day)))) }
    }
    book.lastWater(card)?.let {
        Muted(stringResource(when (card.row?.form) {
            WateringForm.Reservoir -> R.string.wp_watering_refilled_ago
            WateringForm.InWater -> R.string.wp_watering_topped_up_ago
            else -> R.string.wp_watering_watered_ago
        }, ago(it.daysUntil(book.day))))
    }
}

@Composable
private fun ago(n: Int) = when {
    n <= 0 -> stringResource(R.string.today_days_ago_today)
    n == 1 -> stringResource(R.string.today_days_ago_yesterday)
    else -> stringResource(R.string.today_days_ago_many, n)
}
