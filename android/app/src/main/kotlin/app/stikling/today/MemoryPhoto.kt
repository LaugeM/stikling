package app.stikling.today

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.sync.PhotoSize
import app.stikling.rememberPhotoCache
import kotlin.math.roundToInt

/** The same saved frame in the comparison and its export. Only read images belonging to this collection. */
@Composable
internal fun MemoryPhoto(picture: MemoryPicture, modifier: Modifier) {
    val photos = LocalRowPhotos.current
    val cache = rememberPhotoCache()
    key(photos?.space, picture.id) {
        val bitmap by produceState<ImageBitmap?>(null, photos?.revision, picture.frame) {
            if (photos != null) {
                value = cache.decodeMedia(photos.media, photos.space, picture.id, PhotoSize.Thumbnail, 384)
                    ?: cache.decodeMedia(photos.media, photos.space, picture.id, PhotoSize.Full, 384)
            }
        }
        val tile = modifier.clip(RoundedCornerShape(8.dp))
        val image = bitmap
        if (image == null) Box(tile.background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_plants), stringResource(R.string.plants_missing_photo),
                modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
        } else Canvas(tile.semantics { contentDescription = picture.alt }) {
            val scale = maxOf(size.width / image.width, size.height / image.height) * picture.frame.zoom
            val width = (scale * image.width).roundToInt()
            val height = (scale * image.height).roundToInt()
            fun offset(side: Float, full: Int, focus: Double) =
                (side / 2 - focus * full).roundToInt().coerceIn(minOf(0, side.roundToInt() - full), 0)
            drawImage(image, dstOffset = IntOffset(offset(size.width, width, picture.frame.x), offset(size.height, height, picture.frame.y)),
                dstSize = IntSize(width, height))
        }
    }
}
