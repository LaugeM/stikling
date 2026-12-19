package app.stikling.plants

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import kotlinx.coroutines.*

@Composable
internal fun LocalPhoto(
    media: MediaStore, space: RecordSpace, picture: PlantPicture?, name: String, modifier: Modifier,
    large: Boolean = false,
) {
    key(space, picture?.id, large) {
        val image by produceState<ImageBitmap?>(null) {
            if (picture == null) return@produceState
            value = withContext(Dispatchers.Default) {
                val first = if (large) PhotoSize.Full else PhotoSize.Thumbnail
                val other = if (large) PhotoSize.Thumbnail else PhotoSize.Full
                val limit = if (large) 1280 else 384
                media.decode(space, picture.id, first, limit) ?: media.decode(space, picture.id, other, limit)
            }
        }
        Box(modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center) {
            val photo = image
            if (photo != null) {
                Image(photo, picture?.description ?: stringResource(R.string.plants_photo, name),
                    Modifier.matchParentSize(), contentScale = if (large) ContentScale.Fit else ContentScale.Crop)
            } else {
                Icon(painterResource(R.drawable.ic_plants),
                    stringResource(if (picture == null) R.string.plants_no_photo else R.string.plants_missing_photo),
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
