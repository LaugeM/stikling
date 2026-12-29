package app.stikling.ownfields

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditUnit
import app.stikling.core.fields.FieldChoiceRefused
import app.stikling.core.fields.OwnFieldNameEdit
import app.stikling.core.storage.RawRecord
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.edits.SheetCopy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.OwnFieldsPageRules
import app.stikling.ownkinds.withinLetters
import app.stikling.plantform.GuardForm
import app.stikling.problems.Buttons
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.rooms.*

/** Only unsubmitted inputs live in saved instance state. Field ids, not list indexes or names, bind
 * restored forms; an absent field is never treated as a request to create a replacement. */
@Composable
internal fun FieldSheet(model: OwnFieldsViewModel, owner: ActiveRecords, danish: Boolean, opening: FieldOpening,
                        catalog: FieldCatalog?, close: () -> Unit, renamed: (RawRecord) -> Unit) {
    val token = opening.token
    val id = opening.id
    val rows = catalog?.rows
    val row = rows?.firstOrNull { it.id == id }
    val creating = id == null
    val shownOrigin = row?.let { catalog?.fieldOrigins?.get(it.id) }
    var name by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val resources = context.resources
    val copy = remember(owner.person, token) { SheetCopy(SheetCopy.folder(context.noBackupFilesDir, owner.person), token) }
    val opened = opening.source
    // What a new field is checked against. After the message that something changed, it is what was found then.
    var witness by rememberSaveable { mutableStateOf<String?>(null) }
    val editWords = remember(resources) { object : EditWords {
        override fun heading(unit: EditUnit) = resources.getString(if (unit.fields.single() == "kind")
            R.string.own_fields_what_it_holds else R.string.plant_form_name)
        override fun value(unit: EditUnit, values: JsonObject): String? {
            val field = unit.fields.single()
            val value = (values[field] as? JsonPrimitive)?.content ?: return null
            return if (field == "kind") resources.getString(kindLabel(FieldKind.valueOf(value))) else value
        }
        override fun reason(reason: Any) = reason.toString()
    } }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var kindFrom by rememberSaveable { mutableStateOf<String?>(null) }
    val choicesSaver = remember(copy) { Saver<String, String>(save = { copy.saveText("draft", "s:" + it) },
        restore = { copy.readText("draft", it)?.removePrefix("s:") }) }
    var options by rememberSaveable(token, stateSaver = choicesSaver) { mutableStateOf("") }
    var link by rememberSaveable { mutableStateOf(false) }
    var several by rememberSaveable { mutableStateOf(false) }
    var addingChoice by rememberSaveable { mutableStateOf("") }
    var choiceOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTo by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    val busy = model.writing != null
    val result = model.outcome?.takeIf { it.owner == owner && it.form == token }
    val kind = chosen?.let(FieldKind::valueOf) ?: row?.kind ?: FieldKind.Text
    val typed = name ?: opening.name
    val dirty = (name != null && typed != opening.name) || kind != (row?.kind ?: FieldKind.Text) ||
        (creating && (options.isNotEmpty() || link || several)) || addingChoice.isNotEmpty() ||
        (renaming != null && renameTo != renaming)
    fun save(edit: FieldEdit) = model.save(owner, danish, token, edit)
    fun rename() {
        val original = opened ?: return // If recovery failed, never save over a fresh, unseen row.
        save(FieldEdit.Rename(original, typed))
    }
    fun newField() = FieldEdit.Add(typed, kind, options, link, several, witness ?: opening.witness)
    fun addField() { if (OwnFieldsPageRules.maySubmit(typed, busy)) save(newField()) }
    fun requestClose() { if (!busy) { if (dirty) discard = true else close() } }
    GuardForm("own-fields", owner.space.id, null, dirty || busy, false, close, saving = busy)

    LaunchedEffect(result) {
        // A choice being typed follows what has been said or done here, so adding it can be tried again.
        (result?.error as? FieldCatalogChanged)?.let { changed ->
            witness = changed.witness
            if (choiceOrigin != null) choiceOrigin = changed.origin
        }
        if (result != null && result.error == null) {
            if (choiceOrigin != null && result.origin != null) choiceOrigin = result.origin
            when (result.edit) {
                is FieldEdit.Add, is FieldEdit.Remove -> close()
                is FieldEdit.Rename -> {
                    result.renamed?.let(renamed)
                    name = null
                }
                is FieldEdit.Kind -> { chosen = null; kindFrom = null }
                is FieldEdit.AddChoice -> { addingChoice = ""; choiceOrigin = null }
                is FieldEdit.RenameChoice -> { renaming = null; renameTo = "" }
                is FieldEdit.Several -> confirm = ""
                else -> Unit
            }
            model.clear()
        } else if (result?.error is FieldSeveralConfirmationRequired) {
            confirm = "single"
        }
    }
    PlaceSheet(stringResource(if (creating) R.string.own_fields_add else R.string.own_fields_edit),
        close, changed = dirty, saving = busy) {
        val error = result?.error
        if (error != null && error !is FieldSeveralConfirmationRequired && error !is AskFirst) {
            Message(when (error) {
                is FieldCatalogChanged -> stringResource(R.string.own_fields_screen_changed)
                is FieldGone -> stringResource(R.string.own_fields_field_gone)
                is OwnFieldNameEdit.NameInUse -> stringResource(R.string.own_fields_field_duplicate, error.name)
                is FieldChoiceRefused.TooLong -> stringResource(R.string.own_fields_field_choice_long, error.max)
                is FieldChoiceRefused.TooMany -> stringResource(R.string.own_fields_field_too_many_choices, error.max)
                is FieldChoiceRefused.RenameTooLong -> stringResource(R.string.own_fields_field_choice_rename_too_long, error.max)
                else -> stringResource(R.string.act_save_failed)
            }, true)
        }
        if (model.question.form == token && model.question.question != null) {
            NewerVersion(model.question, editWords, enabled = !busy, onBringBack = ::rename, onLeave = close)
        }
        if (!creating && opened == null) Message(stringResource(R.string.own_fields_screen_load_failed), true)
        when {
            rows == null -> {
                if (model.failed(owner)) OutlineButton(stringResource(R.string.plants_retry), { model.load(owner, danish) })
                else Text(stringResource(R.string.own_kinds_loading))
            }
            !creating && row == null -> {
                Message(stringResource(R.string.own_fields_field_gone), true)
                // No other action can revive a field. A pending rename may explicitly choose the
                // same recovery offered by the web SheetEdit; the default is to leave it deleted.
                if (opened != null) {
                    LabelledInput(stringResource(R.string.plant_form_name), typed,
                        { name = withinLetters(typed, it, OwnFieldsPageRules.maxNameLength); model.clear() }, !busy)
                    PrimaryButton(stringResource(R.string.rooms_rename), OwnFieldsPageRules.maySubmit(typed, busy), ::rename)
                }
            }
            confirm == "remove" && row != null -> {
                Text(stringResource(R.string.own_fields_remove_confirm, row.name, plantCount(row.uses)))
                OutlineButton(stringResource(R.string.rooms_remove), { save(FieldEdit.Remove(row.id, row.name)) }, enabled = !busy)
                FieldTextButton(stringResource(R.string.cancel), { confirm = "" }, enabled = !busy)
            }
            else -> {
                LabelledInput(stringResource(R.string.plant_form_name), typed,
                    {
                        name = withinLetters(typed, it, OwnFieldsPageRules.maxNameLength); model.clear()
                    }, !busy,
                    placeholder = if (creating) stringResource(R.string.own_fields_form_name_placeholder) else null,
                    enter = if (creating) ::addField else null)
                if (row != null) {
                    PrimaryButton(stringResource(R.string.rooms_rename),
                        // Only a question about the name is answered here. One about the kind has its own button.
                        enabled = opened != null && OwnFieldsPageRules.maySubmit(typed, busy) &&
                            (typed != opening.name || model.question.question != null && result?.edit is FieldEdit.Rename),
                        onClick = ::rename)
                }
                Text(stringResource(R.string.own_fields_what_it_holds), Modifier.semantics { heading() })
                FlowKinds(kind, !busy) {
                    if (it != kind) {
                        kindFrom = row?.kind?.name
                        chosen = it.name
                        model.clear()
                    }
                }
                if (row != null && kind != row.kind) {
                    val count = row.notFitting(kind)
                    if (count > 0) Muted(pluralStringResource(R.plurals.own_fields_not_fitting, count, count,
                        stringResource(if (kind == FieldKind.Number) R.string.own_fields_as_number else R.string.own_fields_as_date)))
                    else if (row.explainsNewChoices(kind)) Muted(stringResource(R.string.own_fields_become_choices))
                    OutlineButton(stringResource(changeLabel(kind)), { save(FieldEdit.Kind(row.id, kind, kindFrom?.let(FieldKind::valueOf) ?: row.kind)) }, enabled = !busy)
                    FieldTextButton(stringResource(R.string.cancel), { chosen = null; kindFrom = null; model.clear() }, enabled = !busy)
                }
                val effective = row?.kind ?: kind
                if (effective == FieldKind.Text) {
                    ToggleField(stringResource(R.string.own_fields_is_link), stringResource(R.string.own_fields_is_link_hint),
                        row?.isLink ?: link, !busy) { if (row == null) link = it else save(FieldEdit.Link(row.id, it)) }
                }
                if (effective == FieldKind.Choice) {
                    if (creating) LabelledInput(stringResource(R.string.own_fields_form_choices), options,
                        { options = it; model.clear() }, !busy, stringResource(R.string.own_fields_form_choices_placeholder), multi = true)
                    ToggleField(stringResource(R.string.own_fields_several_picks), stringResource(R.string.own_fields_several_picks_hint),
                        if (row == null) several else row.severalPicks && confirm != "single", !busy) {
                        if (row == null) several = it else if (row.confirmsTurningOffSeveral(it)) confirm = "single"
                        else save(FieldEdit.Several(row.id, it))
                    }
                    if (row != null && confirm == "single") {
                        val count = (error as? FieldSeveralConfirmationRequired)?.count ?: row.multiple
                        Muted(pluralStringResource(R.plurals.own_fields_several_note, count, count))
                        OutlineButton(stringResource(R.string.own_fields_allow_one_pick), { save(FieldEdit.Several(row.id, false, confirmed = true)) }, enabled = !busy)
                        FieldTextButton(stringResource(R.string.cancel), { confirm = ""; model.clear() }, enabled = !busy)
                    }
                    if (row != null) {
                        Text(stringResource(R.string.own_fields_choices), Modifier.semantics { heading() })
                        if (row.choices.isEmpty()) Muted(stringResource(R.string.own_fields_no_choices))
                        for (choice in row.choices) key(choice) {
                            if (renaming == choice) {
                                LabelledInput(stringResource(R.string.rooms_new_name, choice), renameTo,
                                    { renameTo = withinLetters(renameTo, it, OwnFieldsPageRules.maxNameLength); model.clear() }, !busy)
                                Muted(stringResource(R.string.own_fields_choice_rename_note, choice))
                                OutlineButton(stringResource(R.string.rooms_rename), { save(FieldEdit.RenameChoice(row.id, choice, renameTo)) },
                                    enabled = OwnFieldsPageRules.maySubmit(renameTo, busy) && renameTo != choice)
                                FieldTextButton(stringResource(R.string.cancel), { renaming = null; renameTo = "" }, enabled = !busy)
                            } else {
                                Panel {
                                    Text(choice, style = MaterialTheme.typography.titleMedium)
                                    Buttons {
                                        ChoiceButton(choice, stringResource(R.string.rooms_rename), !busy) { renaming = choice; renameTo = choice }
                                        ChoiceButton(choice, stringResource(R.string.rooms_remove), !busy) { save(FieldEdit.RemoveChoice(row.id, choice)) }
                                    }
                                }
                            }
                        }
                        Muted(stringResource(R.string.own_fields_choice_remove_note))
                        if (renaming != null && renaming !in row.choices) {
                            // Keep the conflict and a way to discard this old draft even
                            // though sync removed its row from the choices below.
                            Text(renameTo)
                            FieldTextButton(stringResource(R.string.cancel), { renaming = null; renameTo = ""; model.clear() }, enabled = !busy)
                        }
                        fun addChoice() {
                            val origin = choiceOrigin ?: return
                            if (OwnFieldsPageRules.maySubmit(addingChoice, busy)) save(FieldEdit.AddChoice(row.id, addingChoice, origin))
                        }
                        LabelledInput(stringResource(R.string.own_fields_new_choice), addingChoice, {
                            val next = withinLetters(addingChoice, it, OwnFieldsPageRules.maxNameLength)
                            if (addingChoice.isEmpty() && next.isNotEmpty()) choiceOrigin = shownOrigin
                            if (next.isEmpty()) choiceOrigin = null
                            addingChoice = next
                            model.clear()
                        }, !busy, enter = ::addChoice)
                        OutlineButton(stringResource(R.string.plant_form_tag_add), ::addChoice,
                            enabled = choiceOrigin != null && OwnFieldsPageRules.maySubmit(addingChoice, busy))
                    }
                }
                if (creating) PrimaryButton(stringResource(R.string.own_fields_form_add),
                    enabled = OwnFieldsPageRules.maySubmit(typed, busy), onClick = ::addField)
                else if (row != null) OutlineButton(stringResource(R.string.own_fields_remove_field),
                    { confirm = "remove" }, enabled = !busy)
            }
        }
        FieldTextButton(stringResource(if (creating) R.string.cancel else R.string.prop_stage_done), ::requestClose, enabled = !busy)
    }
    if (discard) LeaveDialog(stay = { discard = false }, leave = close)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FlowKinds(kind: FieldKind, enabled: Boolean, pick: (FieldKind) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OwnFieldsPageRules.kinds.forEach { option ->
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                PickChip(kindText(option), kind == option, { pick(option) }, enabled)
            }
        }
    }
}

private fun changeLabel(kind: FieldKind) = when (kind) {
    FieldKind.Text -> R.string.own_fields_change_to_text
    FieldKind.Number -> R.string.own_fields_change_to_number
    FieldKind.Date -> R.string.own_fields_change_to_date
    FieldKind.Choice -> R.string.own_fields_change_to_choice
}

@Composable private fun LabelledInput(label: String, value: String, change: (String) -> Unit, enabled: Boolean,
                                       placeholder: String? = null, multi: Boolean = false, enter: (() -> Unit)? = null) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } }, singleLine = !multi,
        keyboardOptions = KeyboardOptions(imeAction = when { enter != null -> ImeAction.Done; multi -> ImeAction.Default; else -> ImeAction.Next }),
        keyboardActions = if (enter != null) KeyboardActions(onDone = { enter() }) else KeyboardActions.Default)
}

@Composable private fun ToggleField(label: String, hint: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch,
        onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
    Muted(hint)
}

/** Short corners and an inset on both sides keep wrapped labels away from the button's clip. */
@Composable
private fun FieldTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean) {
    TextButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary)) { Text(text) }
}

@Composable private fun ChoiceButton(choice: String, action: String, enabled: Boolean, run: () -> Unit) {
    // Includes the exact choice when read without the preceding row (e.g. TalkBack's buttons menu).
    FieldTextButton(action, run, Modifier.semantics { contentDescription = "$action: $choice" }, enabled = enabled)
}
