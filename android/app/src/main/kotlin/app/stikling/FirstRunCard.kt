package app.stikling

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The first-run empty state: Leaf Tint with a dashed green edge, a drawing, a heading and the
 * sentences under it. Louder than an ordinary empty state on purpose.
 */
@Composable
fun FirstRunCard(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    drawing: @Composable () -> Unit = { PlantDrawing() },
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.drawWithCache {
            val radius = CornerRadius(12.dp.toPx())
            val stroke = Stroke(
                width = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
            )
            onDrawWithContent {
                drawContent()
                drawRoundRect(colors.primary, cornerRadius = radius, style = stroke)
            }
        },
        shape = MaterialTheme.shapes.medium,
        color = colors.primaryContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            drawing()
            Text(
                title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onPrimaryContainer,
                textAlign = TextAlign.Center,
            )
            if (actions != null) actions()
        }
    }
}
