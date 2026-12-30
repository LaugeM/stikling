package app.stikling.receiving

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.receiving.ShareCopy
import app.stikling.core.storage.RecordKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

/** Keeps the preview and a save going when the phone is turned. Opening the page again starts fresh. */
internal class ReceiveWork : ViewModel() {
    private var current: Page? = null

    fun page(visit: String, error: Int?): Page =
        current?.takeIf { it.visit == visit } ?: Page(visit, error).also { current = it }

    class Shown(val active: ActiveRecords, val token: String, val copy: ShareCopy, val check: ReceiveCheck)

    private class Saved(val check: ReceiveCheck, val error: Int? = null, val open: Boolean = false)

    inner class Page(val visit: String, error: Int?) {
        private var shown by mutableStateOf<Shown?>(null)
        var error by mutableStateOf(error)
        var attempt by mutableIntStateOf(0)
        var progress by mutableStateOf(0 to 0)
            private set
        /** A sync goes before the save, and it can take a while. */
        var syncing by mutableStateOf(false)
            private set
        var busy by mutableStateOf(false)
            private set
        var cancelling by mutableStateOf(false)
            private set
        /** The copy is saved with all its photos, so the page can open it. */
        var arrived by mutableStateOf(false)
        /** False again after Android has stopped the app, when a save that was under way is gone. */
        var started = false
            private set
        private var loaded: Any? = null
        private var job: Job? = null

        fun shown(active: ActiveRecords, token: String?) = shown?.takeIf { it.active == active && it.token == token }

        suspend fun load(app: StiklingApplication, active: ActiveRecords, token: String, api: SharedCopies) {
            val wanted = Triple(active, token, attempt)
            if (busy) return
            if (loaded == wanted) return refresh(app, active, token)
            error = null
            try {
                val copy = shown(active, token)?.copy ?: api.copy(token)
                val check = withContext(Dispatchers.IO) { service(app, active).checkCopy(copy) }
                shown = Shown(active, token, copy, check)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = when ((e as? LinkFailure)?.problem) {
                    LinkError.NotFound -> R.string.receive_not_found
                    LinkError.Gone -> R.string.receive_gone
                    LinkError.Unreadable -> R.string.receive_unreadable
                    else -> R.string.receive_offline
                }
            }
            loaded = wanted
        }

        /** The page is shown again, or the collection has changed. What was said about the last save stays while it is true. */
        private suspend fun refresh(app: StiklingApplication, active: ActiveRecords, token: String) {
            val old = shown(active, token) ?: return
            val check = try {
                withContext(Dispatchers.IO) { service(app, active).checkCopy(old.copy) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            if (busy) return
            if (check.here != old.check.here) error = null
            shown = Shown(active, token, old.copy, check)
        }

        fun save(app: StiklingApplication, active: ActiveRecords, form: ReceiveForm, api: SharedCopies) {
            val before = shown?.takeIf { it.active == active } ?: return
            if (busy || !active.canEdit) return
            fun show(check: ReceiveCheck) { shown = Shown(active, before.token, before.copy, check) }
            busy = true
            started = true
            cancelling = false
            error = null
            progress = 0 to 0
            job = viewModelScope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) { write(app, before, form, api) }
                    show(saved.check)
                    error = saved.error
                    arrived = saved.open
                } catch (e: CancellationException) {
                    if (!cancelling) throw e
                    // It can have been saved just before, and then the page has to say so.
                    try {
                        show(withContext(NonCancellable + Dispatchers.IO) { service(app, active).checkCopy(before.copy) })
                    } catch (_: Exception) {
                        error = R.string.receive_changed
                    }
                } catch (e: Exception) {
                    if (e is PendingImages) show(before.check.copy(subject = withContext(Dispatchers.IO) {
                        app.records.open().find(RecordKey(active.space, before.copy.kind, before.copy.localId))
                    }))
                    error = when (e) {
                        is PendingImages -> R.string.receive_pending
                        is ChangedCopy -> R.string.receive_changed
                        is NotPulled -> if (app.sync.state.value.tooOld) R.string.sync_too_old else R.string.receive_unchecked
                        else -> R.string.receive_failed
                    }
                } finally {
                    busy = false
                    cancelling = false
                }
            }
        }

        fun cancel() {
            if (!busy) return
            cancelling = true
            job?.cancel()
        }

        private suspend fun write(app: StiklingApplication, before: Shown, form: ReceiveForm, api: SharedCopies): Saved {
            val active = before.active
            val copy = before.copy
            // The same copy can have been saved on another device. It has the same ids there, so saving it
            // here before it has arrived would replace what was changed in it since.
            syncing = active.login != null
            try {
                if (!app.sync.pullNow(active)) throw NotPulled()
            } finally {
                syncing = false
            }
            val service = service(app, active)
            val now = service.checkCopy(copy)
            if (before.check.here) {
                // Deleted elsewhere since. Only the button that brings it back may do that.
                if (!now.here) return Saved(now, R.string.receive_changed)
            } else {
                if (now.here) return Saved(now)
                if (now.subject?.json != before.check.subject?.json ||
                    form.location in before.check.locations && form.location !in now.locations
                ) return Saved(now, R.string.receive_changed)
            }
            val dir = File(app.cacheDir.resolve("received"), UUID.randomUUID().toString())
            try {
                check(dir.mkdirs())
                val fetched = service.download(now, dir, { api.photo(before.token, it) }) { done, total ->
                    progress = done to total
                }
                app.sync.commitReceived(active) { service.commit(copy, now, form, dir, fetched) }
                val after = service.checkCopy(copy)
                val whole = after.here && after.missing.isEmpty()
                return Saved(after, if (whole) null else R.string.receive_partial, open = whole)
            } finally {
                dir.deleteRecursively()
            }
        }

        private suspend fun service(app: StiklingApplication, active: ActiveRecords) =
            ReceiveSession(app.records.open(), app.media, active, { app.sync.state.value.active }) { app.sync.localWrite(active) }
    }
}
