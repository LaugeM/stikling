package app.stikling.account

import app.stikling.displayFormats
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.stikling.AppSync
import app.stikling.LocalMenuLabel
import app.stikling.R
import app.stikling.SyncStatus
import app.stikling.Waiting
import app.stikling.collectionName
import app.stikling.core.sync.CollectionMember
import app.stikling.core.sync.CollectionPeople
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.OpenInvite
import app.stikling.core.sync.PeopleApi
import app.stikling.core.sync.SyncHttpException
import app.stikling.problems.*
import java.io.IOException
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal typealias PersonRow = CollectionMember

/** How long the people are waited for before the page says there is no answer yet. It goes on waiting. */
internal const val PEOPLE_PATIENCE_MS = 8_000L

/** False only when the phone knows it has no network at all. */
internal fun hasNetwork(context: Context) =
    context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

/** [tooMany] is what a 429 means for this request. */
internal fun failure(e: Exception, tooMany: Int = R.string.people_busy) = when ((e as? SyncHttpException)?.status) {
    401 -> R.string.sign_in_ended_title
    400 -> R.string.people_invalid_name
    403, 404, 409 -> R.string.people_changed
    429 -> tooMany
    426 -> R.string.people_update
    else -> R.string.people_offline
}

@Composable
internal fun PeoplePage(account: AccountSession, signIn: SignIn, sync: SyncStatus, appSync: AppSync?, refresh: () -> Unit, back: () -> Unit) {
    val active = sync.active
    val login = active?.login
    val person = active?.personId
    val id = active?.collectionId
    val membership = sync.memberships.firstOrNull { it.id == id }
    var showing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, sync.localLoaded) {
        if (sync.localLoaded && showing != null && id != showing) back()
        else if (id != null) showing = id
    }
    Page {
        BackButton(stringResource(LocalMenuLabel.current), back)
        Title(stringResource(R.string.people_title))
        Muted(stringResource(R.string.people_intro))
        PasteInvitation()
        if (!sync.signedIn) {
            PrimaryButton(stringResource(R.string.sign_in), !signIn.busy, signIn.start)
            if (signIn.failed) ErrorLine(stringResource(R.string.sign_in_failed))
            return@Page
        }
        if (login != null && id != null && person != null && membership != null && appSync != null) {
            key(person, id, membership.role, membership.managesPeople, membership.isOwner) {
                val api = remember(login) { Accounts.api(account, login).people }
                PeoplePanel(api, id, person, refresh, { appSync.beforeLeaving(active) }, { appSync.leave(active, it) })
            }
        } else {
            Muted(stringResource(if (sync.running) R.string.people_wait else R.string.people_changed))
            SecondaryButton(stringResource(R.string.people_refresh), !sync.running, refresh)
        }
    }
}

@Composable
internal fun PeoplePanel(
    api: PeopleApi, id: String, person: String, refresh: () -> Unit,
    checkLeave: suspend () -> Waiting, leave: suspend (Waiting) -> Waiting?,
) {
    var people by remember(api) { mutableStateOf<CollectionPeople?>(null) }
    var invites by remember(api) { mutableStateOf(emptyList<OpenInvite>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var late by remember(api) { mutableStateOf(false) }
    val context = LocalContext.current
    var leaving by remember { mutableStateOf<Waiting?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        val result = api.people(id)
        val me = result.members.singleOrNull { it.id == person } ?: throw SyncHttpException(403)
        people = result
        if (!me.owner) invites = invites.filterNot { it.manages }
        invites = if (me.canManage) api.invites(id) else emptyList()
    }

    fun runAction(tooMany: Int = R.string.people_busy, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = 0
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = failure(e, tooMany)
                if (error == R.string.people_changed) {
                    people = null
                    invites = emptyList()
                    refresh()
                    try {
                        load()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Access may have ended. Keep Refresh available without showing stale controls.
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    // Only for reading who is there. The client's own limits are long, and a slow answer is still wanted,
    // so the page says that none has come and goes on waiting. Changes are never hurried.
    suspend fun read() {
        if (!hasNetwork(context)) throw IOException("No network.")
        coroutineScope {
            val patience = launch {
                delay(PEOPLE_PATIENCE_MS)
                late = true
            }
            try {
                load()
            } finally {
                patience.cancel()
                late = false
            }
        }
    }

    fun save(action: suspend () -> Unit) = runAction {
        try {
            action()
            people = null
            invites = emptyList()
        } finally {
            refresh()
        }
        load()
    }

    LaunchedEffect(api) { runAction { read() } }
    if (late) ErrorLine(stringResource(R.string.people_no_answer_yet))
    else if (busy) Muted(stringResource(R.string.people_wait))
    if (error != 0) ErrorLine(stringResource(error))
    SecondaryButton(stringResource(R.string.people_refresh), !busy, { runAction { refresh(); read() } })
    val current = people ?: return
    val me = current.members.single { it.id == person }
    val owner = current.members.firstOrNull { it.owner }?.name
    val shownName = collectionName(current.name, me.owner, owner)
    Heading(shownName)
    if (me.role == CollectionRole.Editor) {
        NameEditor(R.string.people_rename, current.name, 100, busy) { name -> save { api.rename(id, name) } }
    }
    NameEditor(R.string.people_name, me.name.orEmpty(), 40, busy) { name -> save { api.setName(name) } }
    MemberRows(me, current.members, busy,
        onChange = { target, role, manages -> save { api.change(id, target.id, role, manages) } },
        onRemove = { target -> save { api.remove(id, target.id) } },
        onHandOver = { target -> save { api.handOver(id, target.id) } },
    )
    if (me.canManage) {
        if (me.name.isNullOrBlank()) Muted(stringResource(R.string.people_need_name))
        else InviteForm(me.owner, busy, current.members.size >= 20) { role, manages, name, done ->
            runAction(tooMany = R.string.people_limit) {
                val made = api.invite(id, role, manages, name)
                invites = listOf(made) + invites
                done()
            }
        }
        for (invite in invites) key(invite.id) {
            InvitePanel(invite, me.owner, busy) {
                runAction {
                    api.withdraw(id, invite.id)
                    invites = invites.filterNot { it.id == invite.id }
                }
            }
        }
    }
    if (!me.owner) {
        val warning = leaving
        if (warning == null) {
            SecondaryButton(stringResource(R.string.people_leave), !busy, { runAction { leaving = checkLeave() } })
        } else Panel {
            Body(stringResource(R.string.people_leave_question, shownName))
            if (!warning.nothing) {
                Reasons(warning.copy(canSend = false))
                Alert(stringResource(R.string.people_backup))
            }
            QuietButton(stringResource(R.string.people_leave), !busy, {
                runAction {
                    leaving = leave(warning)
                    if (leaving != null) error = R.string.people_recheck
                }
            }, danger = true)
            SecondaryButton(stringResource(R.string.cancel), !busy, { leaving = null })
        }
    }
}

@Composable
private fun NameEditor(label: Int, initial: String, limit: Int, busy: Boolean, save: (String) -> Unit) {
    var value by rememberSaveable(initial) { mutableStateOf(initial) }
    var editing by rememberSaveable(initial) { mutableStateOf(false) }
    if (!editing) {
        SecondaryButton(stringResource(label), !busy, { editing = true })
    } else Panel {
        OutlinedTextField(value, { value = it }, enabled = !busy, label = { androidx.compose.material3.Text(stringResource(label)) },
            singleLine = true, supportingText = { androidx.compose.material3.Text(stringResource(R.string.people_length, limit)) })
        PrimaryButton(stringResource(R.string.people_save), !busy && value.trim().length in 1..limit && value.trim() != initial, {
            save(value.trim())
        })
        SecondaryButton(stringResource(R.string.cancel), !busy, { value = initial; editing = false })
    }
}

@Composable
private fun InviteForm(owner: Boolean, busy: Boolean, full: Boolean, make: (CollectionRole, Boolean, String, () -> Unit) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf(CollectionRole.Viewer) }
    var manages by rememberSaveable { mutableStateOf(false) }
    if (full) Muted(stringResource(R.string.people_full))
    if (!open) PrimaryButton(stringResource(R.string.people_invite), !busy, { open = true })
    else Panel {
        Heading(stringResource(R.string.people_invite))
        Muted(stringResource(R.string.people_private))
        val question = stringResource(R.string.people_choose)
        val picked = roleLabel(role, manages)
        Label(question)
        RolePicker(role, manages, owner, !busy, onPick = { next, manage -> role = next; manages = manage },
            modifier = Modifier.semantics {
                contentDescription = question
                stateDescription = picked
            })
        OutlinedTextField(name, { name = it }, enabled = !busy, singleLine = true,
            label = { androidx.compose.material3.Text(stringResource(R.string.people_for)) })
        PrimaryButton(stringResource(R.string.people_make), !busy && name.trim().length <= 60 && (!manages || owner), {
            make(role, manages, name) {
                name = ""
                open = false
                role = CollectionRole.Viewer
                manages = false
            }
        })
        SecondaryButton(stringResource(R.string.cancel), !busy, { open = false })
    }
}

@Composable
private fun InvitePanel(invite: OpenInvite, owner: Boolean, busy: Boolean, withdraw: () -> Unit) {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    val link = invite.token?.takeIf { validInviteToken(it) && (owner || !invite.manages) }?.let { "$JOIN_BASE$it" }
    Panel {
        val role = roleLabel(invite.role, invite.manages)
        val by = invite.by?.let { stringResource(R.string.people_by, it) }
        Heading(role)
        invite.forName?.let { Body(it) }
        by?.let { Muted(it) }
        val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
        val date = runCatching {
            OffsetDateTime.parse(invite.expires).atZoneSameInstant(ZoneId.systemDefault())
                .format(displayFormats.dateTime(locale))
        }.getOrDefault(invite.expires)
        val expires = stringResource(R.string.people_expires, date)
        Muted(expires)
        // Every invitation has the same buttons, so a screen reader also hears which one it is.
        val which = listOfNotNull(invite.forName?.takeIf { it.isNotBlank() }, role, by, expires).joinToString()
        @Composable
        fun named(action: Int): Modifier {
            val name = stringResource(R.string.people_button_for, stringResource(action), which)
            return Modifier.semantics { contentDescription = name }
        }
        if (link != null) {
            val clipLabel = stringResource(R.string.people_invite)
            SecondaryButton(stringResource(R.string.people_copy), !busy, {
                val clip = ClipData.newPlainText(clipLabel, link)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.people_copied, Toast.LENGTH_SHORT).show()
            }, named(R.string.people_copy))
            SecondaryButton(stringResource(R.string.people_share), !busy, {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                context.startActivity(Intent.createChooser(send, null))
            }, named(R.string.people_share))
        }
        if (owner || !invite.manages) {
            QuietButton(stringResource(R.string.people_withdraw), !busy, { asking = true }, danger = true,
                modifier = named(R.string.people_withdraw))
            if (asking) Confirm(stringResource(R.string.people_withdraw_question), stringResource(R.string.people_withdraw),
                { asking = false; withdraw() }, { asking = false })
        }
    }
}
