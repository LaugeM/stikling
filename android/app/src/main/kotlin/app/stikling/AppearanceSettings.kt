package app.stikling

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
    onOpenRooms: () -> Unit, onOpenSettings: () -> Unit, onHelp: (MoreHelp) -> Unit,
    onOpenCareIntervals: () -> Unit = {},
    onOpenWishlist: () -> Unit = {},
    onOpenPots: () -> Unit = {},
    onOpenCareKinds: () -> Unit = {},
    onOpenMeasureKinds: () -> Unit = {},
    onOpenOrders: () -> Unit = {},
    onOpenAway: () -> Unit = {},
    onOpenSupplies: () -> Unit = {},
    photos: @Composable () -> Unit = {},
    onOpenProblems: () -> Unit = {},
    removal: RemoveFromPhone? = null,
) {
    SettingsPage {
        SettingsTitle(R.string.more)
        Account(account, signIn, sync, removal)
        if (sync.signedIn) SyncSection(sync, refresh)
        HelpRow(R.string.problems_pests_title, onOpenProblems)
        HelpRow(R.string.rooms_title, onOpenRooms)
        HelpRow(R.string.wishes_wishlist_title, onOpenWishlist)
        if (sync.active?.canEdit == true) HelpRow(R.string.pots_title, onOpenPots)
        HelpRow(R.string.orders_list_title, onOpenOrders)
        HelpRow(R.string.supplies_supplies_back_to_supplies, onOpenSupplies)
        HelpRow(R.string.ci_title, onOpenCareIntervals)
        if (sync.active?.canEdit == true) {
            HelpRow(R.string.own_kinds_care_title, onOpenCareKinds)
            HelpRow(R.string.own_kinds_measure_title, onOpenMeasureKinds)
        }
        HelpRow(R.string.away_title, onOpenAway)
        photos()
        HelpRow(R.string.settings, onOpenSettings)
        MoreHelpRows(onHelp, signedIn = sync.signedIn)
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
    notifications: @Composable () -> Unit = {},
) {
    val checked = available && systemColours
    SettingsPage {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.settings)
        collections()
        SettingsHeading(R.string.appearance)
        SettingSwitch(
            R.string.system_colours, if (available) R.string.system_colours_detail else R.string.system_colours_unavailable,
            checked, enabled = available, change = onSystemColoursChanged,
        )
        val page = personal?.ui?.page
        if (personal != null && page != null) {
            UnitSettings(personal, page)
            TodaySettings(personal, page)
            WhereSettings(personal, page)
            PlantSettings(personal, page)
        } else if (personal?.ui?.unreadable == true) UnreadableSettings()
        notifications()
        if (personal != null && page != null) PestSettings(personal, page)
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
