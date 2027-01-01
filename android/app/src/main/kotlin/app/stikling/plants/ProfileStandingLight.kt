package app.stikling.plants

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import app.stikling.R
import app.stikling.core.model.LightLevel
import app.stikling.core.problems.LightFit
import app.stikling.core.plants.ProfileLightFacts

@Composable
internal fun ProfileStandingLight(light: ProfileLightFacts) {
    val stands = light.stands
    val likes = light.likes
    if (stands == null && likes == null) return
    @Composable
    fun label(value: Int): String = when (LightLevel.entries.getOrNull(value)) {
        LightLevel.Low -> stringResource(R.string.plant_form_light_low)
        LightLevel.Medium -> stringResource(R.string.plant_form_light_medium)
        LightLevel.BrightIndirect -> stringResource(R.string.plant_form_light_bright)
        LightLevel.DirectSun -> stringResource(R.string.plant_form_light_direct)
        null -> value.toString()
    }
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        if (stands != null) {
            Text(stringResource(R.string.r22_profile_light), style = MaterialTheme.typography.titleSmall)
            Text(label(stands))
        }
        if (likes != null) {
            Text(stringResource(R.string.r22_profile_likes), style = MaterialTheme.typography.titleSmall)
            Text(label(likes))
        }
        val mismatch = when (light.fit) {
            LightFit.Darker -> R.string.r22_profile_light_darker
            LightFit.Brighter -> R.string.r22_profile_light_brighter
            null -> null
        }
        if (mismatch != null) Text(stringResource(mismatch), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
