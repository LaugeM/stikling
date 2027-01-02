package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.plantform.TextBox

/** How a plant left: it died, or it was given away or sold. */
@Composable
internal fun GoneSheet(form: PlantDeparture, busy: Boolean, problem: SaveProblem?, change: (PlantDeparture) -> Unit, changed: Boolean, close: () -> Unit,
                       newer: @Composable () -> Unit = {}, stocktakePlant: String? = null, openStocktakePlant: (() -> Unit)? = null, submit: () -> Unit) {
    val died = form.status == PlantStatus.Died
    val sold = form.status == PlantStatus.Sold
    val button = stringResource(when (form.status) {
        PlantStatus.Died -> R.string.plant_form_gone_mark_died
        PlantStatus.Sold -> R.string.plant_form_gone_mark_sold
        else -> R.string.plant_form_gone_mark_given
    })
    Sheet(stringResource(if (stocktakePlant == null) R.string.plant_form_gone_menu else R.string.stocktake_mark_as_gone),
        button, form.priceProblem == null, busy, problem, close, submit, changed, holds = stocktakePlant != null) {
        if (stocktakePlant != null) {
            if (openStocktakePlant == null) Text(stocktakePlant, style = MaterialTheme.typography.titleMedium)
            else app.stikling.rooms.LinkButton(stocktakePlant, openStocktakePlant, enabled = !busy)
            Choices(R.string.plant_form_gone_what_group) {
                for (value in listOf(PlantStatus.Died, PlantStatus.GivenAway, PlantStatus.Sold)) {
                    val label = when (value) {
                        PlantStatus.Died -> R.string.plants_status_died
                        PlantStatus.GivenAway -> R.string.plant_form_gone_status_given
                        else -> R.string.plant_form_gone_status_sold
                    }
                    Choice(form.status == value, stringResource(label)) { change(form.to(value)) }
                }
            }
        }
        @Composable
        fun words(key: String, label: Int, example: Int? = null) = TextBox(form.text(key), { change(form.write(key, it)) },
            stringResource(R.string.plant_form_optional, stringResource(label)), example = example?.let { stringResource(it) })
        if (died) {
            Choices(R.string.plant_form_gone_how_left) {
                for (reason in listOf(null) + PlantFormDraft.leftBecause) Choice(form.choice("leftBecause") == reason, stringResource(when (reason) {
                    "LostTrack" -> R.string.plant_form_gone_lost_track
                    "Culled" -> R.string.plant_form_gone_culled
                    "Pests" -> R.string.plant_form_gone_pests
                    else -> R.string.plant_form_gone_died
                })) { change(form.pick("leftBecause", reason)) }
            }
            if (form.asksCause) words("causeOfDeath", R.string.plant_form_gone_cause, R.string.plant_form_gone_cause_example)
        } else {
            if (stocktakePlant == null) Choices(R.string.plant_form_gone_what_group) {
                Choice(!sold, stringResource(R.string.plant_form_gone_status_given)) { change(form.to(PlantStatus.GivenAway)) }
                Choice(sold, stringResource(R.string.plant_form_gone_status_sold)) { change(form.to(PlantStatus.Sold)) }
            }
            words("leftTo", if (sold) R.string.plant_form_gone_bought else R.string.plant_form_gone_got)
            words("leftFor", if (sold) R.string.plant_form_gone_sold_for else R.string.plant_form_gone_swapped_for,
                if (sold) R.string.plant_form_gone_sold_example else R.string.plant_form_gone_swapped_example)
            val danish = stringResource(R.string.today_language) == "da"
            if (sold) TextBox(form.priceBox(danish), { change(form.price(it, danish)) }, stringResource(R.string.plant_form_optional, stringResource(R.string.plant_form_gone_price)),
                help = stringResource(R.string.plant_form_gone_price_hint), keyboard = KeyboardType.Decimal, error = when (form.priceProblem) {
                    null -> null
                    PlantFormProblem.SoldPriceNegative -> stringResource(R.string.plant_form_err_sold_price)
                    else -> stringResource(R.string.plant_form_err_not_number)
                })
            if (form.potChoices.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Choices(R.string.plant_form_gone_went_with) {
                    for (pots in form.potChoices) Choice(form.potsTaken == pots, stringResource(when (pots) {
                        "None" -> R.string.plant_form_gone_only_plant
                        "Inner" -> R.string.plant_form_gone_with_pot
                        else -> if (form.hasPot) R.string.plant_form_gone_with_both else R.string.plant_form_gone_with_outer
                    })) { change(form.pick("potsTaken", pots)) }
                }
                Meta(stringResource(R.string.plant_form_gone_pots_note))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Choices(R.string.plant_form_gone_again) {
                for (answer in PlantFormDraft.getAgain) Choice(form.choice("getAgain") == answer, stringResource(when (answer) {
                    "Yes" -> R.string.plant_form_gone_again_yes
                    "Maybe" -> R.string.plant_form_gone_again_maybe
                    else -> R.string.plant_form_gone_again_no
                })) { change(form.pick("getAgain", answer)) }
            }
            if (form.choice("getAgain") != null) TextButton({ change(form.pick("getAgain", null)) }) { Text(stringResource(R.string.plant_form_gone_clear)) }
        }
        if (form.choice("getAgain") != null) words("getAgainWhy", R.string.plant_form_gone_why)
        newer()
    }
}
