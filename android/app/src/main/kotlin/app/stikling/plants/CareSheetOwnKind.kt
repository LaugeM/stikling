package app.stikling.plants

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.OwnCareKind
import app.stikling.core.model.displayNameOrder
import app.stikling.ownkinds.OwnKindNameField
import app.stikling.ownkinds.OwnKindUseFields
import app.stikling.ownkinds.OwnKindsSession
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal typealias AddCareKind = suspend (NewCareKind) -> OwnCareKind

/** The editor's explicit Add. The session checks the active collection/role again under the write lock. */
internal fun StiklingApplication.careKindAdder(active: ActiveRecords, language: String, clock: Clock = Clock.System): AddCareKind? {
    if (!active.canEdit) return null
    return { draft ->
        withContext(Dispatchers.IO) {
            OwnKindsSession(records.open(), active, clock, TimeZone.currentSystemDefault(), language == "da",
                isCurrent = { sync.state.value.active == active }, saved = { sync.localWrite(active) })
                .careKindForSheet(draft.name, draft.countsAs, draft.onHistory)
        }
    }
}

@Composable
internal fun CareSheetOwnChoices(kinds: List<OwnCareKind>, justAdded: OwnCareKind?, form: CareForm,
    change: (CareForm) -> Unit, canAdd: Boolean, busy: Boolean, startAdding: () -> Unit,
) {
    val extra = justAdded?.takeUnless { fresh -> kinds.any { it.id == fresh.id } }
    if (kinds.isEmpty() && extra == null && !canAdd) return
    val language = stringResource(R.string.today_language)
    val choices = remember(kinds, extra, language) {
        if (extra == null) kinds else (kinds + extra).sortedWith(compareBy(displayNameOrder(language)) { it.name })
    }
    Choices(R.string.plant_page_own) {
        for (own in choices) {
            Choice(form.choice == own.id, own.name.trim()) { change(form.pick(own)) }
        }
        if (canAdd) TextButton(startAdding, enabled = !busy) {
            Text(stringResource(R.string.care_sheet_add_your_own))
        }
    }
}

/** Add is separate from Log it. Back/Cancel returns to the intact care draft. */
@Composable
internal fun NewCareKindSheet(draft: NewCareKind, add: AddCareKind?, busy: Boolean, change: (NewCareKind) -> Unit,
    cancel: () -> Unit, picked: (OwnCareKind) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember(draft) { mutableStateOf(false) }
    val enabled = add != null && !busy && !saving
    fun submit() {
        if (add == null || busy || saving || draft.name.isBlank()) return
        saving = true
        failed = false
        scope.launch {
            try {
                picked(add(draft))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally { saving = false }
        }
    }
    Sheet(stringResource(R.string.own_kinds_care_sheet_add), stringResource(R.string.own_kinds_add),
        ready = add != null && draft.name.isNotBlank(), busy = saving || busy,
        problem = when { add == null -> SaveProblem.Refused; failed -> SaveProblem.Failed; else -> null },
        close = cancel, submit = ::submit, changed = draft != NewCareKind(), holds = true) {
        OwnKindNameField(draft.name, { change(draft.copy(name = it)) }, enabled)
        OwnKindUseFields(draft.countsAs?.ordinal, { change(draft.copy(countsAs = it)) },
            draft.onHistory, { change(draft.copy(onHistory = it)) }, enabled)
        TextButton(cancel, enabled = !saving && !busy) { Text(stringResource(R.string.cancel)) }
    }
}
