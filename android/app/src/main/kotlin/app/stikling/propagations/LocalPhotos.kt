package app.stikling.propagations

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.PhotoBitmapCache
import app.stikling.R
import app.stikling.core.media.MediaStore
import app.stikling.core.propagations.BatchPhoto
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.plants.PagePhotos
import app.stikling.rememberPhotoCache
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal class LocalPhotos(
    private val media: MediaStore,
    private val space: RecordSpace,
    private val zone: TimeZone,
    /** Gets the full size of a photo whose full image is missing or damaged here. */
    private val fetchFull: suspend (String) -> Boolean = { false },
) {
    /** For the photos that are shown as on a plant's page. */
    val pages = PagePhotos(media, space, fetchFull)

    fun day(photo: BatchPhoto) = photo.takenAt?.toLocalDateTime(zone)?.date

    @Composable
    fun Show(photo: BatchPhoto, name: String, modifier: Modifier, thumbnail: Boolean = false) {
        if (thumbnail && photo.crop != null) {
            pages.Show(app.stikling.core.plants.PlantPicture(photo.id, photo.takenAt, photo.description, photo.crop),
                name, modifier, shape = MaterialTheme.shapes.medium)
            return
        }
        val cache = rememberPhotoCache()
        key(photo.id, thumbnail) {
            BoxWithConstraints(
                modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                val targetPx = maxOf(
                    if (constraints.hasBoundedWidth) constraints.maxWidth else 0,
                    if (constraints.hasBoundedHeight) constraints.maxHeight else 0,
                )
                val maxPx = PhotoBitmapCache.bucketPx(targetPx, if (thumbnail) 256 else 1600)
                val fullKey = if (!thumbnail) cache.fileKey(media, space, photo.id, PhotoSize.Full, maxPx) else null
                val fullCached = fullKey?.let(cache::get)
                val thumbKey = cache.fileKey(media, space, photo.id, PhotoSize.Thumbnail, maxPx)
                val thumbCached = thumbKey?.let(cache::get)
                val fallbackFullKey = if (thumbnail && thumbKey == null) {
                    cache.fileKey(media, space, photo.id, PhotoSize.Full, maxPx)
                } else {
                    null
                }
                val fallbackFullCached = fallbackFullKey?.let(cache::get)
                val initial = if (thumbnail) thumbCached ?: fallbackFullCached else fullCached ?: thumbCached
                val ready = if (thumbnail) initial != null else fullCached != null
                val fileStamp = if (thumbnail) thumbKey to fallbackFullKey else fullKey to thumbKey

                var image by remember(photo.id, thumbnail, maxPx, fileStamp) { mutableStateOf(initial) }
                var loaded by remember(photo.id, thumbnail, maxPx, fileStamp) { mutableStateOf(ready) }
                LaunchedEffect(photo.id, thumbnail, maxPx, fileStamp) {
                    if (ready) {
                        image = initial
                        loaded = true
                        return@LaunchedEffect
                    }
                    image = load(photo.id, thumbnail, maxPx, cache)
                    loaded = image != null
                    if (!thumbnail && !media.readsPhoto(space, photo.id, PhotoSize.Full) && fetchFull(photo.id)) {
                        load(photo.id, thumbnail = false, maxPx = maxPx, cache = cache)?.let { image = it }
                    }
                    loaded = true
                }
                val description = photo.description ?: stringResource(R.string.prop_det_photo_of, name)
                val missing = stringResource(R.string.prop_unavailable)
                val bitmap = image
                when {
                    bitmap != null -> Image(bitmap, description, Modifier.fillMaxSize(),
                        contentScale = if (thumbnail) ContentScale.Crop else ContentScale.Fit)
                    loaded && !thumbnail -> Text(missing, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                    loaded -> Icon(painterResource(R.drawable.ic_propagate), missing,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
    }

    suspend fun load(
        id: String,
        thumbnail: Boolean,
        maxPx: Int = if (thumbnail) 256 else 1600,
        cache: PhotoBitmapCache = PhotoBitmapCache.fallback,
    ): ImageBitmap? {
        val first = if (thumbnail) PhotoSize.Thumbnail else PhotoSize.Full
        val second = if (thumbnail) PhotoSize.Full else PhotoSize.Thumbnail
        return cache.decodeMedia(media, space, id, first, maxPx)
            ?: cache.decodeMedia(media, space, id, second, maxPx)
    }
}
