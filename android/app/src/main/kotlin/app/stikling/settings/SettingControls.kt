package app.stikling.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.Weekday
import app.stikling.largeText
import app.stikling.plantform.RadioRow
import java.time.format.TextStyle
import java.util.Locale

/** The heading of one part of the Settings page. */
@Composable
internal fun SettingsHeading(text: Int) {
    Text(stringResource(text), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun SettingSwitch(label: Int, hint: Int, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change),
        supportingContent = { Text(stringResource(hint)) },
        trailingContent = { Switch(checked = on, onCheckedChange = null, enabled = enabled) },
    ) {
        // A long Danish word is broken at a syllable when the text is large
        Text(stringResource(label), style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto))
    }
}

/** A few short choices beside each other, or under each other when the text is large. */
@Composable
internal fun <T> OneOf(label: String, options: List<Pair<T, String>>, picked: T, pick: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        if (largeText()) {
            Column(Modifier.selectableGroup()) {
                for ((value, text) in options) RadioRow(text, value == picked, note = null) { pick(value) }
            }
        } else SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (value, text) ->
                SegmentedButton(
                    selected = value == picked,
                    onClick = { pick(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        activeBorderColor = MaterialTheme.colorScheme.primary,
                    ),
                    icon = {},
                ) {
                    // Bold as well as tinted, so the picked one doesn't rest on colour
                    Text(text, fontWeight = if (value == picked) FontWeight.ExtraBold else FontWeight.Normal)
                }
            }
        }
    }
}

/** The days of the week to pick from. [name] is said for the row when no label stands over it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeekdayChips(days: Collection<Weekday>, name: String? = null, change: (Weekday, Boolean) -> Unit) {
    val locale = Locale.forLanguageTag(stringResource(R.string.today_language))
    FlowRow(
        if (name == null) Modifier else Modifier.semantics { contentDescription = name },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (day in Weekday.entries) {
            val picked = day in days
            // The short name is read as a word of its own, "man" in Danish
            val full = day.fullName(locale)
            FilterChip(
                selected = picked,
                onClick = { change(day, !picked) },
                label = { Text(day.shortName(locale), Modifier.clearAndSetSemantics { contentDescription = full }) },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true, selected = picked,
                    selectedBorderColor = MaterialTheme.colorScheme.primary, selectedBorderWidth = 1.dp,
                ),
            )
        }
    }
}

internal fun Weekday.shortName(locale: Locale): String =
    java.time.DayOfWeek.of(ordinal + 1).getDisplayName(TextStyle.SHORT, locale)

private fun Weekday.fullName(locale: Locale): String =
    java.time.DayOfWeek.of(ordinal + 1).getDisplayName(TextStyle.FULL, locale)
