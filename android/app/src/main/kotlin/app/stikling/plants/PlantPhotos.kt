package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.largeText
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** Where the page's photos are read, and fetched when only the small size is on the phone. */
internal class PagePhotos(private val media: MediaStore, val space: RecordSpace, private val fetchFull: suspend (String) -> Boolean) {
    private val zone = TimeZone.currentSystemDefault()

    @Composable
    fun Show(
        photo: PlantPicture, name: String, modifier: Modifier, large: Boolean = false, crop: Boolean = true,
        shape: Shape = RoundedCornerShape(8.dp),
        /** Says that it is a reference photo, which must not be read out as a photo of [name]. */
        reference: String? = null, onAspect: ((Double) -> Unit)? = null, fitted: (@Composable BoxScope.() -> Unit)? = null, open: (() -> Unit)? = null,
    ) {
        val label = stringResource(if (reference == null) R.string.plant_page_photo_open else R.string.plant_page_reference_open)
        LocalPhoto(media, space, photo.copy(description = photo.description ?: reference), name,
            if (open == null) modifier else modifier.clickable(onClickLabel = label, role = Role.Button, onClick = open),
            large, crop, shape, fetchFull, onAspect = onAspect, fitted = fitted)
    }

    /** Full-size file if already on this device, otherwise its thumbnail. Never fetch for a shelf history tile. */
    @Composable
    fun LocalTile(photo: PlantPicture, name: String, modifier: Modifier) =
        LocalPhoto(media, space, photo, name, modifier, large = true, crop = true, shape = RoundedCornerShape(8.dp))

    /** "16 June · The whole plant by the window". */
    @Composable
    fun caption(photo: PlantPicture, text: DiaryText) = listOfNotNull(
        photo.takenAt?.toLocalDateTime(zone)?.date?.let { text.fullDate(it) }, photo.description,
    ).joinToString(" · ")
}

/** The plant's photos, one at a time and as large as the page allows, starting with the cover. */
@Composable
internal fun Hero(row: List<PlantPicture>, cover: PlantPicture, name: String, text: DiaryText, photos: PagePhotos, open: (String) -> Unit) {
    val pager = rememberPagerState(row.indexOf(cover).coerceAtLeast(0)) { row.size }
    var previousCover by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(cover.id) }
    LaunchedEffect(cover.id) {
        if (cover.id != previousCover) {
            pager.scrollToPage(row.indexOf(cover).coerceAtLeast(0))
            previousCover = cover.id
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalPager(pager, pageSpacing = 8.dp, key = { row[it].id }) {
            photos.Show(row[it], name, Modifier.fillMaxWidth().aspectRatio(1.5f), large = true,
                shape = RoundedCornerShape(14.dp)) { open(row[it].id) }
        }
        // The list can be shorter for a moment after a photo is deleted
        val caption = row.getOrNull(pager.currentPage)?.let { photos.caption(it, text) }.orEmpty()
        val count = if (row.size > 1) stringResource(R.string.plant_page_photo_count, (pager.currentPage + 1).toString(), row.size.toString()) else null
        if (largeText()) Column {
            Meta(caption)
            count?.let { Meta(it) }
        } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Meta(caption, Modifier.weight(1f))
            count?.let { Meta(it) }
        }
    }
}

/** Photos of others like it, small and apart from its own. */
@Composable
internal fun ReferencePhotos(row: List<PlantPicture>, label: String, name: String, photos: PagePhotos, modifier: Modifier = Modifier, open: (String) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(label, Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (photo in row) photos.Show(photo, name, Modifier.size(56.dp), reference = label) { open(photo.id) }
        }
    }
}
