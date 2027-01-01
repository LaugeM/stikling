package app.stikling.plants

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.money.showMoney
import app.stikling.core.plants.PlantYield

/** One wrapping, read-only sentence; the web shows no symbol or thousands separators. */
@Composable
internal fun PlantYieldLine(amounts: PlantYield) {
    val language = stringResource(R.string.today_language)
    val cost = amounts.cost?.let { showMoney(it, language) }
    val income = amounts.broughtIn?.let { showMoney(it, language) }
    val words = when {
        cost != null && income != null -> stringResource(R.string.plant_yield_both, cost, income)
        cost != null -> stringResource(R.string.plant_yield_cost, cost)
        income != null -> stringResource(R.string.plant_yield_income, income)
        else -> return
    }
    Text(words)
}
