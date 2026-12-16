package app.stikling

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// The first-run illustrations from the web app, in the same 64 by 64 view box.
private val pot = PathParser().parsePathString("M18 36h28v6H18Z M21 42h22l-3 16H24Z").toPath()
private val plant = PathParser().parsePathString(
    "M32 36V18 M32 28c0-8-6-13-14-13 0 8 6 13 14 13Z M32 23c0-7 6-11 13-11 0 7-6 11-13 11Z",
).toPath()
private val glass = PathParser().parsePathString("M21 26h22v26a6 6 0 0 1-6 6H27a6 6 0 0 1-6-6Z").toPath()
private val cutting = PathParser().parsePathString(
    "M32 53V14 M32 25c0-7-5-11-12-11 0 7 5 11 12 11Z M32 20c0-6 5-10 12-10 0 6-5 10-12 10Z " +
        "M32 53c-2 0-5-1-6-3M32 53c2 0 5-1 6-3M32 49c-2 0-4-1-5-2M32 49c2 0 4-1 5-2",
).toPath()
private val line = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)

@Composable
fun PlantDrawing() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(88.dp)) {
        scale(size.width / 64f, pivot = Offset.Zero) {
            drawPath(pot, colors.tertiary, style = line)
            drawPath(plant, colors.primary, style = line)
        }
    }
}

@Composable
fun CuttingDrawing() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(88.dp)) {
        scale(size.width / 64f, pivot = Offset.Zero) {
            drawPath(glass, colors.onPrimaryContainer, style = line)
            drawLine(colors.onPrimaryContainer, Offset(21f, 37f), Offset(43f, 37f), 2f, alpha = 0.45f)
            drawPath(cutting, colors.primary, style = line)
        }
    }
}
