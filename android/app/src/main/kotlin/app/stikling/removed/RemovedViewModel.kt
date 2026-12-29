package app.stikling.removed

import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.PhotoRestoreBusy
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordStore
import app.stikling.core.tidy.*
import app.stikling.storage.EarlierRestoreUnfinishedException
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone

internal sealed interface RemovedNotice {
    data class Done(val row: RemovedPageRow, val mediaPending: Boolean = false) : RemovedNotice
    data object EarlierUnfinished : RemovedNotice
    data object PhotoBusy : RemovedNotice
    data object Gone : RemovedNotice
    data object Failed : RemovedNotice
}

/** True when what was put back, or the plant or propagation it opens, has been removed once more. */
private fun RemovedPageRow.removedAgainIn(page: RemovedPage): Boolean {
    val opens = if (item.kind == RemovedKind.Plant || item.kind == RemovedKind.Propagation) item.id else item.owner?.id
    return page.sections.any { section ->
        section.rows.any { row ->
            row.item.kind == item.kind && row.item.id == item.id ||
                (row.item.kind == RemovedKind.Plant || row.item.kind == RemovedKind.Propagation) && row.item.id == opens
        }
    }
}

internal class RemovedScreenState(
    private val scope: CoroutineScope,
    private val current: () -> ActiveRecords?,
    private val open: suspend (ActiveRecords) -> RemovedSession,
    private val put: suspend (RemovedSession, RemovedPageRow, RemovedPageLabels) -> RemovedRestored?,
    private val changed: (ActiveRecords) -> Unit,
    private val loadPage: suspend (RemovedSession, RemovedPageLabels) -> RemovedPage = { s,l -> s.load(l) },
) {
    private var owner: ActiveRecords? = null
    private var session: RemovedSession? = null
    private var requested: ActiveRecords? = null
    private var generation = 0L
    private var reading: Job? = null
    private var page by mutableStateOf<Pair<ActiveRecords, RemovedPage>?>(null)
    private var problem by mutableStateOf<ActiveRecords?>(null)
    private var message by mutableStateOf<Pair<ActiveRecords, RemovedNotice>?>(null)
    private var saving by mutableStateOf<ActiveRecords?>(null)

    fun page(active: ActiveRecords) = page?.takeIf { it.first == active && active.canEdit }?.second
    fun failed(active: ActiveRecords) = active == problem && active.canEdit
    fun notice(active: ActiveRecords) = message?.takeIf { it.first == active && active.canEdit }?.second
    fun busy(active: ActiveRecords) = saving == active

    fun load(active: ActiveRecords, labels: RemovedPageLabels) {
        reading?.cancel()
        val turn = ++generation
        if (requested != active) {
            session = null; owner = null; page = null; message = null; problem = null
        }
        requested = active
        if (!active.canEdit || current() != active) return
        reading = scope.launch {
            try {
                val opened = session?.takeIf { owner == active } ?: open(active)
                ensureActive()
                if (generation != turn || current() != active) return@launch
                // Only a successful open can attach a store to this collection.
                session = opened
                owner = active
                val result = loadPage(opened, labels)
                if (generation == turn && current() == active) {
                    page = active to result
                    problem = null
                    if ((message?.second as? RemovedNotice.Done)?.row?.removedAgainIn(result) == true) message = null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == turn && current() == active) problem = active }
        }
    }

    /** Busy is set before launching: two touches in the same event loop make one write. */
    fun restore(active: ActiveRecords, row: RemovedPageRow, labels: RemovedPageLabels) {
        val opened = session?.takeIf { owner == active } ?: return
        if (!active.canEdit || current() != active || saving != null || page(active)?.sections
                ?.none { row in it.rows } != false) return
        saving = active
        message = null
        scope.launch {
            try {
                val restored = put(opened, row, labels)
                if (restored != null) changed(active)
                if (current() == active && requested == active) {
                    message = active to (restored?.let { RemovedNotice.Done(it.row, it.mediaPending) } ?: RemovedNotice.Gone)
                    load(active, labels)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: PhotoRestoreBusy) {
                if (current() == active && requested == active) message = active to RemovedNotice.PhotoBusy
            }
            catch (_: EarlierRestoreUnfinishedException) {
                if (current() == active && requested == active) {
                    message = active to RemovedNotice.EarlierUnfinished
                    load(active, labels)
                }
            }
            catch (_: Exception) {
                if (current() == active && requested == active) {
                    message = active to RemovedNotice.Failed
                    load(active, labels)
                }
            } finally { saving = null }
        }
    }
}

internal class RemovedViewModel(
    private val app: StiklingApplication,
    openStore: suspend () -> RecordStore = { app.records.open() },
) : AndroidViewModel(app) {
    val screen = RemovedScreenState(viewModelScope,
        current = { app.sync.state.value.active },
        open = { owner ->
            val store = openStore()
            RemovedSession(store, app.media, owner, { app.sync.state.value.active }, Clock.System,
                TimeZone.currentSystemDefault())
        },
        put = { session, row, labels ->
            withContext(Dispatchers.Default) {
                if (row.item.kind == RemovedKind.Photo) {
                    app.sync.whilePuttingBackPhoto(session.active) { session.restore(row, labels) }
                } else session.restore(row, labels)
            }
        },
        changed = app.sync::localWrite,
        loadPage = { session, labels -> withContext(Dispatchers.Default) { session.load(labels) } })
}
