package app.stikling.guides

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationType

/**
 * One quiet, local read action; the named page or unfinished form remains under the guide.
 * [tracked] is the plant the guide was opened from, when the end of the guide follows that plant.
 */
@Composable
internal fun CareGuideLink(guide: CareGuide, from: String, medium: GrowingMedium? = null, tracked: TrackedPlant? = null) {
    val label = when (guide) {
        CareGuide.Cutting -> R.string.care_guide_cutting
        CareGuide.SemiHydro -> R.string.care_guide_semi_hydro
        CareGuide.Wick -> R.string.wick_guide_link
        CareGuide.Mixing -> R.string.care_guide_mixing
        CareGuide.CheckingForPests -> R.string.problems_guide_checking_for_pests
    }
    GuideLink(guide.id, stringResource(label), stringResource(R.string.group_guide_back_to, from), medium, tracked)
}

@Composable
internal fun CuttingGuideLink(batch: Propagation, from: String) {
    if (batch.type == PropagationType.Cutting) CareGuideLink(CareGuide.Cutting, from, batch.medium)
}

@Composable
internal fun GuideBookButton(text: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary)) {
        Icon(painterResource(R.drawable.ic_care_guide), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text)
    }
}
