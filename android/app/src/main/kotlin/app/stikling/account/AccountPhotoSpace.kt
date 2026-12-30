package app.stikling.account

import android.content.res.Resources
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.sync.PhotoUsage
import java.text.NumberFormat

/** Account.razor's four-fifths threshold, without multiplying a Long and overflowing. */
internal fun PhotoUsage.showOnAccount() = limitBytes > 0 && usedBytes >= limitBytes - limitBytes / 5

@Composable
internal fun AccountPhotoSpace(usage: PhotoUsage?) {
    if (usage?.showOnAccount() != true) return
    val resources = LocalResources.current
    Text(stringResource(R.string.round_camera_usage, resources.photoSize(usage.usedBytes),
        resources.photoSize(usage.limitBytes)), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The web's Labels.Bytes uses powers of 1024, at most one decimal for KB/MB and two for GB. */
internal fun Resources.photoSize(bytes: Long): String {
    val kib = 1024L
    val (unit, divisor) = when {
        bytes < kib -> R.string.round_camera_b to 1L
        bytes < kib * kib -> R.string.round_camera_kb to kib
        bytes < kib * kib * kib -> R.string.round_camera_mb to kib * kib
        else -> R.string.round_camera_gb to kib * kib * kib
    }
    val number = NumberFormat.getNumberInstance(configuration.locales[0]).apply {
        isGroupingUsed = false
        maximumFractionDigits = if (unit == R.string.round_camera_gb) 2 else 1
    }
    return getString(unit, number.format(bytes.toDouble() / divisor))
}
