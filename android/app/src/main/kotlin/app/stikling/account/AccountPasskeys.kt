package app.stikling.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.HelpMessage
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.browserLink
import app.stikling.tryToOpen

internal const val AccountPage = "https://stikling.app/account"

/**
 * Passkeys belong to the sign-in page, which the app opens in the browser. The app's own sign-in can't change them,
 * so this leads to the account page on the web.
 */
@Composable
internal fun AccountPasskeys() {
    val context = LocalContext.current
    var noBrowser by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.account_passkeys_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.account_passkeys_hint), style = MaterialTheme.typography.bodyMedium)
        OutlineButton(onClick = { noBrowser = !context.tryToOpen(browserLink(AccountPage)) }, shape = ButtonDefaults.outlinedShape) {
            Text(stringResource(R.string.account_passkeys_open))
        }
        if (noBrowser) HelpMessage(stringResource(R.string.more_no_browser, AccountPage))
    }
}
