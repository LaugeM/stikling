package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.plantform.TextBox

/** What the three dots on a plant's page can do. */
internal class PlantMenu(
    val young: (() -> Unit)?, /** Null while the plant can't be marked here. */ val gone: ((PlantStatus) -> Unit)?, val back: (() -> Unit)?,
)

/** The things to do with a plant that aren't needed every day, one row for each. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlantMenuSheet(status: PlantStatus?, menu: PlantMenu, busy: Boolean, close: () -> Unit) {
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(stringResource(R.string.plant_form_actions), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            menu.young?.let { MenuRow(R.drawable.ic_sprout, R.string.plant_form_young, stringResource(R.string.plant_form_young_hint), !busy, it) }
            menu.gone?.let { gone ->
                if (status == PlantStatus.Active) {
                    MenuRow(R.drawable.ic_parcel, R.string.plant_form_gone_given, stringResource(R.string.plant_form_gone_given_hint), !busy) { gone(PlantStatus.GivenAway) }
                    MenuRow(R.drawable.ic_wilting_leaf, R.string.plant_form_gone_died, stringResource(R.string.plant_form_gone_died_hint), !busy) { gone(PlantStatus.Died) }
                } else if (status != null) {
                    MenuRow(R.drawable.ic_edit, R.string.plant_form_gone_change, null, !busy) { gone(status) }
                    menu.back?.let { MenuRow(R.drawable.ic_plants, R.string.plant_form_gone_back, stringResource(R.string.plant_form_gone_back_hint), !busy, it) }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: Int, title: Int, note: String?, enabled: Boolean, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = open).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            if (note != null) Meta(note)
        }
    }
}

/** How a plant left: it died, or it was given away or sold. */
@Composable
internal fun GoneSheet(form: PlantDeparture, busy: Boolean, problem: SaveProblem?, change: (PlantDeparture) -> Unit, close: () -> Unit, submit: () -> Unit) {
    val died = form.status == PlantStatus.Died
    val sold = form.status == PlantStatus.Sold
    val button = stringResource(when (form.status) {
        PlantStatus.Died -> R.string.plant_form_gone_mark_died
        PlantStatus.Sold -> R.string.plant_form_gone_mark_sold
        else -> R.string.plant_form_gone_mark_given
    })
    Sheet(stringResource(R.string.plant_form_gone_menu), button, form.priceProblem == null, busy, problem, close, submit) {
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
            Choices(R.string.plant_form_gone_what_group) {
                Choice(!sold, stringResource(R.string.plant_form_gone_status_given)) { change(form.to(PlantStatus.GivenAway)) }
                Choice(sold, stringResource(R.string.plant_form_gone_status_sold)) { change(form.to(PlantStatus.Sold)) }
            }
            words("leftTo", if (sold) R.string.plant_form_gone_bought else R.string.plant_form_gone_got)
            words("leftFor", if (sold) R.string.plant_form_gone_sold_for else R.string.plant_form_gone_swapped_for,
                if (sold) R.string.plant_form_gone_sold_example else R.string.plant_form_gone_swapped_example)
            if (sold) TextBox(form.price.let { if (stringResource(R.string.today_language) == "da" && form.typedPrice == null) it.replace('.', ',') else it },
                { change(form.price(it)) }, stringResource(R.string.plant_form_optional, stringResource(R.string.plant_form_gone_price)),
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
    }
}
