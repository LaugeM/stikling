package app.stikling.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OnPhone
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.Waiting
import app.stikling.collectionName
import app.stikling.core.sync.CollectionLabelKind
import app.stikling.core.sync.copyLabel
import app.stikling.core.sync.isServerDefaultName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What signed-in people have on this phone, and how the last removal went. */
internal data class PhoneState(
    val people: List<OnPhone> = emptyList(),
    /** The people whose data is being removed, or waits for its turn. */
    val removing: Set<String> = emptySet(),
    val removed: Boolean = false,
    /** Nothing was removed, since more had come up than the person was shown. */
    val stopped: Boolean = false,
    val failed: Boolean = false,
) {
    val busy: Boolean get() = removing.isNotEmpty()
}

/** Lives as long as the process, so turning the phone or leaving the screen doesn't stop a removal. */
internal class RemoveFromPhone(
    private val scope: CoroutineScope,
    private val session: AccountSession,
    private val list: suspend () -> List<OnPhone>,
    /** Removes one person's data unless more is in the way than the second argument. */
    private val removeAway: suspend (String, Waiting) -> Waiting,
) {
    private val mutable = MutableStateFlow(PhoneState())
    val state = mutable.asStateFlow()
    private val reading = Mutex()

    fun refresh() {
        scope.launch { read() }
    }

    /** [accepted] is what the person was shown and chose to lose. */
    fun remove(person: String, accepted: Waiting = Waiting()) = run(person) { removeAway(person, accepted) }

    /**
     * The phone forgets the sign-in first. If this stops before the removal, everything is still here.
     * Someone else's removal under way only makes this one wait.
     */
    fun signOutAndRemove(person: String) = run(person) {
        // Clerk is told in the background, since that can take a while without a connection.
        scope.launch { session.signOut() }
        session.state.first { it is AccountState.SignedOut }
        removeAway(person, Waiting())
    }

    /** The screen that told how it went is gone. */
    fun forgetResult() = mutable.update { it.copy(removed = false, stopped = false, failed = false) }

    private fun run(person: String, action: suspend () -> Waiting) {
        val before = mutable.getAndUpdate {
            // How an earlier one went is still news while this one waits for it.
            val fresh = if (it.busy) it else it.copy(removed = false, stopped = false, failed = false)
            fresh.copy(removing = it.removing + person)
        }
        // A second tap finds the first one at work.
        if (person in before.removing) return
        scope.launch {
            var waiting: Waiting? = null
            try {
                waiting = action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                read()
                mutable.update {
                    it.copy(
                        removing = it.removing - person,
                        removed = it.removed || waiting?.nothing == true,
                        stopped = it.stopped || waiting?.nothing == false,
                        failed = it.failed || waiting == null,
                    )
                }
            }
        }
    }

    // One at a time, so an answer from before a change never replaces the one from after it.
    private suspend fun read() = reading.withLock {
        val people = try {
            list()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Without an answer nothing can be offered for removal.
            emptyList()
        }
        mutable.update { it.copy(people = people) }
    }
}

/** Signing out keeps everything unless the box is ticked. [here] is null when nothing is known to be here. */
@Composable
internal fun SignOutDialog(here: OnPhone?, onSignOut: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    var ticked by rememberSaveable { mutableStateOf(false) }
    val possible = here?.waiting?.nothing == true
    val remove = ticked && possible
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_out_title), Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(if (remove) R.string.sign_out_remove_text else R.string.sign_out_text),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (possible) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(ticked, role = Role.Checkbox, onValueChange = { ticked = it }),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = ticked, onCheckedChange = null)
                        Text(stringResource(R.string.sign_out_remove), color = MaterialTheme.colorScheme.onSurface)
                    }
                } else if (here != null) {
                    Text(stringResource(R.string.sign_out_waiting))
                    Reasons(here.waiting)
                    if (!here.waiting.canSend) Text(stringResource(R.string.sign_out_later))
                }
            }
        },
        confirmButton = {
            if (remove) RemoveButton(R.string.remove_and_sign_out, onRemove)
            else TextButton(onClick = onSignOut) { Text(stringResource(R.string.sign_out)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** What earlier sign-ins left hidden on the phone, under the account. */
@Composable
internal fun HiddenOnPhone(people: List<OnPhone>, state: PhoneState, onRemove: (String, Waiting) -> Unit) {
    if (people.isEmpty() && !state.removed && !state.stopped && !state.failed) return
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    // Whether the question is about losing something, so it never turns from one into the other.
    var anyway by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.on_phone_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        if (state.failed) {
            Text(
                stringResource(R.string.remove_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.stopped) {
            Text(stringResource(R.string.remove_stopped), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (state.removed) {
            Text(stringResource(R.string.remove_done), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        for (person in people) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    person.name?.let { stringResource(R.string.on_phone_text_name, it) }
                        ?: stringResource(R.string.on_phone_text),
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (!person.waiting.nothing) {
                    val text = if (person.waiting.canSend) R.string.on_phone_waiting else R.string.on_phone_only_here
                    Text(stringResource(text))
                    Reasons(person.waiting, yours = false, personName = person.name)
                }
                // What can still be sent is never offered for removal.
                if (person.waiting.canSend) Text(stringResource(R.string.on_phone_send))
                else OutlineButton(
                    onClick = {
                        anyway = !person.waiting.nothing
                        asking = person.personId
                    },
                    enabled = !state.busy,
                    shape = ButtonDefaults.outlinedShape,
                    color = MaterialTheme.colorScheme.error,
                ) {
                    Text(stringResource(if (person.waiting.nothing) R.string.remove_from_phone else R.string.remove_anyway))
                }
            }
        }
        if (state.busy) {
            Text(stringResource(R.string.remove_running), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    val person = people.firstOrNull { it.personId == asking && !it.waiting.canSend && it.waiting.nothing != anyway } ?: return
    // What the question shows stays as it is while it is open, and is all that can be lost by it.
    val shown = remember(asking, anyway) { person.waiting }
    AlertDialog(
        onDismissRequest = { asking = null },
        title = {
            Text(
                stringResource(if (anyway) R.string.remove_anyway_title else R.string.remove_title),
                Modifier.semantics { heading() },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (anyway) {
                    Text(stringResource(R.string.remove_anyway_only_copy))
                    Reasons(shown, yours = false, personName = person.name)
                    Text(stringResource(R.string.remove_anyway_text))
                } else Text(stringResource(R.string.remove_text))
            }
        },
        confirmButton = {
            RemoveButton(if (anyway) R.string.remove_anyway_confirm else R.string.remove_confirm) {
                asking = null
                onRemove(person.personId, shown)
            }
        },
        dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RemoveButton(text: Int, onClick: () -> Unit) {
    TextButton(onClick, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
        Text(stringResource(text))
    }
}

/** [yours] is whether this is the signed-in person's data. Otherwise [personName] is whose it is. */
@Composable
internal fun Reasons(waiting: Waiting, yours: Boolean = true, personName: String? = null) {
    val counted = listOf(
        (if (waiting.canSend) R.plurals.waiting_changes else R.plurals.lost_changes) to waiting.changes,
        (if (waiting.canSend) R.plurals.waiting_media else R.plurals.lost_media) to waiting.media,
        R.plurals.waiting_unreadable to waiting.unreadable,
        R.plurals.waiting_turned_away to waiting.turnedAway,
        R.plurals.waiting_deleted_on_server to waiting.deletedOnServer,
    ).filter { it.second > 0 }.map { (text, count) -> pluralStringResource(text, count, count) }
    val gone = waiting.gone.map { collection ->
        val name = collection.name?.let {
            val label = copyLabel(it, yours, collection.isOwner, collection.ownerName, personName)
            // As the web names a copy on the device when there is nobody to name it after.
            if (label.kind == CollectionLabelKind.Named && isServerDefaultName(label.text)) stringResource(R.string.collection_copy_default)
            else collectionName(label)
        }
        val text = name?.let { stringResource(R.string.waiting_gone_name, it) } ?: stringResource(R.string.waiting_gone)
        val has = listOf(
            R.plurals.gone_plants to collection.plants,
            R.plurals.gone_propagations to collection.propagations,
            R.plurals.gone_photos to collection.photos,
        ).filter { it.second > 0 }.map { (part, count) -> pluralStringResource(part, count, count) }
        if (has.isEmpty()) text else text + " " + stringResource(R.string.gone_has, has.joinToString())
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (reason in counted + gone) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", Modifier.semantics { hideFromAccessibility() })
                Text(reason)
            }
        }
    }
}
