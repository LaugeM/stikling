package app.stikling.rooms

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.displayFormats
import app.stikling.core.lights.RoomCondition
import app.stikling.core.lights.RoomMeasure
import app.stikling.core.lights.label
import app.stikling.readings.guessText
import app.stikling.settings.LocalUnits
import java.util.Locale
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import app.stikling.core.edits.EditUnit
import app.stikling.core.rooms.LightChecks
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.RoomPageView
import app.stikling.core.rooms.WindowDirection
import app.stikling.edits.EditWords
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The note of a room or spot while it is shown and edited. */
internal class NoteState(
    /** What is in the box, or null when the note isn't being edited. */
    val draft: String?,
    val onDraft: (String?) -> Unit,
    val onSave: () -> Unit,
    /** What is asked before the note can be saved. */
    val question: FormQuestion,
    /** The place had spots when the note was opened. */
    val hadSpots: Boolean = false,
)

/** What the question about a newer version calls the one thing a form here has in it. */
internal class PlaceWords(private val heading: String) : EditWords {
    override fun heading(unit: EditUnit) = heading
    override fun value(unit: EditUnit, values: JsonObject) = (values[unit.fields.first()] as? JsonPrimitive)?.contentOrNull

    // Every version can be saved, so there is never one to give
    override fun reason(reason: Any) = reason.toString()
}

/** What doesn't come back with a deleted room. */
@Composable
internal fun goneSpots(view: RoomPageView, had: Boolean) =
    if (view.spots.isEmpty() && !had) null else stringResource(R.string.newer_gone_spots)

/** What can be done with the setup of a place. Null on the whole when the person may only look. */
internal class AboutActions(
    val onWindow: (WindowDirection, Boolean) -> Unit,
    val onLightCheck: () -> Unit,
    val onOutdoors: (Boolean) -> Unit,
    val onFrostFree: (Boolean) -> Unit,
)

/** The setup of the place folds away into one row, so the plants come first. */
@Composable
internal fun AboutRow(view: RoomPageView, open: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val state = stringResource(if (open) R.string.rooms_open else R.string.rooms_closed)
    Row(
        Modifier.fillMaxWidth()
            .padding(top = 14.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics(mergeDescendants = true) { stateDescription = state }
            .heightIn(min = 56.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(if (view.room == null) R.string.rooms_about_room else R.string.rooms_about_spot),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
            Text(aboutLine(view), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            null,
            Modifier.padding(start = 8.dp).rotate(if (open) 270f else 90f),
            tint = colors.onSurfaceVariant,
        )
    }
}

/** "Note, light, windows", or every part while none of them is set. */
@Composable
private fun aboutLine(view: RoomPageView): String {
    val parts = buildList {
        if (!view.details.notes.isNullOrBlank()) add(stringResource(R.string.rooms_note))
        if (LightChecks.of(view.details, view.roomDetails) != null) add(stringResource(R.string.rooms_part_light))
        if (windowsOf(view).first.isNotEmpty()) add(stringResource(R.string.rooms_windows))
        if (view.hasGrowLights) add(stringResource(R.string.rooms_summary_light))
        if (view.roomIsOutdoors || view.place.outdoors) add(stringResource(R.string.rooms_outdoors))
    }
    return if (parts.isEmpty()) stringResource(R.string.rooms_summary_empty) else
        (parts.take(1) + parts.drop(1).map { it.replaceFirstChar(Char::lowercaseChar) }).joinToString(", ")
}

/** A place's own windows, or its room's when it has none. The flag says that they are the room's. */
private fun windowsOf(view: RoomPageView): Pair<List<WindowDirection>, Boolean> {
    if (view.details.windows.isNotEmpty()) return view.details.windows to false
    val theirs = view.roomDetails?.windows.orEmpty()
    return if (view.place.roomId != null && theirs.isNotEmpty()) theirs to true else emptyList<WindowDirection>() to false
}

/** "South and west windows", in the order north, east, south, west, roof. */
@Composable
internal fun windowsLine(windows: List<WindowDirection>): String {
    val resources = LocalResources.current
    val names = windows.distinct().sorted().map { stringResource(windowName(it)) }.map { it.lowercase() }
    var list = if (names.size == 1) names[0] else
        stringResource(R.string.rooms_list_and, names.dropLast(1).joinToString(", "), names.last())
    // English starts the line with a capital letter, Danish with the word for windows
    if (resources.getBoolean(R.bool.rooms_windows_capital)) list = list.replaceFirstChar(Char::uppercaseChar)
    return resources.getQuantityString(R.plurals.rooms_windows_list, names.size, list)
}

private fun windowName(direction: WindowDirection) = when (direction) {
    WindowDirection.North -> R.string.rooms_window_north
    WindowDirection.East -> R.string.rooms_window_east
    WindowDirection.South -> R.string.rooms_window_south
    WindowDirection.West -> R.string.rooms_window_west
    WindowDirection.Roof -> R.string.rooms_window_roof
}

@Composable
internal fun AboutContent(
    view: RoomPageView,
    note: NoteState,
    actions: AboutActions?,
    message: String?,
    busy: Boolean,
    openPage: ((String) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        NoteSection(view, note, editable = actions != null, busy = busy)
        message?.let { Message(it, error = true) }
        view.climate?.let { climate ->
            LatestConditions(view.place.name, climate.latest)
            RoomCurve(view.place.id, view.place.name, climate.curves, if (actions != null && openPage != null)
                { reading -> openPage("readings:${view.place.id}/$reading") } else null)
        }
        if (actions != null && openPage != null)
            LinkButton(stringResource(R.string.room_readings_reading_add), { openPage("readings:${view.place.id}/new") })
        WindowsSection(view, actions, busy)
        LightSection(view, actions, busy)
        if (openPage != null) {
            ToolRows(view, openPage)
        }
        Switches(view, actions, busy)
    }
}

/** One tile per measure, or just the web's hint when nothing at all was read. */
@Composable
private fun LatestConditions(place: String, conditions: Map<RoomMeasure, RoomCondition>) {
    SectionLabel(stringResource(R.string.rooms_light_and_climate))
    if (conditions.isEmpty()) {
        Hint(stringResource(R.string.room_readings_readings_hint, place))
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 354.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (measure in RoomMeasure.entries) ConditionTile(measure, conditions[measure], Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (measure in RoomMeasure.entries) ConditionTile(measure, conditions[measure], Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ConditionTile(measure: RoomMeasure, condition: RoomCondition?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier.background(colors.surface, shape).border(1.dp, colors.outlineVariant, shape)
            .semantics(mergeDescendants = true) { }.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(when (measure) {
            RoomMeasure.Light -> R.string.r7_readinglight
            RoomMeasure.Temperature -> R.string.r7_readingtemperature
            RoomMeasure.Humidity -> R.string.r7_readinghumidity
        }), style = MaterialTheme.typography.labelLarge)
        if (condition == null) {
            Hint(stringResource(R.string.rooms_no_reading))
        } else {
            val language = stringResource(R.string.today_language)
            val units = LocalUnits.current.copy(danish = language == "da")
            val row = condition.row
            Text(row.values.label(measure, units).orEmpty(), style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
            val formats = displayFormats
            val pattern = stringResource(R.string.week_screen_short_day)
            val formatter = remember(language, formats, pattern) { formats.date(pattern, Locale.forLanguageTag(language)) }
            val day = formatter.format(row.day.toJavaLocalDate())
            val time = if (measure == RoomMeasure.Light) row.time?.let { formats.time.format(it.toJavaLocalTime()) } else null
            Hint(listOfNotNull(day, time).joinToString(" · "))
            if (measure == RoomMeasure.Light) row.lightGuess?.let { Hint(stringResource(it.guessText())) }
            if (condition.fromRoom) Hint(stringResource(R.string.rooms_reading_from_room))
        }
    }
}

/** Rows that open the readings, grow lights and shelf photos of the place. Everyone sees them. */
@Composable
private fun ToolRows(view: RoomPageView, openPage: (String) -> Unit) {
    val id = view.place.id
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolRow(stringResource(R.string.room_tools_readings)) { openPage("readings:$id") }
        ToolRow(stringResource(R.string.r7_lampsheading)) { openPage("lights:$id") }
        ToolRow(stringResource(R.string.catalogueprint_heading)) { openPage("catalogue:$id") }
        ToolRow(stringResource(R.string.shelf_photos_list_title)) { openPage("shelf:$id") }
    }
}

/** A row that opens a page, at least 48 dp high and read as a button by TalkBack. */
@Composable
private fun ToolRow(label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 48.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
    }
}

@Composable
private fun NoteSection(view: RoomPageView, note: NoteState, editable: Boolean, busy: Boolean) {
    val text = view.details.notes
    if (!editable && text.isNullOrBlank()) return
    SectionLabel(stringResource(R.string.rooms_note))
    val draft = note.draft
    when {
        draft != null && editable -> {
            val label = stringResource(R.string.rooms_note_for, view.name)
            OutlinedTextField(
                draft,
                { note.onDraft(it) },
                Modifier.fillMaxWidth(),
                label = { Text(label) },
                minLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            val heading = stringResource(R.string.rooms_note)
            NewerVersion(note.question, remember(heading) { PlaceWords(heading) }, enabled = !busy, onBringBack = note.onSave,
                onLeave = { note.onDraft(null) }, modifier = Modifier.padding(top = 12.dp), goneNote = goneSpots(view, note.hadSpots))
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MainButton(stringResource(R.string.rooms_save), note.onSave, enabled = !busy)
                LinkButton(stringResource(R.string.rooms_cancel), { note.onDraft(null) }, enabled = !busy)
            }
        }
        !text.isNullOrBlank() -> {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            if (editable) {
                LinkButton(stringResource(R.string.rooms_edit), { note.onDraft(text) }, enabled = !busy)
            }
        }
        else -> {
            LinkButton(stringResource(R.string.rooms_add_note), { note.onDraft("") }, enabled = !busy)
            Hint(stringResource(R.string.rooms_note_hint))
        }
    }
}

@Composable
private fun WindowsSection(view: RoomPageView, actions: AboutActions?, busy: Boolean) {
    val (shown, fromRoom) = windowsOf(view)
    if (actions == null && shown.isEmpty()) return
    SectionLabel(stringResource(R.string.rooms_windows))
    if (actions != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (direction in WindowDirection.entries) {
                val on = direction in view.details.windows
                PickChip(
                    stringResource(windowName(direction)),
                    on,
                    { actions.onWindow(direction, !on) },
                    enabled = !busy,
                )
            }
        }
    }
    if (shown.isEmpty()) {
        Hint(stringResource(R.string.rooms_windows_hint))
    } else {
        val line = windowsLine(shown)
        Hint(if (fromRoom) stringResource(R.string.rooms_windows_from_room, line) else line)
    }
}

@Composable
private fun LightSection(view: RoomPageView, actions: AboutActions?, busy: Boolean) {
    val check = LightChecks.of(view.details, view.roomDetails)
    if (actions == null && check == null) return
    SectionLabel(stringResource(R.string.rooms_light_check))
    if (check != null) {
        val (level, fromRoom) = check
        Text(
            stringResource(R.string.rooms_light_summary, lightLevel(level)),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        val rough = stringResource(R.string.rooms_light_rough)
        Hint(if (fromRoom) rough + " " + stringResource(R.string.rooms_light_from_room) else rough)
    } else {
        Hint(stringResource(R.string.rooms_light_none))
    }
    if (actions != null) {
        LinkButton(
            stringResource(if (check != null) R.string.rooms_light_change else R.string.rooms_light_answer),
            actions.onLightCheck,
            enabled = !busy,
        )
    }
}

@Composable
private fun Switches(view: RoomPageView, actions: AboutActions?, busy: Boolean) {
    val outdoors = view.roomIsOutdoors || view.place.outdoors
    Column(Modifier.padding(top = 16.dp)) {
        SwitchRow(
            stringResource(R.string.rooms_outdoors),
            outdoors,
            enabled = actions != null && !busy && !view.roomIsOutdoors,
            onChange = { actions?.onOutdoors(it) },
        )
        if (view.roomIsOutdoors) Hint(stringResource(R.string.rooms_outdoors_because_room, view.name))
        if (outdoors) {
            val roomFrostFree = view.roomFrostFree
            SwitchRow(
                stringResource(R.string.rooms_frost_free),
                roomFrostFree || view.place.frostFree,
                enabled = actions != null && !busy && !roomFrostFree,
                onChange = { actions?.onFrostFree(it) },
            )
        }
    }
}

private val RoomPageView.roomFrostFree get() = room?.frostFree == true

@Composable
private fun SwitchRow(label: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f).padding(end = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}
