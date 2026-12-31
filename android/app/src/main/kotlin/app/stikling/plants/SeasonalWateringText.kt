package app.stikling.plants

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.care.DayRange
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringSeasons

@Composable
internal fun seasonalWateringText(seasons: WateringSeasons, form: WateringForm) = stringResource(
    when (form) {
        WateringForm.TopWatered -> R.string.plant_seasons_watered
        WateringForm.Reservoir -> R.string.plant_seasons_refilled
        WateringForm.InWater -> R.string.plant_seasons_topped_up
    }, days(seasons.brighter), days(seasons.darker),
)

@Composable
private fun days(range: DayRange) = if (range.low == range.high)
    pluralStringResource(R.plurals.plant_seasons_days, range.high, range.high)
else stringResource(R.string.plant_seasons_range, range.low, range.high)
