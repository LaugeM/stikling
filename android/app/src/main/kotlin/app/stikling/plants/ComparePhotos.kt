package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.photos.comparison
import app.stikling.core.photos.firstPair
import app.stikling.core.plants.PlantPicture
import kotlinx.datetime.LocalDate

@Composable
internal fun ColumnScope.ComparePhotos(
    row: List<PlantPicture>, viewed: String, photos: PagePhotos, name: String, text: DiaryText, today: LocalDate,
) {
    val ordered = remember(row) { comparison(row) }
    val start = firstPair(ordered, viewed)
    if (start == null) {
        Text(stringResource(R.string.viewer_failed))
        return
    }
    var left by rememberSaveable { mutableStateOf(start.first) }
    var right by rememberSaveable { mutableStateOf(start.second) }
    var first by rememberSaveable { mutableStateOf(start.firstActive) }
    var sliding by rememberSaveable { mutableStateOf(false) }
    var split by rememberSaveable { mutableFloatStateOf(.5f) }
    val a = ordered.find { it.id == left } ?: ordered.first()
    val b = ordered.find { it.id == right } ?: ordered.last()
    val selected = if (first) a else b
    // The slider always has the older photo on the left, and the buttons follow the sides on screen
    val olderFirst = ordered.indexOf(a) <= ordered.indexOf(b)
    val sides = if (sliding && !olderFirst) listOf(false to b, true to a) else listOf(true to a, false to b)
    fun choose(id: String) {
        if (first) left = id else right = id
    }
    @Composable fun image(photo: PlantPicture, modifier: Modifier) {
        photos.Show(photo, name, modifier, large = true, crop = false, shape = RectangleShape)
    }
    fun Modifier.selectHalf(side: Boolean, photo: PlantPicture) = clickable { first = side }
        .pointerInput(side, photo.id, ordered) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { first = side; distance = 0f },
                onDragEnd = {
                    val step = when {
                        distance > 36.dp.toPx() -> -1
                        distance < -36.dp.toPx() -> 1
                        else -> 0
                    }
                    ordered.getOrNull(ordered.indexOf(photo) + step)?.let { choose(it.id) }
                },
            ) { _, delta -> distance += delta }
        }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        if (sliding) {
            val color = MaterialTheme.colorScheme.primary
            image(if (olderFirst) b else a, Modifier.fillMaxSize().drawWithContent {
                clipRect(left = size.width * split) { this@drawWithContent.drawContent() }
            })
            image(if (olderFirst) a else b, Modifier.fillMaxSize().drawWithContent {
                val x = size.width * split
                clipRect(right = x) { this@drawWithContent.drawContent() }
                drawLine(color, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 2.dp.toPx())
            })
            Box(Modifier.matchParentSize().pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    split = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            })
        } else if (maxWidth > maxHeight) Row {
            image(a, Modifier.weight(1f).fillMaxHeight().selectHalf(true, a))
            image(b, Modifier.weight(1f).fillMaxHeight().selectHalf(false, b))
        } else Column {
            image(a, Modifier.weight(1f).fillMaxWidth().selectHalf(true, a))
            image(b, Modifier.weight(1f).fillMaxWidth().selectHalf(false, b))
        }
    }
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        val slider = stringResource(R.string.viewer_slider)
        if (sliding) Slider(split, { split = it }, Modifier.semantics { contentDescription = slider })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sides.forEachIndexed { place, (side, photo) ->
                val label = photos.caption(photo, text, today)
                FilterChip(first == side, { first = side }, label = {
                    Text(stringResource(if (place == 0) R.string.viewer_first else R.string.viewer_second, label))
                })
            }
        }
        val index = ordered.indexOf(selected)
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(false, index > 0) { choose(ordered[index - 1].id) }
            LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ordered, key = { it.id }) { item ->
                    val caption = photos.caption(item, text, today)
                    photos.Show(item, name, Modifier.size(52.dp).semantics {
                        this.selected = item == selected
                        contentDescription = caption
                    }) { choose(item.id) }
                }
            }
            StepButton(true, index < ordered.lastIndex) { choose(ordered[index + 1].id) }
        }
        ViewerButton(if (sliding) R.string.viewer_side else R.string.viewer_slider) { sliding = !sliding }
    }
}
