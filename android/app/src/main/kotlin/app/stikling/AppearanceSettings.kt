package app.stikling

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.account.Account
import app.stikling.account.AccountSession
import app.stikling.account.RemoveFromPhone
import app.stikling.account.SignIn
import app.stikling.settings.PersonalSettings
import app.stikling.settings.PestSettings
import app.stikling.settings.PlantSettings
import app.stikling.settings.SettingSwitch
import app.stikling.settings.SettingsHeading
import app.stikling.settings.TodaySettings
import app.stikling.settings.UnitSettings
import app.stikling.settings.UnreadableSettings
import app.stikling.settings.WhereSettings
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun MorePage(
    account: AccountSession, signIn: SignIn, sync: SyncStatus, refresh: () -> Unit,
    onOpen: (MoreDestination) -> Unit,
    photos: @Composable () -> Unit = {},
    pests: @Composable () -> Unit = {},
    removal: RemoveFromPhone? = null,
    onePlant: (() -> Unit)? = null,
    goRound: (() -> Unit)? = null,
) {
    SettingsPage {
        SettingsTitle(R.string.more)
        Account(account, signIn, sync, removal)
        if (sync.signedIn) SyncSection(sync, refresh)
        HelpRow(R.string.people_title, { onOpen(MoreDestination.People) })
        HelpRow(R.string.settings, { onOpen(MoreDestination.Settings) },
            R.string.settings_sync_problem.takeIf { sync.signedIn && (sync.failed || sync.tooOld || sync.refusedMedia > 0) })
        HelpRow(R.string.guides_help_help, { onOpen(HelpPage) })
        val groups = moreEntries.filter { it.title != R.string.guides_help_help && it.isFor(sync.active) }.groupBy { it.group }
        for (group in MoreGroup.entries) {
            val rows = groups[group].orEmpty()
            if (rows.isEmpty()) continue
            Text(
                stringResource(group.heading).uppercase(),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (row in rows) when (row.title) {
                R.string.problems_pests_title -> pests()
                R.string.photos_title -> photos()
                R.string.round_one -> onePlant?.let { HelpRow(row.title, it) }
                R.string.round_going_round -> goRound?.let { HelpRow(row.title, it) }
                else -> HelpRow(row.title, { onOpen(checkNotNull(row.page)()) })
            }
        }
        MoreHelpRows(onOpen, signedIn = sync.signedIn)
    }
}

@Composable
internal fun AppearanceSettings(
    systemColours: Boolean,
    available: Boolean,
    onSystemColoursChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
    collections: @Composable () -> Unit = {},
    /** Null until the person's own settings can be changed. [notifications] says why. */
    personal: PersonalSettings? = null,
    about: @Composable () -> Unit = {},
    notifications: @Composable () -> Unit = {},
    todayLinks: @Composable () -> Unit = {},
    plantLinks: @Composable () -> Unit = {},
    calendar: @Composable () -> Unit = {},
) {
    val anchors = remember { SettingsPart.entries.associateWith { BringIntoViewRequester() } }
    val checked = available && systemColours
    SettingsPage {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.settings)
        val page = personal?.ui?.page
        val hasPersonal = personal != null && page != null
        SectionJump(SettingsPart.entries.filter { hasPersonal || it in listOf(SettingsPart.Look,
            SettingsPart.Data, SettingsPart.Notifications, SettingsPart.About) }, anchors)
        SettingsAnchor(SettingsPart.Data, anchors) { collections() }
        SettingsAnchor(SettingsPart.Look, anchors) {
            SettingsHeading(R.string.appearance)
            SettingSwitch(
                R.string.system_colours, if (available) R.string.system_colours_detail else R.string.system_colours_unavailable,
                checked, enabled = available, change = onSystemColoursChanged,
            )
            if (personal != null && page != null) UnitSettings(personal, page)
            else if (personal?.ui?.unreadable == true) UnreadableSettings()
        }
        if (personal != null && page != null) {
            SettingsAnchor(SettingsPart.Today, anchors) { TodaySettings(personal, page); todayLinks() }
            SettingsAnchor(SettingsPart.Where, anchors) { WhereSettings(personal, page) }
            SettingsAnchor(SettingsPart.Plants, anchors) { PlantSettings(personal, page); plantLinks() }
        }
        SettingsAnchor(SettingsPart.Notifications, anchors) { notifications(); calendar() }
        if (personal != null && page != null) SettingsAnchor(SettingsPart.Pests, anchors) { PestSettings(personal, page) }
        SettingsAnchor(SettingsPart.About, anchors) {
            SettingsHeading(R.string.settings_part_about)
            about()
        }
    }
}

@Composable
internal fun SettingsPage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var touched by remember { mutableStateOf(false) }
    Column(
        // The room for the keyboard is outside the scroll, so the box that is typed in is moved above it
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touched = true
            }
        }.imePadding().widthIn(max = 560.dp).fillMaxWidth()
            .verticalScroll(rememberPageScroll { touched }).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

/**
 * The place on the page, also after Android has stopped the app. The page is short until its settings are read, which
 * would move it to the top, so it goes back to its place when there is room for it. It never moves under a person who
 * has touched it, or long after it was opened.
 */
@Composable
private fun rememberPageScroll(touched: () -> Boolean): ScrollState {
    val scroll = rememberScrollState()
    var place by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scroll) {
        val from = place
        if (from > 0) {
            // No limit is known before the page has been laid out
            val room = withTimeoutOrNull(10.seconds) {
                snapshotFlow { if (touched() || scroll.isScrollInProgress) null else scroll.maxValue }
                    .first { it == null || it != Int.MAX_VALUE && it >= from }
            }
            if (room != null) scroll.scrollTo(from)
        }
        snapshotFlow { scroll.value }.collect { place = it }
    }
    return scroll
}

@Composable
internal fun SettingsTitle(text: Int) {
    Text(
        stringResource(text),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
    )
}
