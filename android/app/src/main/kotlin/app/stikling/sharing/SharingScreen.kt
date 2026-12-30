package app.stikling.sharing

import android.content.ActivityNotFoundException
import androidx.core.net.toUri
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.SyncKinds
import app.stikling.problems.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LinkActions(url: String) {
    val context = LocalContext.current
    fun open(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.publish_no_app, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.publish_no_app, Toast.LENGTH_SHORT).show()
        }
    }
    Body(url)
    Buttons {
        SecondaryButton(stringResource(R.string.publish_copy), true, {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, url))
            Toast.makeText(context, R.string.publish_copied, Toast.LENGTH_SHORT).show()
        })
        PrimaryButton(stringResource(R.string.publish_share), true, {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
            open(Intent.createChooser(send, null))
        })
        SecondaryButton(stringResource(R.string.publish_open), true, {
            open(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        })
    }
}

/** The Share sheet owns the subject. Other formats can use it without opening the Link panel. */
@Composable
internal fun ShareSheet(active: ActiveRecords, id: String, propagation: Boolean, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            SharingScreen(active, close, id, propagation)
        }
    }
}

private data class Snapshot(val store: RecordStore, val pages: List<PublicPage>, val link: ShareLink?)

@Composable
internal fun SharingScreen(active: ActiveRecords, back: () -> Unit, id: String? = null, propagation: Boolean = false) =
    key(active.space.id, active.role, id, propagation) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        val language = stringResource(R.string.today_language)
        val state by app.sync.state.collectAsStateWithLifecycle()
        val login = active.login
        val collection = active.collectionId
        val scope = rememberCoroutineScope()
        val holder = rememberSaveableStateHolder()
        var snapshot by remember { mutableStateOf<Snapshot?>(null) }
        var error by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var visibility by rememberSaveable { mutableStateOf(false) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        fun current() = app.sync.state.value.active == active && app.sync.isSignedIn(active)
        val api = remember(active) {
            if (login == null || collection == null) null else sharingApi(app.account, login, collection, ::current)
        }
        fun requestSharing(publishing: Boolean = false, change: (suspend SharingApi.() -> Unit)? = null) {
            if (api == null || busy || !current() || change != null && (!active.canEdit || snapshot == null)) return
            busy = true
            error = 0
            scope.launch {
                try {
                    val store = app.records.open()
                    if (publishing && (app.sync.state.value.running ||
                            store.pending(active.space, SyncKinds.collection.toSet(), 1, null).isNotEmpty())) {
                        app.sync.refresh()
                        error = R.string.publish_sync
                        return@launch
                    }
                    change?.invoke(api)
                    val answer = if (id == null) Snapshot(store, api.pages(), null)
                        else Snapshot(store, emptyList(), api.link(id, propagation))
                    if (current()) {
                        snapshot = answer
                        if (answer.pages.none { it.id == selected }) selected = null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    snapshot = null
                    error = when ((e as? SharingFailure)?.status) {
                        401, 403 -> {
                            app.sync.refresh()
                            R.string.publish_access
                        }
                        400 -> R.string.publish_invalid
                        409 -> R.string.publish_conflict
                        429 -> R.string.publish_limit
                        else -> R.string.publish_unknown
                    }
                } finally {
                    busy = false
                }
            }
        }
        LaunchedEffect(api) { requestSharing() }
        val data = snapshot
        if (state.active != active) return@key
        if (visibility && data != null && active.canEdit) {
            BackHandler { visibility = false }
            VisibilityScreen(data.store, active, ::current, { app.sync.localWrite(active) }, language) { visibility = false }
            return@key
        }
        val page = data?.pages?.find { it.id == selected }
        BackHandler(enabled = page != null) { selected = null }
        key(selected, error != 0) { Page {
            BackButton(stringResource(if (page != null) R.string.publish_title else if (id == null) R.string.more else R.string.back),
                { if (page != null) selected = null else back() })
            Title(stringResource(if (id == null) R.string.publish_title else R.string.publish_link))
            Muted(stringResource(R.string.publish_intro))
            if (api == null) Muted(stringResource(R.string.publish_login))
            if (error != 0) {
                ErrorLine(stringResource(error))
                if (error != R.string.publish_unknown && data == null) Muted(stringResource(R.string.publish_unknown))
                if (data == null) PrimaryButton(stringResource(R.string.publish_retry), !busy, { requestSharing() })
            }
            if (data != null) {
                val link = data.link
                // Keep drafts across a failed request, but never apply them to a changed server version.
                holder.SaveableStateProvider("${active.space.id}|$id|${page?.id}|${link?.id}|${page?.hashCode()}|${link?.hashCode()}") {
                    when {
                        id != null -> LinkScreen(data.store, active, language, id, propagation, link,
                            { notes -> requestSharing(true) { createLink(id, propagation, notes) } },
                            { draft -> if (link != null) requestSharing { saveLink(link, draft) } },
                            { if (link != null) requestSharing { removeLink(link) } })
                        page != null -> {
                            Heading(page.title ?: page.filter?.value ?: stringResource(
                                if (page.filter == null) R.string.publish_whole else R.string.publish_swap))
                            LinkActions(page.namedUrl ?: page.url)
                            if (page.namedUrl != null) Muted(page.url)
                            if (active.canEdit) {
                                PageForm(page, { requestSharing { save(page, it) } }, { requestSharing { name(page, it) } })
                                var confirm by rememberSaveable { mutableStateOf(false) }
                                QuietButton(stringResource(R.string.publish_off), true, { confirm = true }, danger = true)
                                if (confirm) Confirm(stringResource(R.string.publish_off_warning), stringResource(R.string.publish_off),
                                    { confirm = false; requestSharing { remove(page) } }, { confirm = false })
                            }
                        }
                        else -> CollectionPages(data.store, active, language, data.pages, { selected = it },
                            { visibility = true }, { filter -> requestSharing(true) { selected = create(filter, language).id } })
                    }
                }
            }
        }
        }
        if (busy) Dialog({}, DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
            Surface { CircularProgressIndicator() }
        }
    }
