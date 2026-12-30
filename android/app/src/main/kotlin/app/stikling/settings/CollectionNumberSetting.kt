package app.stikling.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.FormSheet
import app.stikling.HelpRow
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.CollectionNumberPlan
import app.stikling.core.plants.NumberRangeFull
import app.stikling.edits.CollectionNumberSession
import app.stikling.core.edits.NumberPreview
import app.stikling.core.edits.NumberResult
import app.stikling.edits.sheetOwner
import app.stikling.problems.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** More → Settings → Your data. Like the web, this opens a preview sheet, not a second More destination. */
@Composable
internal fun CollectionNumberSetting(owner: ActiveRecords?) {
    if (owner == null || !owner.canEdit) return
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val session = remember(app, owner) {
        suspend {
            CollectionNumberSession(app.records.open(), owner,
                { app.sync.state.value.active?.takeIf(app.sync::isSignedIn) }, { app.sync.localWrite(owner) })
        }
    }
    key(owner.sheetOwner) {
        NumberSettingControl(owner.sheetOwner, language,
            read = { withContext(Dispatchers.Default) { session().open(language) } },
            // Turning the phone while it saves must not stop between the numbers and the sync that follows them
            apply = { stamp -> withContext(NonCancellable + Dispatchers.Default) { session().apply(stamp, language) } })
    }
}

@Composable
internal fun NumberSettingControl(
    ownerKey: String, language: String, read: suspend () -> NumberPreview, apply: suspend (String) -> NumberResult,
) {
    var open by rememberSaveable(ownerKey) { mutableStateOf(false) }
    var seen by rememberSaveable(ownerKey) { mutableStateOf<String?>(null) }
    var changed by rememberSaveable(ownerKey) { mutableStateOf(false) }
    var savedPlants by rememberSaveable(ownerKey) { mutableIntStateOf(-1) }
    var savedCuttings by rememberSaveable(ownerKey) { mutableIntStateOf(0) }
    var refreshNeeded by rememberSaveable(ownerKey) { mutableStateOf(false) }
    var preview by remember(ownerKey, language) { mutableStateOf<NumberPreview?>(null) }
    var error by remember(ownerKey) { mutableIntStateOf(0) }
    var tries by remember(ownerKey) { mutableIntStateOf(0) }
    var busy by remember(ownerKey) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val close = { if (!busy) { open = false; seen = null; preview = null; error = 0; changed = false } }

    fun show(new: NumberPreview) {
        if (seen != null && seen != new.stamp) changed = true
        seen = new.stamp
        preview = new
        error = 0
    }

    HelpRow(R.string.numbering_title, { if (!open) { savedPlants = -1; open = true } }, R.string.numbering_detail)
    if (savedPlants >= 0) {
        Announced { Body(numbered(savedPlants, savedCuttings)) }
        if (refreshNeeded) Announced { Muted(stringResource(R.string.numbering_refresh)) }
    }
    if (!open) return
    LaunchedEffect(ownerKey, language, tries) {
        try {
            show(read())
        } catch (e: CancellationException) { throw e }
        catch (_: NumberRangeFull) { changed = seen != null; error = R.string.numbering_full }
        catch (_: Exception) { error = R.string.numbering_failed }
    }

    fun confirm(shown: NumberPreview) {
        if (busy || preview !== shown) return
        busy = true
        scope.launch {
            try {
                when (val result = apply(shown.stamp)) {
                    is NumberResult.Changed -> { changed = true; show(result.preview) }
                    is NumberResult.Saved -> {
                        savedPlants = result.plants; savedCuttings = result.cuttings; refreshNeeded = result.refreshNeeded
                        open = false; seen = null; preview = null; error = 0; changed = false
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: NumberRangeFull) { preview = null; changed = true; error = R.string.numbering_full }
            catch (_: Exception) { error = R.string.round_save_failed }
            finally { busy = false }
        }
    }

    FormSheet(close, saving = busy) {
        key(seen) {
            val shown = preview
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Heading(stringResource(R.string.numbering_title)) }
                if (changed) item { Announced { Body(stringResource(R.string.numbering_changed)) } }
                if (error != 0) item { ErrorLine(stringResource(error)) }
                if (shown == null) {
                    if (error == 0) item { Muted(stringResource(R.string.loading)) }
                    else item { SecondaryButton(stringResource(R.string.plants_retry), !busy, { error = 0; tries++ }) }
                } else {
                    val plan = shown.plan
                    item { Body(numberPlanSummary(plan)) }
                    items(plan.plants, key = { "p:" + it.key.id }) { Body(stringResource(R.string.numbering_line, it.code, it.name)) }
                    items(plan.cuttings, key = { "c:" + it.key.id }) { Body(stringResource(R.string.numbering_line, it.code, it.name)) }
                    if (plan.plants.isNotEmpty() || plan.cuttings.isNotEmpty()) {
                        item { Muted(stringResource(R.string.numbering_hint)) }
                        item { PrimaryButton(stringResource(R.string.numbering_confirm), !busy, { confirm(shown) }, Modifier.fillMaxWidth()) }
                    }
                }
                item {
                    val empty = shown != null && shown.plan.plants.isEmpty() && shown.plan.cuttings.isEmpty()
                    SecondaryButton(stringResource(if (empty) R.string.act_close else R.string.cancel), !busy, close, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun numberPlanSummary(plan: CollectionNumberPlan): String {
    val p = plan.plants
    val c = plan.cuttings
    val plants = when (p.size) {
        0 -> null
        1 -> stringResource(R.string.numbering_one, p.first().code)
        else -> stringResource(R.string.numbering_plants, p.size, p.first().code, p.last().code)
    }
    val cuttings = when (c.size) {
        0 -> null
        1 -> stringResource(R.string.numbering_cutting)
        else -> stringResource(R.string.numbering_cuttings, c.size)
    }
    return when {
        plants == null && cuttings == null -> stringResource(R.string.numbering_empty)
        cuttings == null -> stringResource(R.string.numbering_just_plants, plants!!)
        plants == null -> stringResource(R.string.numbering_just_cuttings, cuttings)
        else -> stringResource(R.string.numbering_both, plants, cuttings)
    }
}

@Composable
private fun numbered(plants: Int, cuttings: Int): String {
    val p = pluralStringResource(R.plurals.today_plants, plants, plants)
    val c = pluralStringResource(R.plurals.sitter_sheet_cuttings, cuttings, cuttings)
    return when {
        plants > 0 && cuttings > 0 -> stringResource(R.string.numbering_saved_both, p, c)
        plants > 0 -> stringResource(R.string.numbering_saved_plants, p)
        cuttings > 0 -> stringResource(R.string.numbering_saved_cuttings, c)
        else -> stringResource(R.string.numbering_empty)
    }
}
