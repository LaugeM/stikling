package app.stikling.sharing

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.SignIn
import app.stikling.core.sync.SyncKinds
import app.stikling.plantform.SwitchRow
import app.stikling.problems.Body
import app.stikling.problems.Buttons
import app.stikling.problems.ErrorLine
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What to say before a link is sent whose note in the name isn't on its page yet, by what the link is about. It
 * outlives the panel, which can be gone when the note turns out not to be saved. Unanswered from before the link is
 * asked for until the note has been saved or not.
 */
internal val notesOnTheirWay = ConcurrentHashMap<String, CompletableDeferred<Int>>()

/** Signing in from the offer. MainActivity provides it, as it does for the photo identification. */
internal val LocalPassOnSignIn = staticCompositionLocalOf<SignIn?> { null }

/** The share link of one plant or propagation, through the app's own client. */
internal interface PassOnLinks {
    /** The collection and the plant or propagation in it, the same each time the panel is opened for it. */
    val about: String

    /** The link that is on for it, or null when sharing is off. */
    suspend fun read(): ShareLink?

    /** Makes the link, or answers the one that is on already. */
    suspend fun create(showNotes: Boolean): ShareLink
}

/** The app's share link client, the one the Share sheet uses. */
internal fun passOnLinks(api: SharingApi, collection: String, subjectId: String, propagation: Boolean): PassOnLinks =
    object : PassOnLinks {
        override val about = "$collection/$propagation/$subjectId"
        override suspend fun read(): ShareLink? = api.link(subjectId, propagation)
        override suspend fun create(showNotes: Boolean): ShareLink = api.createLink(subjectId, propagation, showNotes)
    }

/** The same for [active]. Null when there is no account to ask. */
internal fun passOnLinks(app: StiklingApplication, active: ActiveRecords, subjectId: String, propagation: Boolean): PassOnLinks? {
    val login = active.login ?: return null
    val collection = active.collectionId ?: return null
    val api = sharingApi(app.account, login, collection) {
        app.sync.state.value.active == active && app.sync.isSignedIn(active)
    }
    return passOnLinks(api, collection, subjectId, propagation)
}

/**
 * Syncs, and says whether the server has everything from this phone. A page made before that could show
 * something that was just taken out here.
 */
internal suspend fun passOnSynced(app: StiklingApplication, active: ActiveRecords): Boolean =
    app.sync.pullNow(active) &&
        app.records.open().pending(active.space, SyncKinds.collection.toSet(), 1, null).isEmpty()

/** What the plant page hands to the offer: whether there is an account, its link client, and how to sync. */
internal class PassOnSetup(val signedIn: Boolean = false, val links: PassOnLinks? = null, val sync: suspend () -> Boolean = { true })

/**
 * Offered right after something was given away or sold: a link to its photos and story, to send to whoever
 * got it. It makes the share link of the plant or propagation without opening the whole Share sheet: sync
 * first, then ask the server for the link, then open Android's share menu with it. "Change what the page
 * shows" hands over to that sheet. Callers only show this panel where accounts are available.
 */
@Composable
internal fun PassOnPanel(
    /** Whether there is an account, which a link on the server needs. */
    signedIn: Boolean,
    /** The locality or code it carries from its parent line, when it has none of its own. */
    carriedNote: String?,
    /** Its share link, through the app's own client. Null when there is no account to ask. */
    links: PassOnLinks?,
    /** Syncs before the server is asked for the link. False when changes are still only on this phone. */
    sync: suspend () -> Boolean,
    /** Writes the carried note into its name, once the link has been made. False when it wasn't saved. */
    addNote: suspend (String) -> Boolean,
    /** Not now, or after the share menu was opened. */
    close: () -> Unit,
    /** Opens the Share sheet on the link. */
    onChangePage: () -> Unit,
) {
    val signIn = LocalPassOnSignIn.current
    if (!signedIn) {
        Body(stringResource(R.string.pass_on_needs_account))
        Buttons {
            if (signIn != null) PrimaryButton(stringResource(R.string.sign_in), !signIn.busy, {
                close()
                signIn.start()
            })
            QuietButton(stringResource(R.string.pass_on_not_now), true, close)
        }
        return
    }

    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val scope = rememberCoroutineScope()
    // Each belongs to the plant or propagation the offer is about
    var showNotes by rememberSaveable(links?.about) { mutableStateOf(true) }
    // Off until the person asks for it
    var addToName by rememberSaveable(links?.about) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable(links?.about) { mutableStateOf(0) }
    var copied by rememberSaveable(links?.about) { mutableStateOf(false) }
    var toldOfNotes by rememberSaveable(links?.about) { mutableStateOf(false) }
    var link by remember(links?.about) { mutableStateOf<ShareLink?>(null) }

    LaunchedEffect(links) {
        if (links == null || link != null) return@LaunchedEffect
        val there = try {
            links.read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A link that is there already is used as soon as it can be read. Until then the switches stay.
            null
        }
        // A link made while this was read is newer than the answer
        if (link == null) link = there
    }

    // The share menu couldn't be opened, so the link goes on the clipboard instead, as on the web
    fun copyLink(url: String) {
        val copier = context.getSystemService(ClipboardManager::class.java)
        val done = copier != null && try {
            copier.setPrimaryClip(ClipData.newPlainText(null, url))
            true
        } catch (_: RuntimeException) {
            false
        }
        if (done) {
            copied = true
            error = 0
        } else {
            error = R.string.pass_on_copy_failed
        }
    }

    fun share(url: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        try {
            context.startActivity(Intent.createChooser(send, null))
            close()
        } catch (_: ActivityNotFoundException) {
            copyLink(url)
        } catch (_: SecurityException) {
            copyLink(url)
        }
    }

    // A link that was on already keeps what it shows. When that is the notes the person just turned off, they are
    // told once before it is sent, and can change the page first.
    suspend fun shareKnown(known: ShareLink) {
        // Waits for a note that is still being saved, so a failure is known before the link leaves
        val about = links?.about.orEmpty()
        val waiting = notesOnTheirWay[about]
        val note = waiting?.await()
        // Only the one that was read, since another try for the same plant can have put its own there
        if (waiting != null) notesOnTheirWay.remove(about, waiting)
        if (note != null) error = note
        else if (!showNotes && known.showNotes && !toldOfNotes) {
            toldOfNotes = true
            error = R.string.pass_on_notes_are_on
        } else share(known.url)
    }

    fun failed(e: Exception) {
        if (e is SharingFailure && (e.status == 401 || e.status == 403)) app.sync.refresh()
        error = when (e) {
            is SharingFailure -> e.words() ?: R.string.publish_unknown
            is IOException -> R.string.pass_on_offline
            else -> R.string.publish_unknown
        }
    }

    fun send() {
        if (busy || links == null) return
        error = 0
        copied = false
        val known = link
        if (known != null) {
            busy = true
            scope.launch {
                try {
                    shareKnown(known)
                } finally {
                    busy = false
                }
            }
            return
        }
        busy = true
        scope.launch {
            try {
                // The page has to be on the server before it can be shown from there, so it is synced first
                if (!sync()) {
                    error = R.string.publish_sync
                    return@launch
                }
                // Turning the phone or closing the sheet must not leave the link on without the note that was asked for
                val made = withContext(NonCancellable) {
                    val note = carriedNote?.takeIf { addToName }
                    // From before the link is there, since a panel opened meanwhile can find it at once
                    val outcome = note?.let { CompletableDeferred<Int>().also { notesOnTheirWay[links.about] = it } }
                    // One that is still being saved by an earlier try stays, so its answer is told
                    if (note == null) notesOnTheirWay[links.about]?.takeIf { it.isCompleted }?.let { notesOnTheirWay.remove(links.about, it) }
                    try {
                        links.create(showNotes).also {
                            link = it
                            // Only now, so a link that failed writes nothing
                            if (note != null) {
                                val saved = try {
                                    addNote(note)
                                } catch (_: Exception) {
                                    false
                                }
                                outcome?.complete(if (saved) R.string.pass_on_note_waiting else R.string.pass_on_note_failed)
                            }
                        }
                    } catch (e: SharingFailure) {
                        // The server said no, so there is no link and no note to tell about later
                        if (outcome != null && e.status in 400..499) notesOnTheirWay.remove(links.about, outcome)
                        throw e
                    } finally {
                        // The answer can be lost after the link was made, and then the note was never written
                        outcome?.complete(R.string.pass_on_note_failed)
                    }
                }
                // Closed or turned meanwhile, so nothing may open from here
                currentCoroutineContext().ensureActive()
                // The page on the server needs the note too. Until it is there the person is told before anything is sent.
                val waiting = notesOnTheirWay[links.about]
                if (waiting?.await() == R.string.pass_on_note_waiting) try {
                    if (sync()) notesOnTheirWay.remove(links.about, waiting)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                currentCoroutineContext().ensureActive()
                shareKnown(made)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Body(stringResource(R.string.pass_on_intro))
        if (link == null) {
            SwitchRow(stringResource(R.string.pass_on_show_notes), showNotes) { if (!busy) showNotes = it }
            if (carriedNote != null) {
                SwitchRow(stringResource(R.string.plant_actions_add_note, carriedNote), addToName) { if (!busy) addToName = it }
            }
        }
        if (error != 0) ErrorLine(stringResource(error, MAX_SHARED_PAGES))
        Buttons {
            PrimaryButton(stringResource(if (busy) R.string.pass_on_making else R.string.pass_on_send), !busy && links != null, { send() })
            if (link != null) QuietButton(stringResource(R.string.pass_on_change), true, onChangePage)
            QuietButton(stringResource(R.string.pass_on_not_now), true, close)
        }
        if (copied) Announced {
            Text(stringResource(R.string.pass_on_copied), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The offer in a sheet of its own. Its title is the web's for it: "Send its history". */
@Composable
internal fun PassOnSheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    FormSheet(close) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.batch_end_propagations_det_send_history),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}
