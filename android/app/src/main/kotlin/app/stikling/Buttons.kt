package app.stikling

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * The app's outlined button: green text and a green edge, as on the web. Material's own has grey text and an edge that
 * can hardly be seen, so it looks as if it can't be pressed. One that deletes gives its own [color].
 */
@Composable
internal fun OutlineButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = RoundedCornerShape(10.dp),
    color: Color = MaterialTheme.colorScheme.primary, contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = OutlinedButton(
    onClick, modifier.heightIn(min = 48.dp), enabled, shape,
    colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
    border = BorderStroke(1.dp, if (enabled) color else MaterialTheme.colorScheme.outlineVariant),
    contentPadding = contentPadding, content = content,
)

@Composable
internal fun OutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    OutlineButton(onClick, modifier, enabled) { Text(text) }
