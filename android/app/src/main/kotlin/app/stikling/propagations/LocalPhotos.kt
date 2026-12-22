package app.stikling.propagations

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.media.MediaStore
import app.stikling.core.propagations.BatchPhoto
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal class LocalPhotos(
    private val media: MediaStore,
    private val space: RecordSpace,
    private val zone: TimeZone,
    /** Gets the full size of a photo whose full image is missing or damaged here. */
    private val fetchFull: suspend (String) -> Boolean = { false },
) {
    private val slots = Semaphore(2)

    fun day(photo: BatchPhoto) = photo.takenAt?.toLocalDateTime(zone)?.date

    @Composable
    fun Show(photo: BatchPhoto, name: String, modifier: Modifier, thumbnail: Boolean = false) {
        key(photo.id, thumbnail) {
            var image by remember { mutableStateOf<ImageBitmap?>(null) }
            var loaded by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                image = load(photo.id, thumbnail)
                loaded = image != null
                if (!thumbnail && !media.readsPhoto(space, photo.id, PhotoSize.Full) && fetchFull(photo.id)) {
                    load(photo.id, thumbnail = false)?.let { image = it }
                }
                loaded = true
            }
            val description = photo.description ?: stringResource(R.string.prop_det_photo_of, name)
            val missing = stringResource(R.string.prop_unavailable)
            Box(modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center) {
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

    suspend fun load(id: String, thumbnail: Boolean): ImageBitmap? = slots.withPermit {
        withContext(Dispatchers.Default) {
            val first = if (thumbnail) PhotoSize.Thumbnail else PhotoSize.Full
            val limit = if (thumbnail) 256 else 1600
            decode(id, first, limit) ?: decode(id, if (thumbnail) PhotoSize.Full else PhotoSize.Thumbnail, limit)
        }
    }

    private suspend fun decode(id: String, size: PhotoSize, limit: Int): ImageBitmap? {
        val bytes = try { media.photo(space, id, size) } catch (_: IOException) { null } ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > limit) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}
