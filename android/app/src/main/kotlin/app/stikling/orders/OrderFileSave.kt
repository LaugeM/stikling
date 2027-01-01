package app.stikling.orders

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.stikling.R
import app.stikling.photos.PhotoInbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

internal class OrderFileSave(val busy: Boolean, val message: Int?, val start: (String) -> Unit, val forget: () -> Unit)

@Serializable
private data class CopyRequest(val token: String, val owner: String, val order: String, val file: String,
                               val fingerprint: String, val destination: String? = null)
private val requestSaver = Saver<CopyRequest?, String>({ it?.let { r -> Json.encodeToString(r) } }, { Json.decodeFromString(it) })

/** Register before the order loads: the document picker can return to a freshly recreated activity. */
@Composable
internal fun rememberOrderFileSave(model: AttachmentModel, order: String): OrderFileSave = key(model.fileOwner, order) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    // Only the source id and fingerprint and the chosen URI belong in saved state, never the attachment bytes.
    var request by rememberSaveable(model.fileOwner, order, stateSaver = requestSaver) { mutableStateOf(null) }
    var message by rememberSaveable(model.fileOwner, order) { mutableStateOf<Int?>(null) }

    fun finish(result: Int?) {
        request = null
        message = result
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        val awaiting = request
        when {
            awaiting?.destination != null -> Unit // Ignore a second delivery while writing.
            result.resultCode != Activity.RESULT_OK -> finish(null)
            awaiting == null || awaiting.owner != model.fileOwner || awaiting.order != order || !model.current() ||
                uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority?.substringAfterLast('@') == PhotoInbox.authority(context) -> finish(R.string.order_file_copy_failed)
            else -> request = awaiting.copy(destination = uri.toString())
        }
    }
    LaunchedEffect(request) {
        val chosen = request ?: return@LaunchedEffect
        val uri = chosen.destination?.let(Uri::parse) ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                check(model.fileOwner == chosen.owner && order == chosen.order && model.current())
                model.fileCopies.once(chosen.token) {
                    model.files().writeCopy(order, chosen.file, chosen.fingerprint) {
                        // A recreated activity resumes an interrupted copy to the very same document, not a second file.
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    }
                }
            }
            finish(R.string.order_file_copied)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            finish(R.string.order_file_copy_failed)
        }
    }

    OrderFileSave(preparing || request != null, message, start = { id ->
        if (!preparing && request == null && model.current()) {
            preparing = true
            message = null
            scope.launch {
                try {
                    val copy = withContext(Dispatchers.IO) { model.files().prepareCopy(order, id) { model.fetchFile(id) } }
                    if (copy == null) finish(R.string.order_file_not_here)
                    else {
                        check(model.current())
                        request = CopyRequest(Uuid.random().toString(), model.fileOwner, order, id, copy.fingerprint)
                        picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(copy.mime).putExtra(Intent.EXTRA_TITLE, copy.title))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    finish(R.string.order_file_copy_failed)
                } finally {
                    preparing = false
                }
            }
        }
    }, forget = { if (!preparing && request == null) message = null })
}
