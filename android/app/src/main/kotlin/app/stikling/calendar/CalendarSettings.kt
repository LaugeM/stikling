package app.stikling.calendar

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.stikling.Announced
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.core.calendar.CalendarAddress
import app.stikling.core.calendar.CalendarFeed
import app.stikling.core.settings.PersonalSettingsConflict
import app.stikling.rooms.Hint
import app.stikling.settings.SettingsHeading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** After notifications, before pests, and only for the signed-in person (including helpers and viewers). */
@Composable
internal fun CalendarSettings(sync: SyncStatus, retry: () -> Unit) {
    if (!sync.signedIn) return
    Column(Modifier.fillMaxWidth().testTag("calendar-settings"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CalendarSection(sync, retry)
    }
}

@Composable
private fun CalendarSection(sync: SyncStatus, retry: () -> Unit) {
    SettingsHeading(R.string.calendar_section_title)
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val active = sync.calendarRecords
    if (active == null) {
        if (sync.running || !sync.localLoaded) Hint(stringResource(R.string.calendar_checking_account))
        else CalendarUnreachable(false, retry)
        return
    }
    key(active) {
        val actions = remember(active) { app.calendar.forPerson(active) }
        val version by app.calendar.addressVersion.collectAsState()
        CalendarControls(actions, active.person.id, active.space.id, version, sync.lastSuccess)
    }
}

private enum class Confirm { Replace, Off }

@Composable
private fun CalendarControls(actions: CalendarActions, person: String, space: String, addressVersion: Long, synced: Long?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<CalendarPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }
    // What a button beside the link answers is told there, not below the whole list of choices.
    var besideLink by remember { mutableStateOf(false) }
    // Only the confirmation flag is saved, never the secret address or the field displaying it.
    var confirming by rememberSaveable(person, space) { mutableStateOf<Confirm?>(null) }
    var otherGuide by rememberSaveable(person, space) { mutableStateOf(false) }

    fun run(
        loading: Boolean = false, hideOld: Boolean = false, after: (CalendarPage) -> Unit = {},
        change: suspend () -> CalendarPage,
    ) {
        if (busy) return
        busy = true
        unavailable = false
        message = 0
        besideLink = false
        if (loading || hideOld) page = null
        scope.launch {
            try {
                // In particular a POST returns the new secret only once. Finish storing it if the phone turns.
                val result = withContext(NonCancellable + Dispatchers.IO) { change() }
                page = result
                if (result.heldHere && confirming == Confirm.Replace) confirming = null
                if (result.askReplace) confirming = Confirm.Replace
                after(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed answer to a POST/DELETE is ambiguous. Read status; never replay it automatically.
                page = if (loading) null else try {
                    withContext(Dispatchers.IO) { actions.load() }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                unavailable = page == null
                if (!unavailable) message = if (e is PersonalSettingsConflict) R.string.calendar_settings_conflict else R.string.calendar_failed
            } finally { busy = false }
        }
    }

    // A link may have changed on the web while the section remained open. Refresh first, then
    // release only the same, still-current credential to the chosen destination on the UI thread.
    fun useLink(link: CalendarAddress, use: () -> Unit) {
        run(hideOld = true, after = { result ->
            // Without the link there is no button to stand beside either
            besideLink = result.link?.https == link.https && actions.useIfCurrent(link, use)
            if (!besideLink) message = R.string.calendar_failed
        }, change = actions::load)
    }

    LifecycleResumeEffect(actions) {
        run(loading = true, change = actions::load)
        onPauseOrDispose {}
    }
    val shown = page
    // A link turned on again waits for the setting to reach the server. Look again by itself when it has.
    val waits = shown != null && (shown.heldHere || shown.pending)
    var checked by remember { mutableStateOf(synced) }
    LaunchedEffect(synced, waits, busy) {
        // A sync from before it had to wait changes nothing. One that ends while the phone asks may.
        if (!waits && !busy) checked = synced
        else if (waits && !busy && synced != checked) {
            checked = synced
            run(loading = true, change = actions::load)
        }
    }
    when {
        unavailable -> CalendarUnreachable(busy) { run(loading = true, change = actions::load) }
        shown == null -> Hint(stringResource(R.string.calendar_checking_account))
        shown.pending -> {
            Announced { Text(stringResource(if (shown.on) R.string.calendar_pending_on else R.string.calendar_pending_off)) }
            OutlinedButton({ run(loading = true, change = actions::load) }, enabled = !busy) {
                Text(stringResource(R.string.calendar_try_again))
            }
        }
        !shown.on -> {
            Hint(stringResource(R.string.calendar_intro))
            Button({ run { actions.make() } }, enabled = !busy) { Text(stringResource(R.string.calendar_get_link)) }
        }
        else -> {
            val link = shown.link?.takeIf { shown.addressVersion == addressVersion }
            // This phone still owns an address: the last observed settings (or a newer device
            // revision) keep it private. Let the person CHECK it here without replacing it.
            val checkAgain = shown.heldHere || shown.link != null && link == null
            if (checkAgain) {
                Announced { Hint(stringResource(R.string.calendar_held_hint)) }
                OutlinedButton({ run(loading = true, change = actions::load) }, enabled = !busy) {
                    Text(stringResource(R.string.calendar_try_again))
                }
            } else if (link == null) Hint(stringResource(R.string.calendar_no_link_hint))
            else {
                Text(stringResource(R.string.calendar_link_label), style = MaterialTheme.typography.labelLarge)
                // Plain read-only, wrapping text, not an editable/autofillable field or a saveable TextFieldValue.
                Text(link.https)
                val label = stringResource(R.string.calendar_link_label)
                Button({ useLink(link) {
                    message = if (copyCalendar(context, label, link)) R.string.calendar_copied else R.string.calendar_failed
                } }, enabled = !busy) { Text(stringResource(R.string.calendar_copy)) }
                if (message != 0 && besideLink) Announced { Text(stringResource(message)) }
                OutlinedButton({ useLink(link) {
                    if (!openCalendar(context, link, true)) message = R.string.calendar_failed
                } }, enabled = !busy) {
                    Text(stringResource(R.string.calendar_add_to_google))
                }
                OutlinedButton({ otherGuide = !otherGuide }, enabled = !busy) { Text(stringResource(R.string.calendar_other_apps)) }
                if (otherGuide) {
                    Hint(stringResource(R.string.calendar_other_guide))
                    OutlinedButton({ useLink(link) {
                        message = when {
                            !copyCalendar(context, label, link) -> R.string.calendar_failed
                            openCalendar(context, link, false) -> R.string.calendar_copied
                            else -> R.string.calendar_other_not_found
                        }
                    } }, enabled = !busy) { Text(stringResource(R.string.calendar_copy_and_open)) }
                }
                Hint(stringResource(R.string.calendar_link_hint))
            }
            val question = confirming.takeUnless { checkAgain && it == Confirm.Replace }
            if (question == null) {
                if (!checkAgain) OutlinedButton({ message = 0; confirming = Confirm.Replace }, enabled = !busy) {
                    Text(stringResource(R.string.calendar_new_link))
                }
                OutlinedButton({ message = 0; confirming = Confirm.Off }, enabled = !busy) { Text(stringResource(R.string.calendar_turn_off)) }
            } else {
                val replace = question == Confirm.Replace
                Announced { Text(stringResource(if (replace) R.string.calendar_confirm_new_link else R.string.calendar_confirm_turn_off)) }
                OutlinedButton({
                    confirming = null
                    otherGuide = false
                    run(hideOld = true) { if (replace) actions.make(replace = true) else actions.off() }
                }, enabled = !busy) { Text(stringResource(if (replace) R.string.calendar_new_link else R.string.calendar_turn_off)) }
                TextButton({ confirming = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) }
            }
            SettingsHeading(R.string.calendar_show_title)
            for (part in CalendarFeed.parts) {
                val checked = part !in shown.leftOut
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(checked, enabled = !busy, role = Role.Checkbox) { value ->
                            run { actions.setShown(part, value) }
                        },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked, onCheckedChange = null, enabled = !busy)
                    Text(stringResource(partLabel(part)), Modifier.weight(1f))
                }
            }
            Hint(stringResource(R.string.calendar_show_hint))
        }
    }
    if (message != 0 && !(besideLink && page?.link != null)) Announced { Text(stringResource(message)) }
}

@Composable
private fun CalendarUnreachable(busy: Boolean, retry: () -> Unit) {
    Announced { Hint(stringResource(R.string.calendar_unreachable)) }
    OutlinedButton(retry, enabled = !busy) { Text(stringResource(R.string.calendar_try_again)) }
}

private fun partLabel(key: String) = when (key) {
    "round" -> R.string.calendar_part_round
    "soil" -> R.string.calendar_part_soil
    "care" -> R.string.calendar_part_care
    "pests" -> R.string.calendar_part_pests
    "plants" -> R.string.calendar_part_plants
    "propagations" -> R.string.calendar_part_propagations
    "photos" -> R.string.calendar_part_photos
    else -> error("Unknown calendar part")
}

internal fun copyCalendar(context: Context, label: String, link: CalendarAddress): Boolean = try {
    val clip = ClipData.newPlainText(label, link.https)
    // Prevent Android's clipboard preview from displaying the private address.
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    true
} catch (_: Exception) { false }

internal fun calendarIntent(link: CalendarAddress, google: Boolean): Intent {
    // Older Android releases print the entire path for webcal in the system's activity log.
    // Other apps receive no private data in the intent at all. The person pastes from a sensitive clip.
    val intent = if (google) Intent(Intent.ACTION_VIEW, Uri.parse("https://calendar.google.com/calendar/render").buildUpon()
        .appendQueryParameter("cid", link.webcal).build())
    else Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
    return intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
}

private fun openCalendar(context: Context, link: CalendarAddress, google: Boolean): Boolean = try {
    context.startActivity(calendarIntent(link, google))
    true
} catch (_: Exception) { false }
