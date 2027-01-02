package app.stikling.account

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.core.sync.PhotoUsage
import app.stikling.StiklingApplication
import app.stikling.OnPhone
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * The sign-in and sign-out under way. It outlives the activity, so turning the phone doesn't
 * drop a sign-in whose code is already spent.
 */
private object AccountActions {
    private val scope = MainScope()

    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)

    fun finishSignIn(session: AccountSession, result: Intent?) {
        busy = true
        failed = false
        scope.launch {
            try {
                session.finishSignIn(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInFailedException) {
                failed = !e.cancelled
                return@launch
            } catch (_: Exception) {
                failed = true
                return@launch
            } finally {
                busy = false
            }
        }
    }

    fun signOut(session: AccountSession) {
        scope.launch { session.signOut() }
    }
}

/** Signing in from any screen. */
internal class SignIn(val busy: Boolean, val failed: Boolean, val start: () -> Unit)

/** Kept above the tabs, so the answer finds its way back whichever screen the sign-in started from. */
@Composable
internal fun rememberSignIn(session: AccountSession): SignIn {
    val signInPage = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        AccountActions.finishSignIn(session, result.data)
    }
    return SignIn(AccountActions.busy, AccountActions.failed) {
        AccountActions.failed = false
        try {
            signInPage.launch(session.signInIntent())
        } catch (_: ActivityNotFoundException) {
            // No browser to show the sign-in page in.
            AccountActions.failed = true
        }
    }
}

/** The account under More, wired to the session. */
@Composable
internal fun Account(session: AccountSession, signIn: SignIn, sync: SyncStatus, removal: RemoveFromPhone?) {
    val state by session.state.collectAsState()
    val phone = removal?.state?.collectAsState()?.value ?: PhoneState()
    val person = sync.active?.personId
    // A sync can send what was in the way, and a sign-out hides what was open.
    LaunchedEffect(removal, state, person, sync.running, sync.pending) { removal?.refresh() }
    val activity = LocalActivity.current
    DisposableEffect(removal) { onDispose { if (activity?.isChangingConfigurations != true) removal?.forgetResult() } }
    val active = sync.active
    val app = activity?.application as? StiklingApplication
    var usage by androidx.compose.runtime.remember(active, state) { mutableStateOf<PhotoUsage?>(null) }
    LaunchedEffect(active, state, sync.running, sync.lastSuccess, sync.unreachable) {
        if (active != null && state is AccountState.SignedIn && !sync.running) {
            usage = if (sync.unreachable) null else app?.sync?.photoUsage(active)
        }
    }
    AccountSection(
        state = state,
        usage = usage,
        busy = signIn.busy,
        error = signIn.failed,
        onSignIn = signIn.start,
        onSignOut = { AccountActions.signOut(session) },
        here = phone.people.firstOrNull { it.personId == person },
        onRemove = { if (person != null) removal?.signOutAndRemove(person) },
        download = {
            val login = sync.accountLogin
            if (login != null && app != null) androidx.compose.runtime.key(login) {
                AccountDataControl(login, signIn.busy) { folder -> downloadAccountData(app, session, login, folder) }
            }
        },
    )
    if (state is AccountState.SignedIn) PhoneCopyCard(sync)
    // Until a new sign-in has said who it is, any of these could be the person's own.
    val hidden = if (state is AccountState.SignedIn && person == null) emptyList() else phone.people.filter { it.personId != person }
    if (removal != null) HiddenOnPhone(hidden, phone, removal::remove)
}

/** Says that the sign-in ended without the person signing out, on Today and under More. */
@Composable
internal fun SignInEndedCard(signIn: SignIn, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.sign_in_ended_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.sign_in_ended_text), style = MaterialTheme.typography.bodyLarge)
            Column {
                SignInStatus(signIn.busy, signIn.failed)
                Button(onClick = signIn.start, enabled = !signIn.busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.sign_in))
                }
            }
        }
    }
}

/** Why the button is off while a sign-in is finishing, or that it didn't finish. */
@Composable
internal fun SignInStatus(busy: Boolean, failed: Boolean) {
    Announced {
        Column {
            if (busy) {
                Text(
                    stringResource(R.string.signing_in),
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (failed) {
                Text(
                    stringResource(R.string.sign_in_failed),
                    Modifier.padding(bottom = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Composable
internal fun AccountSection(
    state: AccountState,
    busy: Boolean,
    error: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    here: OnPhone? = null,
    onRemove: () -> Unit = {},
    usage: PhotoUsage? = null,
    download: @Composable () -> Unit = {},
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.account),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        when (state) {
            AccountState.Loading -> Unit
            is AccountState.SignedOut -> if (state.ended) SignInEndedCard(SignIn(busy, error, onSignIn)) else {
                Text(stringResource(R.string.account_signed_out), style = MaterialTheme.typography.bodyLarge)
                Column {
                    SignInStatus(busy, error)
                    Button(onClick = onSignIn, enabled = !busy) { Text(stringResource(R.string.sign_in)) }
                }
            }
            is AccountState.SignedIn -> {
                val who = state.name ?: state.email
                Text(
                    if (who == null) stringResource(R.string.signed_in) else stringResource(R.string.signed_in_as, who),
                    style = MaterialTheme.typography.bodyLarge,
                )
                AccountPhotoSpace(usage)
                if (!confirming) download()
                AccountPasskeys()
                OutlineButton(onClick = { confirming = true }, shape = ButtonDefaults.outlinedShape) { Text(stringResource(R.string.sign_out)) }
            }
        }
    }
    if (confirming && state is AccountState.SignedIn) {
        SignOutDialog(
            here,
            onSignOut = {
                confirming = false
                onSignOut()
            },
            onRemove = {
                confirming = false
                onRemove()
            },
            onDismiss = { confirming = false },
        )
    }
}
