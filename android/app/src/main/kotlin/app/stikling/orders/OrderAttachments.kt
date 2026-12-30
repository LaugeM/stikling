package app.stikling.orders

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.stikling.Announced
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.core.moving.OrderFile
import app.stikling.core.orders.OrderPageData
import app.stikling.core.orders.Parcel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.ImageFormat
import app.stikling.photos.PhotoConverter
import app.stikling.photos.PhotoInbox
import app.stikling.plants.MenuRow
import app.stikling.plants.ProblemLine
import app.stikling.problems.*
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.*

@Composable
internal fun OrderAttachments(model: OrdersViewModel, order: Parcel, data: OrderPageData, copy: OrderFileSave, rename: (OrderFile) -> Unit) {
    val canEdit = data.canEdit
    val days = orderText().days
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(emptyList<OrderFile>()) }
    var previewRevision by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    val adding = model.addingTo == order.id
    val busy = working || adding || copy.busy
    var menu by rememberSaveable(model.fileOwner, order.id) { mutableStateOf<String?>(null) }
    var error by remember { mutableIntStateOf(0) }
    var deleting by rememberSaveable(model.space.id, order.id) { mutableStateOf<String?>(null) }
    suspend fun reload() {
        files = withContext(Dispatchers.IO) { model.files().list(order.id) }
    }
    LaunchedEffect(model.revision, adding) {
        try {
            reload()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = R.string.plants_failed
        }
    }
    fun run(failure: Int, work: suspend () -> Unit) {
        if (working || model.addingTo != null || copy.busy) return
        working = true
        model.clearAddError()
        copy.forget()
        error = 0
        scope.launch {
            try {
                work()
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            } finally {
                working = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { chosen ->
        model.addFiles(order.id, chosen)
    }

    if (files.isNotEmpty()) Heading(stringResource(R.string.order_file_heading))
    for (file in files) key(file.id) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val label = stringResource(R.string.order_file_open, file.name)
            Row(Modifier.weight(1f).clickable(enabled = !busy, role = Role.Button, onClickLabel = label) {
                run(R.string.order_file_unavailable) {
                    val copy = withContext(Dispatchers.IO) {
                        val bytes = model.files().read(order.id, file.id) { model.fetchFile(file.id) }
                        bytes?.let { viewerCopy(context, it) }
                    }
                    if (copy == null) error = R.string.order_file_unavailable
                    else try {
                        check(model.current())
                        previewRevision++
                        val uri = FileProvider.getUriForFile(context, PhotoInbox.authority(context), copy)
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (e: CancellationException) {
                        copy.delete()
                        throw e
                    } catch (e: RuntimeException) {
                        copy.delete()
                        throw e
                    }
                }
            }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (file.contentType != ImageFormat.Pdf.contentType) Preview(model, file.id, data, previewRevision)
                Column {
                    Text(file.name)
                    val type = stringResource(if (file.contentType == ImageFormat.Pdf.contentType) R.string.order_file_pdf else R.string.order_file_image)
                    val added = file.addedAt?.toLocalDateTime(TimeZone.currentSystemDefault())?.date
                    Muted(listOfNotNull(type, Formatter.formatShortFileSize(context, file.size),
                        added?.let { days.date(it, model.today) }).joinToString(" · "))
                }
            }
            IconButton(onClick = { menu = file.id }, enabled = !busy, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_dots), stringResource(R.string.order_file_options, file.name))
            }
        }
    }
    if (canEdit && files.size < FileRules.MAX_FILES_PER_RECORD) {
        SecondaryButton(stringResource(R.string.order_file_add), !busy && model.addingTo == null, {
            error = 0
            picker.launch(arrayOf("application/pdf", "image/*"))
        })
    }
    files.firstOrNull { it.id == menu }?.let { file ->
        FormSheet(close = { menu = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Heading(file.name, Modifier.padding(horizontal = 20.dp))
                if (canEdit) MenuRow(R.drawable.ic_edit, stringResource(R.string.order_file_rename), null, !busy) {
                    menu = null
                    rename(file)
                }
                MenuRow(R.drawable.ic_save_file, stringResource(R.string.order_file_save_to_device), null, !busy) {
                    menu = null
                    model.clearAddError()
                    error = 0
                    copy.start(file.id)
                }
                if (canEdit) MenuRow(R.drawable.ic_bin, stringResource(R.string.problems_app_delete), null, !busy, danger = true) {
                    menu = null
                    deleting = file.id
                }
            }
        }
    }
    if (busy) app.stikling.Loading(Modifier.padding(8.dp))
    val problem = model.addError?.takeIf { it.first == order.id }?.second ?: error
    if (problem != 0) ProblemLine(stringResource(problem))
    copy.message?.let { message ->
        if (message == R.string.order_file_copied) Announced { Text(stringResource(message)) }
        else ProblemLine(stringResource(message))
    }
    if (canEdit) files.firstOrNull { it.id == deleting }?.let { file ->
        Confirm(file.name + "\n" + stringResource(R.string.order_file_ask), stringResource(R.string.problems_app_delete), {
            deleting = null
            run(R.string.order_file_delete_failed) { withContext(Dispatchers.IO) { model.files().delete(order.id, file.id) } }
        }) { deleting = null }
    }
}

internal suspend fun addFile(context: Context, files: OrderFiles, order: String, uri: Uri) {
    val source = PhotoInbox(context.applicationContext).fetch(Uuid.random().toString(), uri)
    try {
        val header = ByteArray(5)
        source.copy.inputStream().use { it.read(header) }
        val bytes = if (FileRules.formatOf(header) == ImageFormat.Pdf) {
            require(source.copy.length() <= FileRules.MAX_FILE_BYTES)
            source.copy.readBytes()
        } else PhotoConverter.attachment(source.copy)
        files.add(order, source.name, bytes)
    } finally {
        source.copy.delete()
    }
}

/** A viewer can pass the URI to another activity before returning. Let the copy outlive that handoff. */
internal fun cleanOrderCopies(cache: File, before: Long = System.currentTimeMillis() - 24 * 60 * 60 * 1000L) {
    File(cache, "open-orders").listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
}

private fun viewerCopy(context: Context, bytes: ByteArray): File {
    val folder = File(context.cacheDir, "open-orders").apply { mkdirs() }
    cleanOrderCopies(context.cacheDir)
    val extension = requireNotNull(FileRules.formatOf(bytes)).extension
    val copy = File.createTempFile("order", ".$extension", folder)
    try {
        copy.writeBytes(bytes)
        return copy
    } catch (e: Exception) {
        copy.delete()
        throw e
    }
}

@Composable
private fun Preview(model: OrdersViewModel, id: String, data: OrderPageData, revision: Int) {
    val image by produceState<android.graphics.Bitmap?>(null, data, id, revision) {
        value = withContext(Dispatchers.IO) {
            try {
                val bytes = model.media.file(model.space, id) ?: return@withContext null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inJustDecodeBounds = false
                options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 160).coerceAtLeast(1)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }
    image?.let { Image(it.asImageBitmap(), null, Modifier.size(48.dp)) }
}
