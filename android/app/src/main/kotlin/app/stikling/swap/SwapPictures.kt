package app.stikling.swap

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.core.propagations.drawPicturePreview
import app.stikling.core.propagations.experimentStyle
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.numbers.NumbersPicker
import app.stikling.numbers.yearShareIntent
import app.stikling.numbers.yearFingerprint
import app.stikling.problems.PrimaryButton
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PicturePreview(val identity: String, val images: List<DrawnSwapArtwork>) {
    val missing = images.sumOf { it.missing }
}

/** The swap list as pictures: a preview of each picture, and buttons to save or share them.
 * [collection] is the collection the tiles were read from; its photos are only read from that space.
 * [tiles] are the filtered, localized tiles the caller built; no subject records are queried here. */
@Composable
internal fun SwapPictures(collection: CollectionView, tiles: List<SwapTile>, owner: String,
    experimentName: String? = null, kicker: String? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val media = remember(collection, owner) {
        val active = app.sync.state.value.active
        SwapMediaAccess(app, collection.space, collection.revision) {
            check(active != null && active == app.sync.state.value.active && active.space == collection.space)
            app.collectionView.value
        }
    }
    val exporter = remember(media) { SwapFiles(media) }
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("swap-picture-options", 0) }
    val cardPrefs = remember(context) { context.getSharedPreferences("share-card", 0) }
    var formatName by rememberSaveable {
        // Use the ordinary card's last picture size; 2:3 is only offered on that card.
        // Keep accepting the earlier swap preference when there is no shared choice yet.
        val saved = cardPrefs.getString("picture", null)
        val last = if (saved != null) SwapPictureFormat.entries.find { it.label == saved }?.name
            else prefs.getString("swap-format", null)
        mutableStateOf(last ?: SwapPictureFormat.Square.name)
    }
    val format = SwapPictureFormat.entries.firstOrNull { it.name == formatName } ?: SwapPictureFormat.Square
    val title = experimentName ?: stringResource(R.string.swap_pictures_title)
    val res = context.resources

    val specs = remember(tiles, format, title, kicker, experimentName) {
        if (experimentName != null) {
            val limit = format.experimentStyle.maxRows
            val more = if (tiles.size > limit) res.getString(R.string.prop_result_more, tiles.size - limit) else null
            listOf(SwapArtwork(format, title, kicker, tiles.take(limit), experiment = true, more = more))
        } else {
            val pages = splitSwapTiles(tiles, format)
            pages.mapIndexed { index, page ->
                SwapArtwork(format, title,
                    if (pages.size > 1) res.getString(R.string.swap_pictures_page, index + 1, pages.size) else null,
                    page)
            }
        }
    }

    var preview by remember(specs, media) { mutableStateOf<Result<PicturePreview>?>(null) }
    var working by remember { mutableStateOf<Job?>(null) }
    var pendingFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingIdentity by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(specs) { specs.flatMap { it.tiles } }
    val identity = remember(specs, collection, owner) {
        yearFingerprint(listOf(collection.space.id, owner, format.name, title, kicker, specs.firstOrNull()?.more) +
            shown.flatMap { listOf(it.days?.toString(), it.name, it.detail, it.photoId, it.frame.toString(), it.propagation.toString()) })
    }
    // Keep a save/share receipt if only the in-memory revision changes, not for a different picture.
    var message by remember(identity) { mutableStateOf<Int?>(null) }
    suspend fun fingerprint() = withContext(Dispatchers.IO) {
        yearFingerprint(listOf(identity, media.photoIdentity(shown.mapNotNull { it.photoId }.distinct())))
    }
    val busy = working != null || pendingFolder != null

    LaunchedEffect(specs, media) {
        drawPicturePreview(Dispatchers.IO, { preview = it }) {
            val before = fingerprint()
            val results = specs.map { spec ->
                media.checkOwner()
                media.draw(spec, 432)
            }
            media.checkOwner()
            check(fingerprint() == before)
            PicturePreview(before, results)
        }
    }

    val picture = preview?.getOrNull()
    val drawn = picture?.images
    val missing = picture?.missing ?: 0

    // The document picker returns a URI to write the saved file to. The folder the exported
    // pictures are in is kept in saved state, so a recreated Activity still finds them.
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val folder = pendingFolder?.let(::File)
        val approved = pendingIdentity
        pendingFolder = null
        pendingIdentity = null
        if (approved == null || result.resultCode != Activity.RESULT_OK || result.data?.data == null) {
            folder?.deleteRecursively()
            if (result.resultCode == Activity.RESULT_OK) message = R.string.swap_pictures_save_failed
            return@rememberLauncherForActivityResult
        }
        val uri = result.data!!.data!!
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    media.checkOwner()
                    check(approved == fingerprint())
                    val files = specs.indices.map { File(requireNotNull(folder), specs[it].fileName(it, specs.size)) }
                    check(files.all { it.isFile })
                    if (files.isEmpty()) throw IllegalStateException("No file to save.")
                    val file = if (files.size == 1) files.single() else exporter.archive(files)
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    } ?: throw IllegalStateException("Could not open the destination.")
                    media.checkOwner()
                    folder?.deleteRecursively()
                }
                message = R.string.swap_pictures_saved
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = R.string.swap_pictures_save_failed
            }
        }
    }

    fun start(error: Int = R.string.swap_pictures_export_failed, action: suspend () -> Unit) {
        if (working != null || pendingFolder != null) return
        message = null
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { media.checkOwner(); action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = error }
            finally { working = null }
        }
        working = job
        job.start()
    }

    fun share(files: List<File>, mime: String) {
        media.checkOwner()
        context.startActivity(Intent.createChooser(yearShareIntent(context, files, mime), null))
    }

    suspend fun drop(files: List<File>) = withContext(NonCancellable + Dispatchers.IO) {
        files.firstOrNull()?.parentFile?.deleteRecursively()
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!busy) NumbersPicker(stringResource(R.string.swap_pictures_size), format, SwapPictureFormat.entries, { it.label }) { picked ->
            formatName = picked.name
            prefs.edit().putString("swap-format", formatName).apply()
            cardPrefs.edit().putString("picture", picked.label).apply()
        } else Text(stringResource(R.string.swap_pictures_size) + ": " + format.label)

        // The place is kept while the pictures are drawn, so the buttons below don't jump.
        val place = Modifier.fillMaxWidth().aspectRatio(format.width.toFloat() / format.height)
        if (preview == null) Spacer(place)
        drawn?.forEachIndexed { index, picture ->
            val description = if (experimentName != null) listOfNotNull(title, kicker,
                shown.joinToString(". ") { "${it.name}, ${it.detail}" }, specs.single().more).joinToString(". ")
            else stringResource(R.string.swap_pictures_alt, index + 1, drawn.size)
            Image(picture.bitmap.asImageBitmap(), contentDescription = description,
                modifier = place.semantics { contentDescription = description })
        }
        if (missing > 0) {
            Text(pluralStringResource(R.plurals.swap_pictures_missing, missing, missing),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }

        val allDrawn = drawn != null && drawn.size == specs.size && specs.isNotEmpty()
        PrimaryButton(stringResource(R.string.swap_pictures_share), enabled = !busy && allDrawn, onClick = {
            start {
                val approved = requireNotNull(picture).identity
                check(approved == fingerprint())
                val files = exporter.images(specs)
                try {
                    check(approved == fingerprint())
                    share(files, "image/jpeg")
                } catch (e: Throwable) { drop(files); throw e }
            }
        })
        OutlineButton(stringResource(R.string.swap_pictures_save), enabled = !busy && allDrawn, onClick = {
            start {
                val approved = requireNotNull(picture).identity
                check(approved == fingerprint())
                val files = exporter.images(specs)
                try {
                    check(approved == fingerprint())
                    val mime = if (files.size == 1) "image/jpeg" else "application/zip"
                    val name = if (files.size == 1) files.single().name else "stikling-swap-list.zip"
                    pendingIdentity = approved
                    pendingFolder = requireNotNull(files.first().parentFile).absolutePath
                    saver.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime).putExtra(Intent.EXTRA_TITLE, name))
                } catch (e: Throwable) {
                    pendingFolder = null
                    drop(files)
                    throw e
                }
            }
        })
        if (preview?.isFailure == true) {
            Text(stringResource(R.string.swap_pictures_draw_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        message?.let { Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
}
