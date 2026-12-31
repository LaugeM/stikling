package app.stikling.plants

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.photos.*
import app.stikling.core.plants.PlantPicture
import app.stikling.core.timeline.*
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

@Composable
private fun Position(label: Int, value: Double, range: ClosedFloatingPointRange<Float> = 0f..1f, change: (Double) -> Unit) {
    val name = stringResource(label)
    Text(name)
    Slider(value.toFloat(), { change(it.toDouble()) }, Modifier.semantics { contentDescription = name }, valueRange = range)
}

@Composable
internal fun ColumnScope.FramePhoto(
    photo: PlantPicture, name: String, photos: PagePhotos, initial: Crop, aspect: Double?,
    enabled: Boolean, confirm: Int, save: (Crop) -> Unit,
) {
    var x by rememberSaveable { mutableDoubleStateOf(initial.x) }
    var y by rememberSaveable { mutableDoubleStateOf(initial.y) }
    var zoom by rememberSaveable { mutableDoubleStateOf(initial.zoom) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var decodedAspect by remember(photo.id) { mutableStateOf<Double?>(null) }
    val ratio = aspect ?: decodedAspect
    fun move(next: Crop, pan: Offset = Offset.Zero) {
        val frame = next.moved(box.width, box.height, ratio, pan.x.toDouble(), pan.y.toDouble())
        x = frame.x
        y = frame.y
        zoom = frame.zoom
    }
    LaunchedEffect(box, ratio) {
        if (ratio != null) move(Crop(x, y, zoom))
    }
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        photos.Show(photo.copy(crop = Crop(x, y, zoom)), name, Modifier.aspectRatio(1.5f)
            .onSizeChanged { box = it }.pointerInput(photo.id, ratio) {
                detectTransformGestures { _, pan, scale, _ ->
                    move(Crop(x, y, (zoom * scale).coerceIn(1.0, 4.0)), pan)
                }
            }, large = true, onAspect = { decodedAspect = it })
    }
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(16.dp)) {
        FlowRow {
            Button({ save(Crop.from(x, y, zoom)) }, enabled = enabled) { Text(stringResource(confirm)) }
            ViewerButton(R.string.viewer_centre) { x = .5; y = .5; zoom = 1.0 }
        }
        Position(R.string.viewer_zoom, zoom, 1f..4f) { move(Crop(x, y, it)) }
        Position(R.string.viewer_horizontal, x) { move(Crop(it, y, zoom)) }
        Position(R.string.viewer_vertical, y) { move(Crop(x, it, zoom)) }
    }
}

@Composable
private fun shapeName(shape: HistoryMarkupShape) = stringResource(
    if (shape == HistoryMarkupShape.Circle) R.string.viewer_circle else R.string.viewer_arrow)

@Composable
internal fun BoxScope.MarkLayer(marks: List<PhotoMark>) {
    for (mark in marks) {
        val p = mark.points
        val title = listOfNotNull(shapeName(mark.shape), mark.label).joinToString(", ")
        Canvas(Modifier.matchParentSize().semantics { contentDescription = title }) {
            val a = Offset((size.width * p.x1).toFloat(), (size.height * p.y1).toFloat())
            val b = Offset((size.width * p.x2).toFloat(), (size.height * p.y2).toFloat())
            val length = (b - a).getDistance().coerceAtLeast(1f)
            for (color in listOf(Color.Black, Color.White)) {
                val stroke = if (color == Color.Black) 5.dp.toPx() else 2.dp.toPx()
                if (mark.shape == HistoryMarkupShape.Circle) drawCircle(color, length, a, style = Stroke(stroke))
                else {
                    val head = p.arrowHead(size.width.toDouble(), size.height.toDouble(), 16.dp.toPx().toDouble())
                    fun ImagePoint.offset() = Offset(x.toFloat(), y.toFloat())
                    drawLine(color, b, head.tip.offset(), stroke)
                    drawLine(color, head.wingA.offset(), head.tip.offset(), stroke)
                    drawLine(color, head.wingB.offset(), head.tip.offset(), stroke)
                }
            }
        }
        mark.label?.let { label ->
            BoxWithConstraints(Modifier.matchParentSize()) {
                val w = constraints.maxWidth
                val h = constraints.maxHeight
                val arrow = mark.shape == HistoryMarkupShape.Arrow
                Text(label, Modifier.offset { IntOffset((w * (if (arrow) p.x2 else p.x1)).roundToInt().coerceAtMost(w / 2),
                    (h * (if (arrow) p.y2 else p.y1)).roundToInt().coerceAtMost(h * 3 / 4)) }
                    .widthIn(max = maxWidth / 2).background(Color.Black.copy(alpha = .7f)).padding(3.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun ColumnScope.MarkPhoto(
    photo: PlantPicture, name: String, photos: PagePhotos, marks: List<PhotoMark>, enabled: Boolean, confirm: Int,
    resetConflict: () -> Unit, removing: Boolean, save: (PhotoAction, String) -> Unit,
) {
    var shape by rememberSaveable { mutableStateOf(HistoryMarkupShape.Circle) }
    var selected by rememberSaveable { mutableStateOf("") }
    // This id crosses recreation with the draft, even if its first save never returned to the viewer.
    var drawingId by rememberSaveable { mutableStateOf(Uuid.random().toString()) }
    var version by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    var x1 by rememberSaveable { mutableDoubleStateOf(.5) }
    var y1 by rememberSaveable { mutableDoubleStateOf(.5) }
    var x2 by rememberSaveable { mutableDoubleStateOf(.65) }
    var y2 by rememberSaveable { mutableDoubleStateOf(.5) }
    // Something was typed or moved since this mark was chosen, and would be lost by choosing another
    var touched by rememberSaveable { mutableStateOf(false) }
    fun select(mark: PhotoMark) {
        touched = false
        resetConflict()
        if (mark.id.isEmpty()) drawingId = Uuid.random().toString()
        shape = mark.shape
        selected = mark.id
        version = mark.version
        label = mark.label.orEmpty()
        x1 = mark.points.x1; x2 = mark.points.x2
        y1 = mark.points.y1; y2 = mark.points.y2
    }
    val gone = selected.isNotEmpty() && marks.none { it.id == selected }
    val points = MarkPoints(x1, y1, x2, y2)
    val draft = PhotoMark(selected, shape, points, label.ifBlank { null }, version)
    photos.Show(photo, name, Modifier.fillMaxWidth().weight(1f), large = true, crop = false, fitted = {
        MarkLayer(marks.filterNot { it.id == selected } + draft)
        Canvas(Modifier.matchParentSize()) {
            for ((x, y) in listOf(x1 to y1, x2 to y2)) {
                val centre = Offset((size.width * x).toFloat(), (size.height * y).toFloat())
                drawCircle(Color.Black, 7.dp.toPx(), centre)
                drawCircle(Color.White, 5.dp.toPx(), centre)
            }
        }
        fun move(dx: Double, dy: Double) {
            val horizontal = dx.coerceIn(-minOf(x1, x2), 1 - maxOf(x1, x2))
            val vertical = dy.coerceIn(-minOf(y1, y2), 1 - maxOf(y1, y2))
            x1 += horizontal; x2 += horizontal
            y1 += vertical; y2 += vertical
            touched = true
        }
        Box(Modifier.matchParentSize().pointerInput(selected) {
            detectTapGestures { move(it.x / size.width - x1, it.y / size.height - y1) }
        }.pointerInput(selected) {
            var drag = 0
            detectDragGestures(onDragStart = { start ->
                touched = true
                val a = Offset((size.width * x1).toFloat(), (size.height * y1).toFloat())
                val b = Offset((size.width * x2).toFloat(), (size.height * y2).toFloat())
                val radius = 20.dp.toPx()
                drag = when {
                    (start - a).getDistance() <= radius -> 1
                    (start - b).getDistance() <= radius -> 2
                    selected.isNotEmpty() -> 3
                    else -> {
                        x1 = (start.x / size.width).toDouble().coerceIn(0.0, 1.0)
                        y1 = (start.y / size.height).toDouble().coerceIn(0.0, 1.0)
                        2
                    }
                }
            }) { change, delta ->
                val x = (change.position.x / size.width).toDouble().coerceIn(0.0, 1.0)
                val y = (change.position.y / size.height).toDouble().coerceIn(0.0, 1.0)
                when (drag) {
                    1 -> { x1 = x; y1 = y }
                    2 -> { x2 = x; y2 = y }
                    else -> move(delta.x.toDouble() / size.width, delta.y.toDouble() / size.height)
                }
            }
        })
    })
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in HistoryMarkupShape.entries) {
                FilterChip(selected.isEmpty() && shape == option, {
                    if (selected.isNotEmpty()) select(draft.copy(id = "", shape = option, label = null, version = ""))
                    else if (shape != option) {
                        // Another shape for the same drawing keeps its place and text, and its id if a save was interrupted
                        resetConflict()
                        shape = option
                    }
                }, enabled = selected.isEmpty() || !touched, label = { Text(shapeName(option)) })
            }
            marks.forEachIndexed { index, mark ->
                FilterChip(selected == mark.id, { if (!touched) select(mark) }, enabled = selected == mark.id || !touched, label = {
                    Text(mark.label ?: "${shapeName(mark.shape)} ${index + 1}")
                })
            }
        }
        Text(stringResource(if (gone) R.string.viewer_newer else R.string.viewer_draw))
        if (touched && marks.isNotEmpty()) Text(stringResource(R.string.viewer_mark_first))
        OutlinedTextField(label, { label = it.take(40); touched = true }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.viewer_label)) })
        FlowRow {
            Button({
                val action = if (selected.isEmpty()) PhotoAction.Draw(shape, points, label, drawingId)
                    else PhotoAction.Adjust(selected, points, label)
                save(action, version)
            }, enabled = enabled && !gone && points.drawable(shape)) { Text(stringResource(if (removing) R.string.viewer_save else confirm)) }
            if (selected.isNotEmpty()) ViewerButton(if (removing) confirm else R.string.viewer_remove_mark, enabled && !gone) {
                save(PhotoAction.Adjust(selected, null, null), version)
            }
            if (touched) ViewerButton(R.string.viewer_cancel, enabled) {
                select(marks.find { it.id == selected } ?: PhotoMark("", shape, MarkPoints(.5, .5, .65, .5), null, ""))
            }
        }
        Position(R.string.viewer_start_x, x1) { x1 = it; touched = true }
        Position(R.string.viewer_start_y, y1) { y1 = it; touched = true }
        Position(R.string.viewer_end_x, x2) { x2 = it; touched = true }
        Position(R.string.viewer_end_y, y2) { y2 = it; touched = true }
    }
}
