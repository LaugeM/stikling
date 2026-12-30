package app.stikling.today

import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.edits.sheetOwner
import app.stikling.share.CardPairStart
import app.stikling.sharing.ShareSheet
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.SettingsUnavailableException
import app.stikling.StiklingApplication
import app.stikling.account.hasNetwork
import app.stikling.core.today.TodayMemories
import app.stikling.core.today.LocalYearChoices
import app.stikling.core.today.YearChoiceWrite
import app.stikling.core.today.hideSeason
import app.stikling.core.today.publishHiddenSeason
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.AnniversaryWindow
import app.stikling.core.today.WriteContext
import app.stikling.core.today.dismissAnniversaries
import app.stikling.numbers.YearArtwork
import app.stikling.numbers.YearMediaAccess
import app.stikling.numbers.drawYearArtwork
import app.stikling.storage.saveWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class MemoryButton { Anniversaries, Year }

internal data class MemoryActions(
    val openPlant: (String) -> Unit,
    val dismiss: ((List<AnniversaryWindow>) -> Unit)?,
    val hide: ((Int) -> Unit)?,
    val share: (MemoryPair) -> Unit,
    val thumbnail: suspend (YearArtwork) -> ImageBitmap?,
    val busy: MemoryButton?,
    val error: Pair<MemoryButton, Int>?,
    val revision: Long,
    val completed: MemoryButton? = null,
    val onlyOnDevice: Int? = null,
)

/** Dismissals are collection records. Every role can hide its own season, including before personal settings arrive. */
internal class MemorySession(
    val store: RecordStore, val owner: ActiveRecords, val current: () -> ActiveRecords?, val clock: Clock,
    val zone: TimeZone, val recheck: suspend () -> Unit, val saved: () -> Unit, val local: LocalYearChoices,
) {
    private fun context(personal: Boolean) = WriteContext(if (personal) owner.person else owner.space, clock.now(),
        zone, owner.personId) { error("These records have stable ids.") }

    suspend fun dismiss(shown: List<AnniversaryWindow>): Boolean =
        store.saveWrites({ current() == owner && owner.canEdit }, saved) {
            store.dismissAnniversaries(shown, context(false)) to Unit
        }.first.isNotEmpty()

    private fun currentYear(year: Int) = current() == owner &&
        TodayMemories.season(clock.now().toLocalDateTime(zone).date, null) == year

    suspend fun hide(year: Int): Boolean {
        val result = store.hideSeason(context(true), year, local) { currentYear(year) }
        if (result == YearChoiceWrite.Settings) saved()
        return result != YearChoiceWrite.None
    }

    /** Null leaves the device receipt as-is; false means an existing personal record already matches. */
    suspend fun publish(year: Int, canRecheck: Boolean): Boolean? =
        store.publishHiddenSeason(context(true), year, local, { currentYear(year) }, canRecheck, recheck)
            .also { if (it == true) saved() }
}

internal data class MemoryActionState(val busy: MemoryButton? = null, val error: Pair<MemoryButton, Int>? = null,
    val completed: MemoryButton? = null)

internal class MemoryWriteModel(private val app: StiklingApplication, private val owner: ActiveRecords) : ViewModel() {
    val state = MutableStateFlow(MemoryActionState())

    private suspend fun session() = MemorySession(app.records.open(), owner, { app.sync.state.value.active },
        app.todayClock, TimeZone.currentSystemDefault(), { app.sync.recheckSettings(owner) },
        { app.sync.localWrite(owner) }, app.hiddenYears)

    suspend fun publishIfSafe(year: Int): Unit = withContext(Dispatchers.IO) {
        try {
            if (session().publish(year, hasNetwork(app)) != null) app.hiddenYears.forget(owner.person, year)
        } catch (e: CancellationException) { throw e }
        catch (_: SettingsUnavailableException) { /* Keep it here until a later pull or visit. */ }
        catch (e: Exception) { Log.w("Today", "Year choice kept on this device: ${e.javaClass.simpleName}") }
    }

    fun save(button: MemoryButton, action: suspend MemorySession.() -> Boolean) {
        if (state.value.busy != null) return
        state.value = MemoryActionState(busy = button)
        viewModelScope.launch {
            var failure: Int? = null
            var completed = false
            try {
                completed = withContext(Dispatchers.IO) {
                    session().action()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SettingsUnavailableException) {
                failure = R.string.synced_settings_needs_sync
            } catch (e: Exception) {
                Log.w("Today", "Look-back action failed: ${e.javaClass.simpleName}")
                failure = R.string.round_save_failed
            } finally {
                state.value = MemoryActionState(error = failure?.let { button to it }, completed = button.takeIf { completed })
            }
            // Focus only follows the tap, never a later visit to Today.
            val after = state.value
            kotlinx.coroutines.delay(3000)
            if (state.value === after) state.value = after.copy(completed = null)
        }
    }
}

@Composable
internal fun rememberMemoryActions(owner: ActiveRecords?, settingsReady: Boolean, revision: Long, openPlant: (String) -> Unit): MemoryActions? {
    if (owner == null) return null
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    return key(owner.sheetOwner) {
        val model: MemoryWriteModel = viewModel(key = "today-memories-${owner.space.id}-${System.identityHashCode(owner.login)}-${owner.role}") {
            MemoryWriteModel(app, owner)
        }
        val state by model.state.collectAsStateWithLifecycle()
        val receiptRevision by app.hiddenYears.revision.collectAsStateWithLifecycle()
        val pending = remember(owner.person, receiptRevision) { app.hiddenYears.read(owner.person) }
        LaunchedEffect(owner, settingsReady, revision, pending) {
            if (settingsReady && pending != null) model.publishIfSafe(pending)
        }
        val media = remember(owner) { YearMediaAccess(app, owner) { app.sync.state.value.active } }
        var pair by rememberSaveable { mutableStateOf<List<String>?>(null) }
        pair?.let { (plant, before, after, line) ->
            ShareSheet(owner, plant, propagation = false, start = CardPairStart(before, after, line)) { pair = null }
        }
        MemoryActions(
            openPlant = openPlant,
            dismiss = if (owner.canEdit) ({ shown -> model.save(MemoryButton.Anniversaries) { dismiss(shown) } }) else null,
            hide = { year -> model.save(MemoryButton.Year) { hide(year) } },
            share = { memory ->
                if (pair == null && state.busy == null && app.sync.state.value.active == owner)
                    pair = listOf(memory.plantId, memory.before.id, memory.after.id, "${memory.heading}.")
            },
            thumbnail = { art -> withContext(Dispatchers.IO) { drawYearArtwork(art, 176, media::photo).bitmap.asImageBitmap() } },
            busy = state.busy,
            error = state.error,
            revision = revision,
            completed = state.completed,
            onlyOnDevice = pending,
        )
    }
}
