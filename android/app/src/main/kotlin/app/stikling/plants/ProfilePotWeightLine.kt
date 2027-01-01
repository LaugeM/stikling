package app.stikling.plants

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import app.stikling.R
import app.stikling.core.plants.ProfilePotWeights
import app.stikling.settings.LocalUnits
import java.util.Locale

@Composable
internal fun ProfilePotWeightLine(weights: ProfilePotWeights) {
    val language = stringResource(R.string.today_language)
    val formats = remember(language) { ProfileAmountFormats(Locale.forLanguageTag(language)) }
    val ounces = LocalUnits.current.inches
    val unit = stringResource(if (ounces) R.string.plant_harvest_ounce else R.string.plant_harvest_gram)
    fun format(value: Int) = "${formats.weight(value.toBigDecimal(), ounces)} $unit"
    val dry = weights.dry?.let(::format)
    val watered = weights.watered?.let(::format)
    val line = when {
        dry != null && watered != null -> stringResource(R.string.r22_pot_weight_both, dry, watered)
        dry != null -> stringResource(R.string.r22_pot_weight_dry, dry)
        watered != null -> stringResource(R.string.r22_pot_weight_watered, watered)
        else -> return
    }
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.r22_pot_weight_title), style = MaterialTheme.typography.titleSmall)
        Text(line)
        if (weights.beforeRepot) Text(stringResource(R.string.r22_pot_weight_old),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
