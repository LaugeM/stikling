package app.stikling.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.core.sync.CollectionRole
import app.stikling.largeText

/**
 * The members of the open collection, as on the web's People page. What a row offers follows
 * [PersonRow.canChange], and the server checks the same rules on every request. Nothing here talks
 * to the server, saves or deletes anything: the callbacks say what was picked, and the caller does
 * the rest. Destructive actions are asked first, by name and with what they would lose.
 */
@Composable
internal fun MemberRows(
    me: PersonRow,
    members: List<PersonRow>,
    busy: Boolean,
    onChange: (PersonRow, CollectionRole, Boolean) -> Unit,
    onRemove: (PersonRow) -> Unit,
    onHandOver: (PersonRow) -> Unit,
) {
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var raising by rememberSaveable { mutableStateOf<String?>(null) }
    var handingOver by rememberSaveable { mutableStateOf(false) }
    var handOverTo by rememberSaveable { mutableStateOf<String?>(null) }
    val others = members.filter { it.id != me.id }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.members_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        for (member in members) {
            MemberRow(
                me = me,
                member = member,
                busy = busy,
                onPickRole = { target, role, manages ->
                    // The right to add people is asked first, as on the web; any other role saves at once.
                    val nowManages = target.role == CollectionRole.Editor && target.manages
                    if (manages && !nowManages) raising = target.id else onChange(target, role, manages)
                },
                onAskRemove = { removing = it.id },
            )
        }
        // Handing over is the owner's alone, and needs someone else to hand it to.
        if (me.owner && others.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlineButton(
                    onClick = {
                        handOverTo = null
                        handingOver = true
                    },
                    enabled = !busy,
                    shape = ButtonDefaults.outlinedShape,
                ) { Text(stringResource(R.string.member_hand_over)) }
                Text(
                    stringResource(R.string.member_hand_over_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    members.firstOrNull { it.id == removing }?.let { target ->
        AlertDialog(
            onDismissRequest = { removing = null },
            text = { Text(stringResource(R.string.member_remove_confirm, memberName(target))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        removing = null
                        onRemove(target)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.member_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    members.firstOrNull { it.id == raising }?.let { target ->
        AlertDialog(
            onDismissRequest = { raising = null },
            text = { Text(stringResource(R.string.member_raise_confirm, memberName(target))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        raising = null
                        onChange(target, CollectionRole.Editor, true)
                    },
                ) { Text(stringResource(R.string.member_raise_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { raising = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (handingOver && me.owner && others.isNotEmpty()) {
        val picked = others.firstOrNull { it.id == handOverTo }
        AlertDialog(
            onDismissRequest = { handingOver = false },
            title = {
                Text(stringResource(R.string.member_hand_over), Modifier.semantics { heading() })
            },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.member_hand_over_hint))
                    Text(stringResource(R.string.member_hand_over_choose))
                    Column(Modifier.selectableGroup()) {
                        for (other in others) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .selectable(
                                        selected = other.id == handOverTo,
                                        role = Role.RadioButton,
                                        onClick = { handOverTo = other.id },
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = other.id == handOverTo, onClick = null)
                                Text(memberName(other))
                            }
                        }
                    }
                    if (picked != null) {
                        Text(stringResource(R.string.member_hand_over_confirm, memberName(picked)))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        handingOver = false
                        if (picked != null) onHandOver(picked)
                    },
                    enabled = picked != null && !busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.member_hand_over_button)) }
            },
            dismissButton = {
                TextButton(onClick = { handingOver = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** One member: the name, who they are, and what the person looking may do to the row. */
@Composable
private fun MemberRow(
    me: PersonRow,
    member: PersonRow,
    busy: Boolean,
    onPickRole: (PersonRow, CollectionRole, Boolean) -> Unit,
    onAskRemove: (PersonRow) -> Unit,
) {
    val name = memberName(member)
    val isYou = member.id == me.id
    // Nobody changes their own row or the owner's, whatever canChange says; the server refuses it too.
    val mayChange = !isYou && !member.owner && me.canChange(member)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Side by side until the text is large enough that the words need a line each.
        if (largeText()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                MemberActions(isYou, mayChange, busy, member, onAskRemove)
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                MemberActions(isYou, mayChange, busy, member, onAskRemove)
            }
        }
        if (mayChange) {
            val label = stringResource(R.string.member_role_for, name)
            val current = roleLabel(member.role, member.manages)
            RolePicker(
                role = member.role,
                manages = member.manages,
                owner = me.owner,
                enabled = !busy,
                onPick = { role, manages -> onPickRole(member, role, manages) },
                modifier = Modifier.semantics {
                    contentDescription = label
                    stateDescription = current
                },
            )
        } else {
            Text(
                if (member.owner) stringResource(R.string.member_owner, roleVerb(member.role, member.manages))
                else roleLabel(member.role, member.manages),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** "(you)" and the Remove button, after the name or under it when the text is large. */
@Composable
private fun MemberActions(
    isYou: Boolean,
    mayChange: Boolean,
    busy: Boolean,
    member: PersonRow,
    onAskRemove: (PersonRow) -> Unit,
) {
    if (isYou) {
        Text(
            stringResource(R.string.member_you),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (mayChange) {
        TextButton(
            onClick = { onAskRemove(member) },
            enabled = !busy,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.member_remove)) }
    }
}

/**
 * The choice of what a member can do: a button that shows the role and opens the choices. [owner] is
 * whether the person picking is the owner, since only the owner can give the right to add people, and
 * only together with editing. [modifier] carries the label that says whose role is being picked.
 */
@Composable
internal fun RolePicker(
    role: CollectionRole,
    manages: Boolean,
    owner: Boolean,
    enabled: Boolean,
    onPick: (CollectionRole, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val picked = choiceOf(role, manages)
    Box {
        OutlineButton(
            onClick = { open = true },
            modifier = modifier,
            enabled = enabled,
            shape = ButtonDefaults.outlinedShape,
        ) {
            Text(roleLabel(role, manages))
            Icon(
                painterResource(R.drawable.ic_chevron_down),
                contentDescription = null,
                Modifier.size(20.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in roleChoices(owner)) {
                PickedItem(roleLabel(option.first, option.second), option == picked) {
                    open = false
                    if (option != picked) onPick(option.first, option.second)
                }
            }
        }
    }
}

/** "Can edit", for a list or a choice, in the words of the web's People page. */
@Composable
internal fun roleLabel(role: CollectionRole, manages: Boolean): String = stringResource(
    when {
        role == CollectionRole.Viewer -> R.string.member_role_view
        role == CollectionRole.Helper -> R.string.member_role_log
        manages -> R.string.member_role_manage // an editor, since the roles above are already handled
        else -> R.string.member_role_edit
    },
)

/** "edit", for the line under the owner. */
@Composable
private fun roleVerb(role: CollectionRole, manages: Boolean): String = stringResource(
    when {
        role == CollectionRole.Viewer -> R.string.member_verb_view
        role == CollectionRole.Helper -> R.string.member_verb_log
        manages -> R.string.member_verb_manage // an editor, since the roles above are already handled
        else -> R.string.member_verb_edit
    },
)

/** The name to show for a member, with the web's fallback for someone who hasn't set one. */
@Composable
private fun memberName(member: PersonRow): String =
    member.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.member_no_name)

/** The choice a role and a setting make. Adding people only goes with an editor, so it is dropped from the others. */
private fun choiceOf(role: CollectionRole, manages: Boolean): Pair<CollectionRole, Boolean> =
    role to (manages && role == CollectionRole.Editor)

/** What the person picking may give, from least to most. Only the owner can give the right to add people. */
private fun roleChoices(owner: Boolean): List<Pair<CollectionRole, Boolean>> = buildList {
    add(CollectionRole.Viewer to false)
    add(CollectionRole.Helper to false)
    add(CollectionRole.Editor to false)
    if (owner) add(CollectionRole.Editor to true)
}
