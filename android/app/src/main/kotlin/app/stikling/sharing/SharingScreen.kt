package app.stikling.sharing

import app.stikling.LocalMenuLabel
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.SyncKinds
import app.stikling.problems.*
import app.stikling.share.CardScreen
import app.stikling.share.CardPairStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
internal fun ShareSheet(active: ActiveRecords, id: String, propagation: Boolean, start: CardPairStart? = null, close: () -> Unit) {
    var link by rememberSaveable(active, id, propagation) { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    val back = { if (link) link = false else close() }
    Dialog(back, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            holder.SaveableStateProvider(if (link) "link" else "card") {
                if (link) SharingScreen(active, back, id, propagation)
                else CardScreen(active, id, propagation, { link = true }, close, start)
            }
        }
    }
}

/**
 * The words for an answer that settles it: the server turned the request down and changed nothing.
 * Null when it isn't known what happened.
 */
internal fun SharingFailure.words(): Int? = when (status) {
    400 -> R.string.publish_invalid
    401, 403 -> R.string.publish_access
    409 -> when (conflict) {
        Conflict.NameTaken -> R.string.publish_name_taken
        Conflict.TooManyPages -> R.string.publish_full
        Conflict.NotSynced -> R.string.publish_not_synced
        null -> R.string.publish_conflict
    }
    429 -> R.string.publish_limit
    else -> null
}

/** A page's own saves keep what is typed on it. A link's form starts over when the link has changed. */
internal fun sharingDraftKey(space: RecordSpace, id: String?, page: PublicPage?, link: ShareLink?) =
    "${space.id}|$id|${page?.id}|${link?.id}|${link?.hashCode()}"

/** The page with [message] below it, where it shows however far down someone has scrolled. */
@Composable
internal fun SharingPage(message: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Page(Modifier.weight(1f), content)
        Announced {
            if (message != null) Text(message, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Shown while the server is asked. Several slow answers in a row can take minutes, so it can be left. */
@Composable
internal fun SharingWait(stop: () -> Unit) {
    Dialog(stop, DialogProperties(dismissOnClickOutside = false)) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator()
                Announced { Text(stringResource(R.string.publish_waiting)) }
                QuietButton(stringResource(R.string.cancel), true, stop)
            }
        }
    }
}

private data class Snapshot(val store: RecordStore, val pages: List<PublicPage>, val link: ShareLink?)

@Composable
internal fun SharingScreen(active: ActiveRecords, back: () -> Unit, id: String? = null, propagation: Boolean = false) =
    key(active.space.id, active.role, id, propagation) {
        SharingContent(active, back, id, propagation)
    }

@Composable
private fun SharingContent(active: ActiveRecords, back: () -> Unit, id: String?, propagation: Boolean) {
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
    // Counts the requests, so one that was stopped can't change the screen afterwards.
    var turn by remember { mutableIntStateOf(0) }
    var request by remember { mutableStateOf<Job?>(null) }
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
        val mine = ++turn
        request = scope.launch {
            try {
                val store = app.records.open()
                if (publishing && (app.sync.state.value.running ||
                        store.pending(active.space, SyncKinds.collection.toSet(), 1, null).isNotEmpty())) {
                    app.sync.refresh()
                    if (mine == turn) error = R.string.publish_sync
                    return@launch
                }
                if (change != null) try {
                    api.change()
                } catch (e: SharingFailure) {
                    val words = e.words() ?: throw e
                    // Nothing was changed, so what the screen shows is still true.
                    if (mine == turn) error = words
                    if (e.status == 401 || e.status == 403) app.sync.refresh()
                    return@launch
                }
                val answer = if (id == null) Snapshot(store, api.pages(), null)
                    else Snapshot(store, emptyList(), api.link(id, propagation))
                if (mine == turn && current()) {
                    snapshot = answer
                    if (answer.pages.none { it.id == selected }) selected = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine != turn) return@launch
                snapshot = null
                val failure = e as? SharingFailure
                if (failure?.status == 401 || failure?.status == 403) app.sync.refresh()
                // After a change this was only the reading that failed, and the page may be public now.
                error = failure?.words()?.takeIf { change == null } ?: R.string.publish_unknown
            } finally {
                if (mine == turn) busy = false
            }
        }
    }
    fun stop() {
        val first = snapshot == null
        turn++
        busy = false
        request?.cancel()
        if (first) return back()
        // The server may have got the change before it was stopped.
        snapshot = null
        error = R.string.publish_unknown
    }
    fun select(page: String?) {
        selected = page
        error = 0
    }
    LaunchedEffect(api) { requestSharing() }
    val data = snapshot
    if (state.active != active) return
    if (visibility && data != null && active.canEdit) {
        BackHandler { visibility = false }
        VisibilityScreen(data.store, active, ::current, { app.sync.localWrite(active) }, language) { visibility = false }
        return
    }
    val page = data?.pages?.find { it.id == selected }
    BackHandler(enabled = page != null) { select(null) }
    key(selected) { SharingPage(if (error != 0 && data != null) stringResource(error, MAX_SHARED_PAGES) else null) {
        BackButton(stringResource(if (page != null) R.string.publish_title else if (id == null) LocalMenuLabel.current else R.string.back),
            { if (page != null) select(null) else back() })
        Title(stringResource(if (id == null) R.string.publish_title else R.string.publish_link))
        Muted(stringResource(R.string.publish_intro))
        if (api == null) Muted(stringResource(R.string.publish_login))
        if (error != 0 && data == null) {
            ErrorLine(stringResource(error, MAX_SHARED_PAGES))
            PrimaryButton(stringResource(R.string.publish_retry), !busy, { requestSharing() })
        }
        if (data != null) {
            val link = data.link
            // Keep drafts across a failed request.
            holder.SaveableStateProvider(sharingDraftKey(active.space, id, page, link)) {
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
                            PageForm(page, { requestSharing { save(page, it, language) } }, { requestSharing { name(page, it) } })
                            var confirm by rememberSaveable { mutableStateOf(false) }
                            QuietButton(stringResource(R.string.publish_off), true, { confirm = true }, danger = true)
                            if (confirm) Confirm(stringResource(R.string.publish_off_warning), stringResource(R.string.publish_off),
                                { confirm = false; requestSharing { remove(page) } }, { confirm = false })
                        }
                    }
                    else -> CollectionPages(data.store, active, language, data.pages, ::select,
                        { visibility = true }, { filter -> requestSharing(true) { selected = create(filter, language).id } })
                }
            }
        }
    }
    }
    if (busy) SharingWait(::stop)
}
