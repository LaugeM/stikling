package app.stikling.rooms

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.R

private val ButtonShape = RoundedCornerShape(10.dp)

/** A sheet from the bottom with a heading. What is in it scrolls when the text is large. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaceSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        SheetBody(title, content)
    }
}

@Composable
internal fun SheetBody(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.widthIn(max = 600.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        Text(
            title,
            Modifier.padding(bottom = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        content()
    }
}

@Composable
internal fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = ButtonShape) { Text(text) }
}

@Composable
internal fun OutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick,
        modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = ButtonShape,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.secondary),
        border = BorderStroke(1.dp, if (enabled) colors.primary else colors.outlineVariant),
    ) { Text(text) }
}

@Composable
internal fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TextButton(
        onClick,
        modifier.heightIn(min = 48.dp),
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
    ) { Text(text) }
}

/** A choice that can be picked. The tick says it too, so colour is never the only sign. */
@Composable
internal fun PickChip(text: String, picked: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    FilterChip(
        selected = picked,
        onClick = onClick,
        enabled = enabled,
        label = { Text(text, Modifier.padding(vertical = 6.dp)) },
        leadingIcon = if (picked) {
            { Icon(painterResource(R.drawable.ic_check), null) }
        } else null,
        modifier = Modifier.heightIn(min = 40.dp),
        // The picked chip in DESIGN.md: Leaf Tint, Deep Moss text and a Potting Green edge
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled, selected = picked,
            selectedBorderColor = MaterialTheme.colorScheme.primary, selectedBorderWidth = 1.dp,
        ),
    )
}

/** A line that says what happened, read out when it appears. */
@Composable
internal fun Message(text: String, error: Boolean, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

/** The small muted heading of a section. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
