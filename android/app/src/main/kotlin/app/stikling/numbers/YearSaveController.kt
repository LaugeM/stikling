package app.stikling.numbers

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.stikling.R
import app.stikling.core.stats.YearSaveTicket
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class YearSaveController(
    val busy: Boolean,
    val message: Int?,
    val publish: (YearSaveSnapshot?) -> Unit,
    val unavailable: () -> Unit,
    /** The message is about an earlier file. A save under way keeps its own. */
    val forget: () -> Unit,
    val save: suspend (File,String,YearSaveSnapshot) -> Unit,
)

/** Registered outside the loaded year/owner subtree, including when a restored screen is still loading.
 * Android can deliver its saved activity result before the real year deck has been read again.
 */
@Composable
internal fun rememberYearSaveController(owner: String?, revision: Long? = null): YearSaveController {
    val context=LocalContext.current
    val app=context.applicationContext
    val store=remember(app) { YearPendingStore(app.noBackupFilesDir,app.cacheDir) }
    val currentOwner by rememberUpdatedState(owner)
    val currentRevision by rememberUpdatedState(revision)
    var raw by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var destination by rememberSaveable { mutableStateOf<String?>(null) }
    var persisted by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<Int?>(null) }
    var published by remember { mutableStateOf<YearSaveSnapshot?>(null) }
    var unavailable by remember { mutableStateOf(false) }

    fun finish(error: Int?) {
        val ticket=YearSaveTicket.restore(raw);val uri=destination?.let(Uri::parse)
        if (persisted && uri!=null) runCatching {
            app.contentResolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        ticket?.let { runCatching { store.remove(it) } }
        raw=null;destination=null;persisted=false;message=error
    }

    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri=result.data?.data
        if (result.resultCode!=Activity.RESULT_OK || uri==null) {
            finish(if(result.resultCode==Activity.RESULT_OK) R.string.numbers_year_save_failed else null)
        } else if (YearSaveTicket.restore(raw)==null) {
            // A successful picker result is NOT a successful save. In particular, never silently leave an empty document.
            finish(R.string.numbers_year_save_failed)
        } else {
            // A document returned by this explicit user action. Keep only the write grant, and release it at completion.
            persisted=runCatching {
                app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.isSuccess
            destination=uri.toString()
        }
    }

    val ticket=YearSaveTicket.restore(raw)
    val uri=destination?.let(Uri::parse)
    val snapshot=published
    LaunchedEffect(uri,ticket,owner,revision,snapshot,unavailable) {
        if (uri==null) return@LaunchedEffect
        if (ticket==null || unavailable || (owner!=null && owner!=ticket.owner)) {
            finish(R.string.numbers_year_save_failed);return@LaunchedEffect
        }
        // Result restoration can precede data restoration, and a sync can come while the picker is in front.
        // Do not copy until the deck was read from the collection as it is now.
        if (snapshot==null || owner==null || snapshot.revision!=revision) {
            // A fresh Activity may still be opening its local store. A new snapshot restarts this effect;
            // otherwise do not leave a returned picker permanently looking busy with no saved file.
            kotlinx.coroutines.delay(30_000)
            finish(R.string.numbers_year_save_failed)
            return@LaunchedEffect
        }
        try {
            withContext(Dispatchers.IO) {
                store.write(ticket,snapshot,checkCurrent={
                    check(currentOwner==ticket.owner && published==snapshot && currentRevision==snapshot.revision && !unavailable)
                }) {
                    // A recreated Activity can repeat a partially interrupted copy from the beginning.
                    checkNotNull(app.contentResolver.openOutputStream(uri,"wt"))
                }
            }
            currentCoroutineContext().ensureActive()
            finish(R.string.numbers_year_saved)
        } catch (e: CancellationException) {
            // Keep the durable ticket, destination and grant; the replacement Activity resumes the copy.
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            finish(R.string.numbers_year_save_failed)
        }
    }
    return YearSaveController(raw!=null || destination!=null,message,
        publish={ value -> published=value;unavailable=false },
        unavailable={ published=null;unavailable=true },
        forget={ if (raw==null && destination==null) message=null },
        save={ file,mime,deck ->
            check(raw==null && destination==null && published==deck && currentOwner==deck.owner)
            message=null
            val pending=withContext(Dispatchers.IO) { store.prepare(file,deck) }
            try {
                // The same cards read again, after a sync, are still the ones to save.
                check(published?.deck==deck.deck && currentOwner==deck.owner)
                deck.media.checkOwner()
                raw=pending.saved()
                picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime).putExtra(Intent.EXTRA_TITLE,pending.name))
            } catch (e: Throwable) {
                raw=null;store.remove(pending);throw e
            }
        })
}

@Composable
internal fun YearSaveMessage(controller: YearSaveController, modifier: Modifier = Modifier) {
    controller.message?.let { Text(stringResource(it),modifier.semantics { liveRegion=LiveRegionMode.Polite }) }
}
