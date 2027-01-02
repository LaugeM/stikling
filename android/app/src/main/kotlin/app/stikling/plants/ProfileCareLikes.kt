package app.stikling.plants

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.model.Plant
import app.stikling.core.plants.ProfileCareFacts
import app.stikling.core.today.GoodMonthKind

/**
 * The rows under About that say what a plant likes beyond its light: the water and humidity it wants, the season
 * it grows in with how it rests, and its good months. The light and the light it likes are on the row above, so
 * they are not said here again. A row is left out while its value is not set.
 */
@Composable
internal fun ProfileCareLikes(care: ProfileCareFacts, plant: Plant, fact: @Composable (label: Int, value: String) -> Unit) {
    val words = listWords()
    care.water?.let { value ->
        fact(R.string.plant_form_water, when (value) {
            0 -> stringResource(R.string.plant_describe_water_dry)
            1 -> stringResource(R.string.plant_describe_water_partly)
            2 -> stringResource(R.string.plant_describe_water_moist)
            else -> value.toString()
        })
    }
    care.humidity?.let { value ->
        fact(R.string.plant_form_humidity, when (value) {
            0 -> stringResource(R.string.plant_describe_humidity_low)
            1 -> stringResource(R.string.plant_describe_humidity_medium)
            2 -> stringResource(R.string.plant_describe_humidity_high)
            else -> value.toString()
        })
    }
    care.season?.let { value ->
        val season = when (value) {
            0 -> stringResource(R.string.plant_describe_season_summer)
            1 -> stringResource(R.string.plant_describe_season_winter)
            2 -> stringResource(R.string.plant_describe_season_year)
            else -> value.toString()
        }
        val rest = care.restSaid?.let { how ->
            when (how) {
                0 -> stringResource(R.string.plant_describe_rest_cooler)
                1 -> stringResource(R.string.plant_describe_rest_drier)
                2 -> stringResource(R.string.plant_describe_rest_both)
                3 -> stringResource(R.string.plant_describe_rest_back)
                else -> how.toString()
            }
        }
        fact(R.string.plant_form_season, if (rest == null) season else season + ", " + rest)
    }
    for (kind in GoodMonthKind.entries) {
        val label = when (kind) {
            GoodMonthKind.Cuttings -> R.string.plant_form_month_cuttings
            GoodMonthKind.Repotting -> R.string.plant_form_month_repotting
            GoodMonthKind.Pruning -> R.string.plant_form_month_pruning
            GoodMonthKind.Dividing -> R.string.plant_form_month_dividing
        }
        val picked = plant.goodMonths?.get(kind.name).orEmpty().filter { it in 1..12 }.distinct().sorted()
        if (picked.isNotEmpty()) fact(label, words.months(picked))
    }
}
