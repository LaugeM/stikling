package app.stikling.plants

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import kotlinx.coroutines.*

@Composable
internal fun LocalPhoto(
    media: MediaStore, space: RecordSpace, picture: PlantPicture?, name: String, modifier: Modifier,
    large: Boolean = false,
    /** Fills the space instead of showing the whole photo. */
    crop: Boolean = !large,
    shape: Shape = MaterialTheme.shapes.medium,
    /** Gets the full size of a large photo that only has its thumbnail here. */
    fetchFull: suspend (String) -> Boolean = { false },
    /** In a list the name is right beside the photo, so a screen reader only hears what the photo adds. */
    inRow: Boolean = false,
    /** A new one reads the photo again, and what is shown stays until it has. */
    revision: Long = 0,
    /** Shown while there is no image, in place of the icon and its background. */
    instead: (@Composable () -> Unit)? = null,
    /** Drawn on top of the image once it is there. */
    over: (@Composable BoxScope.() -> Unit)? = null,
) {
    key(space, picture?.id, large) {
        val image by produceState<ImageBitmap?>(null, revision) {
            if (picture == null) return@produceState
            suspend fun read(size: PhotoSize) = withContext(Dispatchers.Default) {
                media.decode(space, picture.id, size, if (large) 1280 else 384)
            }
            if (!large) {
                value = read(PhotoSize.Thumbnail) ?: read(PhotoSize.Full)
                return@produceState
            }
            value = read(PhotoSize.Full)
            if (value != null) return@produceState
            value = read(PhotoSize.Thumbnail)
            if (fetchFull(picture.id)) read(PhotoSize.Full)?.let { value = it }
        }
        // A whole photo rarely has the shape of its space, so what is left over stays the colour of the page
        val behind = if (image == null && instead != null || image != null && !crop) Color.Transparent
            else MaterialTheme.colorScheme.primaryContainer
        Box(modifier.clip(shape).background(behind),
            contentAlignment = Alignment.Center) {
            val photo = image
            if (photo != null) {
                val named = if (inRow) null else stringResource(R.string.plants_photo, name)
                Image(photo, picture?.description ?: named,
                    Modifier.matchParentSize(), contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
                over?.invoke(this)
            } else if (instead != null) {
                instead()
            } else {
                Icon(painterResource(R.drawable.ic_plants),
                    if (picture != null) {
                        stringResource(R.string.plants_missing_photo)
                    } else if (inRow) {
                        null
                    } else {
                        stringResource(R.string.plants_no_photo)
                    },
                    Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private suspend fun MediaStore.decode(space: RecordSpace, id: String, size: PhotoSize, limit: Int): ImageBitmap? {
    try {
        val bytes = photo(space, id, size) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val side = maxOf(options.outWidth, options.outHeight)
        if (side <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (side / options.inSampleSize > limit) options.inSampleSize *= 2
        currentCoroutineContext().ensureActive()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    }
}
