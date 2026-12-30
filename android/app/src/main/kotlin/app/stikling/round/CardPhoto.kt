package app.stikling.round

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import app.stikling.StiklingApplication
import app.stikling.core.photos.photoCrop
import app.stikling.core.storage.RecordKey
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.PlantPicture
import app.stikling.largeText
import app.stikling.plants.PagePhotos

/** Draws one photo by its id, with the name of what it shows. */
internal typealias ShowPhoto = @Composable (id: String, name: String, modifier: Modifier) -> Unit

internal fun PagePhotos.onCards(): ShowPhoto = { id, name, modifier ->
    val app = LocalContext.current.applicationContext as? StiklingApplication
    val revision = app?.collectionView?.collectAsStateWithLifecycle()?.value?.revision
    val picture = produceState(PlantPicture(id, null, null), id, space, revision) {
        if (app == null) return@produceState
        try {
            val row = app.records.open().find(RecordKey(space, "photos", id))
            value = PlantPicture(id, null, null, row?.data?.photoCrop())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = PlantPicture(id, null, null)
        }
    }
    Show(picture.value.takeIf { it.id == id } ?: PlantPicture(id, null, null), name, modifier, large = true, shape = RectangleShape)
}

/**
 * The top of a card: the photo the plant or cutting is shown by, or a low band with a drawing when it has none. The
 * space is set before the image is read, so an image that is slow or missing never moves the buttons under it.
 */
@Composable
internal fun CardPhoto(photoId: String?, name: String, isPropagation: Boolean, show: ShowPhoto) {
    val colors = MaterialTheme.colorScheme
    if (photoId == null) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 112.dp)
                .background(if (isPropagation) colors.primaryContainer else colors.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (isPropagation) R.drawable.ic_propagate else R.drawable.ic_sprout),
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = if (isPropagation) colors.primary else colors.tertiary,
            )
        }
        return
    }
    // As on the web: 4 by 3, but never so high that the answers are far down the screen
    val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val most = screen * if (largeText()) 0.26f else 0.34f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        show(photoId, name, Modifier.fillMaxWidth().height(minOf(maxWidth * 3 / 4, most)))
    }
}
