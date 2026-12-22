package app.stikling

import androidx.compose.foundation.clickable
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
import app.stikling.account.SignIn

@Composable
internal fun MorePage(
    account: AccountSession, signIn: SignIn, sync: SyncStatus, refresh: () -> Unit,
    onOpenRooms: () -> Unit, onOpenSettings: () -> Unit, onHelp: (MoreHelp) -> Unit,
    onOpenCareIntervals: () -> Unit = {},
) {
    SettingsPage {
        SettingsTitle(R.string.more)
        Account(account, signIn)
        if (sync.signedIn) SyncSection(sync, refresh)
        ListItem(modifier = Modifier.clickable(role = Role.Button, onClick = onOpenRooms)) {
            Text(stringResource(R.string.rooms_title))
        }
        ListItem(modifier = Modifier.clickable(role = Role.Button, onClick = onOpenCareIntervals)) {
            Text(stringResource(R.string.ci_title))
        }
        ListItem(modifier = Modifier.clickable(role = Role.Button, onClick = onOpenSettings)) {
            Text(stringResource(R.string.settings))
        }
        MoreHelpRows(onHelp)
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
