package app.stikling

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val SyncStatus.failureMessage: Int
    get() = when {
        tooOld -> R.string.sync_too_old
        unreachable -> R.string.sync_unreachable
        else -> R.string.sync_failed
    }

/** Says on Today that nothing is sent before the app is updated. */
@Composable
internal fun TooOldCard(modifier: Modifier = Modifier) = SyncCard(R.string.sync_too_old, modifier)

/** Says in the plant list that plants from before the sign-in are still here, where they are missed. */
@Composable
internal fun SignedOutLeftCard(modifier: Modifier = Modifier) = SyncCard(R.string.sync_signed_out_left, modifier)

@Composable
private fun SyncCard(text: Int, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
        Text(stringResource(text), Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun SyncSection(status: SyncStatus, refresh: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.sync_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        val time = status.lastSuccess
        val locale = LocalConfiguration.current.locales[0]
        val formats = displayFormats
        val clock = remember(locale, formats.clock) { DateTimeFormatter.ofPattern(formats.timePattern, locale) }
        val dates = remember(locale, formats.dates) { formats.fullDate(locale) }
        val zone = ZoneId.systemDefault()
        val lastSync = time?.let { Instant.ofEpochMilli(it).atZone(zone) }
        // One block that stays on screen, so a finished or failed sync is read out
        Column(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(when {
                lastSync == null -> stringResource(R.string.sync_never)
                lastSync.toLocalDate() == LocalDate.now(zone) -> stringResource(R.string.sync_at, clock.format(lastSync))
                else -> stringResource(R.string.sync_on, dates.format(lastSync))
            })
            status.pending?.let { Text(stringResource(R.string.sync_pending, it)) }
            if (status.failed) {
                Text(stringResource(status.failureMessage), color = MaterialTheme.colorScheme.error)
            }
            if (status.refusedMedia > 0) {
                Text(pluralStringResource(R.plurals.sync_refused_media, status.refusedMedia, status.refusedMedia))
            }
            if (status.signedOutLeft) Text(stringResource(R.string.sync_signed_out_left))
        }
        OutlineButton(onClick = refresh, enabled = !status.running, shape = ButtonDefaults.outlinedShape) {
            Text(stringResource(when {
                status.running -> R.string.sync_running
                status.failed -> R.string.sync_retry
                else -> R.string.sync_now
            }))
        }
    }
}
