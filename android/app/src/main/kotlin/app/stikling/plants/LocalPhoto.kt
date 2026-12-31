package app.stikling.plants

import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.PhotoBitmapCache
import app.stikling.R
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.rememberPhotoCache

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
    /** Recheck local files after sync while keeping the current image visible. */
    revision: Long = 0,
    /** Shown in place of the default icon while there is no image. */
    instead: (@Composable () -> Unit)? = null,
    fitted: (@Composable BoxScope.() -> Unit)? = null,
    onAspect: ((Double) -> Unit)? = null,
    /** Drawn on top of the image once it is there. */
    over: (@Composable BoxScope.() -> Unit)? = null,
) {
    val cache = rememberPhotoCache()
    key(space, picture?.id, large) {
        BoxWithConstraints(modifier.clip(shape), propagateMinConstraints = true) {
            // Today's tiles can grow to fit a day count. Their maximum width is the whole row.
            val targetPx = if (instead != null) maxOf(constraints.minWidth, constraints.minHeight) else maxOf(
                if (constraints.hasBoundedWidth) constraints.maxWidth else 0,
                if (constraints.hasBoundedHeight) constraints.maxHeight else 0,
            )
            val maxPx = PhotoBitmapCache.bucketPx(targetPx, if (large) 1280 else 384)
            val fullKey = if (picture != null && large) cache.fileKey(media, space, picture.id, PhotoSize.Full, maxPx) else null
            val fullCached = fullKey?.let(cache::get)
            val thumbKey = if (picture != null) cache.fileKey(media, space, picture.id, PhotoSize.Thumbnail, maxPx) else null
            val thumbCached = thumbKey?.let(cache::get)
            val fallbackFullKey = if (picture != null && !large && thumbKey == null) {
                cache.fileKey(media, space, picture.id, PhotoSize.Full, maxPx)
            } else {
                null
            }
            val fallbackFullCached = fallbackFullKey?.let(cache::get)
            val initial = if (large) fullCached ?: thumbCached else thumbCached ?: fallbackFullCached
            val ready = if (large) fullCached != null else initial != null
            val fileStamp = if (large) fullKey to thumbKey else thumbKey to fallbackFullKey
            val image by produceState(initial, space, picture?.id, large, maxPx, fileStamp, revision) {
                if (picture == null) {
                    value = null
                    return@produceState
                }
                if (ready) {
                    value = initial
                    return@produceState
                }
                if (initial != null) value = initial
                suspend fun read(size: PhotoSize) = cache.decodeMedia(media, space, picture.id, size, maxPx)
                if (!large) {
                    value = read(PhotoSize.Thumbnail) ?: read(PhotoSize.Full)
                    return@produceState
                }
                val full = read(PhotoSize.Full)
                if (full != null) {
                    value = full
                    return@produceState
                }
                if (value == null) value = read(PhotoSize.Thumbnail)
                if (fetchFull(picture.id)) read(PhotoSize.Full)?.let { value = it }
            }
            // A whole photo rarely has the shape of its space, so what is left over stays the colour of the page
            val photo = image
            val behind = if (photo == null) instead == null else crop
            val background = if (behind) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            Box(Modifier.background(background), contentAlignment = Alignment.Center) {
                if (photo != null) {
                    if (onAspect != null) androidx.compose.runtime.SideEffect { onAspect(photo.width.toDouble() / photo.height) }
                    val named = if (inRow) null else stringResource(R.string.plants_photo, name)
                    val frame = picture?.crop.takeIf { crop }
                    val label = picture?.description ?: named
                    if (frame == null) {
                        Image(photo, label, Modifier.matchParentSize(),
                            contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
                    } else {
                        Canvas(Modifier.matchParentSize().semantics { if (label != null) contentDescription = label }) {
                            val scale = maxOf(size.width / photo.width, size.height / photo.height) * frame.zoom
                            val w = (photo.width * scale).roundToInt().coerceAtLeast(size.width.toInt())
                            val h = (photo.height * scale).roundToInt().coerceAtLeast(size.height.toInt())
                            fun offset(side: Float, pixels: Int, centre: Double) =
                                (side / 2 - pixels * centre).roundToInt().coerceIn(side.toInt() - pixels, 0)
                            drawImage(photo, dstOffset = IntOffset(offset(size.width, w, frame.x), offset(size.height, h, frame.y)),
                                dstSize = IntSize(w, h))
                        }
                    }
                    if (fitted != null) Box(Modifier.aspectRatio(photo.width.toFloat() / photo.height), content = fitted)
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
}
