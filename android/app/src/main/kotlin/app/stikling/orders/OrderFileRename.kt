package app.stikling.orders

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditUnit
import app.stikling.core.moving.AttachmentName
import app.stikling.core.moving.OrderFile
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.plantform.GuardForm
import app.stikling.plantform.TextBox
import app.stikling.plants.ProblemLine
import app.stikling.plants.SaveProblem
import app.stikling.plants.Sheet
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Only the field the form edits, as it was opened and as it has been typed. */
@Serializable
internal data class RenameFile(val owner: String, val order: String, val id: String, val form: String, val opened: String, val draft: String) {
    companion object {
        fun open(owner: String, order: String, file: OrderFile) =
            RenameFile(owner, order, file.id, Uuid.random().toString(), file.name, file.name)
    }
}

internal val renameFileSaver = Saver<RenameFile?, String>({ it?.let { form -> Json.encodeToString(form) } }, { Json.decodeFromString(it) })

@Composable
internal fun RenameFileSheet(model: OrdersViewModel, form: RenameFile, change: (String) -> Unit, close: () -> Unit) {
    val label = stringResource(R.string.order_file_name)
    val words = remember(label) { object : EditWords {
        override fun heading(unit: EditUnit) = label
        override fun value(unit: EditUnit, values: JsonObject) = values["name"]?.jsonPrimitive?.contentOrNull
        override fun reason(reason: Any) = label
    } }
    val job = model.job?.takeIf { it.from == form.form }?.state
    val busy = job == OrderWorkState.Busy
    val gone = job == OrderWorkState.Gone
    val changed = !gone && form.draft != form.opened
    var attempted by rememberSaveable(form.owner, form.form) { mutableStateOf(false) }
    val valid = AttachmentName.valid(form.draft)
    LaunchedEffect(form.form) { model.opened(form.form) }
    LaunchedEffect(job) { if (job == OrderWorkState.Done) close() }
    val submit = {
        attempted = true
        if (valid && !busy && !gone) model.renameFile(form.form, form.order, form.id, form.opened, form.draft)
    }
    GuardForm(form.form, model.space.id, makes = null, unsaved = job != OrderWorkState.Done && (changed || busy),
        photos = false, leave = close, saving = busy)
    Sheet(form.opened, stringResource(R.string.act_save), !gone, busy,
        SaveProblem.Failed.takeIf { job == OrderWorkState.Failed }, close, submit, changed, holds = true) {
        TextBox(form.draft, { change(it.take(AttachmentName.MAX_LENGTH)) }, label,
            error = if (attempted && !valid) stringResource(R.string.order_file_name_empty) else null, done = submit, enabled = !busy && !gone)
        if (gone) ProblemLine(stringResource(R.string.order_file_rename_gone))
        else if (model.question.form == form.form && model.question.question is EditQuestion.Newer)
            NewerVersion(model.question, words, !busy, onBringBack = {}, onLeave = close)
    }
}
