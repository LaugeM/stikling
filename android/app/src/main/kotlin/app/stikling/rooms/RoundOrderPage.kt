package app.stikling.rooms

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.rooms.RoomPageView
import app.stikling.core.rooms.RoundOrders
import app.stikling.core.edits.EditUnit
import app.stikling.edits.EditWords
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt
import app.stikling.today.SubjectNames

/** A plant or propagation in the walking order of a room. */
internal data class OrderRow(
    val id: String,
    val name: SubjectNames.Name,
    val spot: String?,
    val propagation: Boolean,
    val placeId: String?,
)

/**
 * The rows in the order the round uses: the usual one, which is the order of the room's page with plants first, then
 * the room's own on top of it, and then [draft], what has been moved here and not saved yet.
 */
internal fun orderRows(view: RoomPageView, draft: List<String>?, names: SubjectNames): List<OrderRow> {
    val usual = view.plants.map {
        OrderRow(it.plant.id, names.plant(it.plant), it.spotName, false, it.plant.placeId)
    } + view.propagations.map {
        OrderRow(it.propagation.id, names.propagation(it.propagation), it.spotName, true, it.propagation.placeId)
    }
    val saved = view.place.roundOrder.orEmpty()
    val kept = if (saved.isEmpty()) usual else RoundOrders.apply(usual, saved, { it.id }, { it.placeId })
    return if (draft == null) kept else RoundOrders.apply(kept, draft, { it.id }, { it.placeId })
}

internal class OrderActions(
    val onMove: (from: Int, to: Int) -> Unit,
    val onSave: () -> Unit,
    val onUsual: () -> Unit,
    val onCancel: () -> Unit,
)

/** The order for going round a room, moved with the arrows. */
internal fun LazyListScope.orderPage(
    view: RoomPageView,
    rows: List<OrderRow>,
    changed: Boolean,
    message: Pair<String, Boolean>?,
    busy: Boolean,
    question: FormQuestion,
    actions: OrderActions,
) {
    item(key = "order-heading") {
        Text(
            stringResource(R.string.rooms_order),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
    item(key = "order-intro") {
        Hint(
            if (rows.isEmpty()) stringResource(R.string.rooms_order_empty)
            else stringResource(R.string.rooms_walking_intro, view.name),
            Modifier.padding(bottom = 8.dp),
        )
    }
    if (rows.isEmpty()) item(key = "order-empty-hint") { Hint(stringResource(R.string.rooms_walking_empty_hint)) }
    itemsIndexed(rows, key = { _, row -> "order:${row.id}" }) { index, row ->
        OrderLine(row, first = index == 0, last = index == rows.lastIndex, busy = busy) { step ->
            val dest = (index + step).coerceIn(0,rows.lastIndex)
            if (dest != index) actions.onMove(index, dest)
        }
    }
    item(key = "order-actions") {
        Column {
            message?.let { Message(it.first, error = it.second) }
            val heading = stringResource(R.string.rooms_order)
            val usual = stringResource(R.string.rooms_order_usual)
            NewerVersion(question, object : EditWords {
                override fun heading(unit: EditUnit) = heading
                override fun value(unit: EditUnit, values: JsonObject): String {
                    val ids = values["roundOrder"] as? JsonArray ?: return usual
                    return ids.mapNotNull { item -> rows.find { it.id == (item as? JsonPrimitive)?.content }?.name?.text }.joinToString(", ")
                }
                override fun reason(reason: Any) = reason.toString()
            }, enabled = !busy, onBringBack = {}, onLeave = actions.onCancel)
            FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rows.isNotEmpty()) {
                    MainButton(stringResource(R.string.rooms_save), actions.onSave, enabled = !busy && changed)
                    if (view.place.roundOrder != null) {
                        OutlineButton(stringResource(R.string.rooms_order_usual), actions.onUsual, enabled = !busy)
                    }
                }
                // With nothing left to save there is nothing to cancel either
                LinkButton(if (rows.isEmpty()) view.name else stringResource(R.string.rooms_cancel), actions.onCancel, enabled = !busy)
            }
        }
    }
}

@Composable
private fun OrderLine(row: OrderRow, first: Boolean, last: Boolean, busy: Boolean, move: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .heightIn(min = 56.dp)
            .padding(start = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val moveNow by rememberUpdatedState(move)
        // The tall handle alone consumes vertical drags; the rest of the row still scrolls. Its two worded
        // arrow buttons provide exactly the same ordering without a drag, including with a screen reader.
        val dots = colors.onSurfaceVariant
        Canvas(Modifier.size(28.dp, 52.dp).pointerInput(row.id, busy) {
            if (busy) return@pointerInput
            var delta = 0f
            detectVerticalDragGestures(onDragStart = { delta = 0f }, onDragCancel = { delta = 0f },
                onDragEnd = { val steps = (delta / size.height.coerceAtLeast(1)).roundToInt(); if (steps != 0) moveNow(steps) }
            ) { change, amount -> change.consume(); delta += amount }
        }) {
            for (dx in listOf(-3,3)) for (dy in listOf(-6,0,6))
                drawCircle(dots, 1.4.dp.toPx(), Offset(center.x + dx.dp.toPx(), center.y + dy.dp.toPx()))
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp).semantics(mergeDescendants = true) { }) {
            Text(
                row.name.text,
                style = if (row.name.italic) {
                    // Bricolage has no italic, so a botanical name is set in the system font
                    MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                    )
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = colors.onSurface,
                // Important names remain readable at large font scale; the row grows with them.
            )
            val meta = when {
                !row.propagation -> row.spot
                row.spot == null -> stringResource(R.string.rooms_order_propagation)
                else -> stringResource(R.string.rooms_order_propagation_in, row.spot)
            }
            meta?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        IconButton(onClick = { move(-1) }, enabled = !busy && !first) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                stringResource(R.string.rooms_order_up, row.name.text),
                Modifier.rotate(270f),
            )
        }
        IconButton(onClick = { move(1) }, enabled = !busy && !last) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                stringResource(R.string.rooms_order_down, row.name.text),
                Modifier.rotate(90f),
            )
        }
    }
}
