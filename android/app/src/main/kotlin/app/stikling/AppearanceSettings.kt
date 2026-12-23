package app.stikling

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.account.Account
import app.stikling.account.AccountSession
import app.stikling.account.RemoveFromPhone
import app.stikling.account.SignIn

@Composable
internal fun MorePage(
    account: AccountSession, signIn: SignIn, sync: SyncStatus, refresh: () -> Unit,
    onOpenRooms: () -> Unit, onOpenSettings: () -> Unit, onHelp: (MoreHelp) -> Unit,
    onOpenCareIntervals: () -> Unit = {},
    onOpenWishlist: () -> Unit = {},
    onOpenCareKinds: () -> Unit = {},
    onOpenMeasureKinds: () -> Unit = {},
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
        HelpRow(R.string.ci_title, onOpenCareIntervals)
        if (sync.active?.canEdit == true) {
            HelpRow(R.string.own_kinds_care_title, onOpenCareKinds)
            HelpRow(R.string.own_kinds_measure_title, onOpenMeasureKinds)
        }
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
    notifications: @Composable () -> Unit = {},
) {
    val checked = available && systemColours
    SettingsPage {
        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.settings)
        collections()
        Text(
            stringResource(R.string.appearance),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        ListItem(
            modifier = Modifier.toggleable(
                checked, enabled = available, role = Role.Switch, onValueChange = onSystemColoursChanged,
            ),
            supportingContent = {
                Text(stringResource(if (available) R.string.system_colours_detail else R.string.system_colours_unavailable))
            },
            trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = available) },
        ) {
            Text(stringResource(R.string.system_colours))
        }
        notifications()
    }
}

@Composable
internal fun SettingsPage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.widthIn(max = 560.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

@Composable
internal fun SettingsTitle(text: Int) {
    Text(
        stringResource(text),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
    )
}
