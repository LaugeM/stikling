package app.stikling.plants

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.PlantHarvest
import app.stikling.settings.LocalUnits
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlinx.datetime.LocalDate

/** Read-only for everyone. The entire line wraps and the screen reader gets the label and values together. */
@Composable
internal fun HarvestLine(harvest: PlantHarvest, today: LocalDate, text: DiaryText) {
    Column(Modifier.padding(top = 10.dp).semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.plants_care_harvested), style = MaterialTheme.typography.titleSmall)
        Text("${text.ago(minOf(harvest.last, today), today)} · ${text.harvestDate(harvest.last)}")
        if (harvest.count > 0) Text(yearText(harvest), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun yearText(year: PlantHarvest): String {
    val englishOrDanish = stringResource(R.string.today_language)
    val formats = remember(englishOrDanish) { ProfileAmountFormats(Locale.forLanguageTag(englishOrDanish)) }
    val ounces = LocalUnits.current.inches
    val weight = year.grams?.toBigDecimal()?.takeIf { it.signum() > 0 }?.let {
        val unit = stringResource(if (ounces) R.string.plant_harvest_ounce else R.string.plant_harvest_gram)
        "${formats.weight(it, ounces)} $unit"
    }
    val pieces = year.pieces?.toBigDecimal()?.takeIf { it.signum() > 0 }?.let {
        stringResource(if (it.compareTo(BigDecimal.ONE) == 0) R.string.plant_harvest_piece_one
            else R.string.plant_harvest_piece_other, formats.amount(it))
    }
    val amounts = if (weight != null && pieces != null) stringResource(R.string.plant_harvest_and, weight, pieces)
        else weight ?: pieces
    return when {
        amounts == null && year.count == 1 -> stringResource(R.string.plant_harvest_count_one)
        amounts == null -> stringResource(R.string.plant_harvest_count_other, year.count.toString())
        year.count == 1 -> stringResource(R.string.plant_harvest_total_one, amounts)
        else -> stringResource(R.string.plant_harvest_total_other, amounts, year.count.toString())
    }
}

internal class ProfileAmountFormats(locale: Locale) {
    private val symbols = DecimalFormatSymbols.getInstance(locale)
    private val decimal = DecimalFormat("#,##0.##", symbols).apply { roundingMode = RoundingMode.HALF_UP }
    private val tenths = DecimalFormat("#,##0.0", symbols).apply { roundingMode = RoundingMode.HALF_UP }

    fun amount(value: BigDecimal): String = decimal.format(value)

    // Weights.Grams: imperial uses a single decimal; pieces are never converted.
    fun weight(grams: BigDecimal, ounces: Boolean): String = if (ounces)
        tenths.format(grams.divide(BigDecimal("28.349523125"), 1, RoundingMode.HALF_UP))
    else amount(grams)
}
