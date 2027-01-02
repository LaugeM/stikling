package app.stikling

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal enum class SettingsPart(@StringRes val title: Int) {
    Look(R.string.settings_part_look), Today(R.string.settings_part_today),
    Where(R.string.settings_part_where), Plants(R.string.settings_part_plants),
    Notifications(R.string.settings_part_notifications), Pests(R.string.settings_part_pests),
    Data(R.string.settings_part_data), About(R.string.settings_part_about),
}

/** Move within the existing form instead of disposing the fields and their saved drafts. */
@Composable
internal fun SectionJump(parts: List<SettingsPart>, anchors: Map<SettingsPart, BringIntoViewRequester>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val height = with(LocalDensity.current) { 128.dp.toPx() }
    Box {
        TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.settings_part_nav)) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (part in parts) DropdownMenuItem(text = { Text(stringResource(part.title)) }, onClick = {
                expanded = false
                scope.launch { anchors.getValue(part).bringIntoView(Rect(0f, 0f, 1f, height.coerceAtLeast(1f))) }
            })
        }
    }
}

@Composable
internal fun SettingsAnchor(part: SettingsPart, anchors: Map<SettingsPart, BringIntoViewRequester>,
    content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(anchors.getValue(part)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

@Composable
internal fun SettingsDataLinks(counts: SettingsListCounts, open: (MoreDestination) -> Unit) {
    SettingsCountRow(R.string.rooms_title, countDetail(counts.rooms, SettingCountLabel.Room)) { open(MoreDestination.Rooms) }
    SettingsCountRow(R.string.plant_form_tags, countDetail(counts.tags, SettingCountLabel.Tag)) { open(TagsPage) }
}

@Composable
internal fun SettingsTodayLinks(counts: SettingsListCounts, open: (MoreDestination) -> Unit) {
    SettingsCountRow(R.string.own_kinds_care_title, countDetail(counts.care, SettingCountLabel.OwnCare)) { open(MoreDestination.CareKinds) }
    SettingsCountRow(R.string.own_kinds_measure_title, countDetail(counts.measure, SettingCountLabel.OwnMeasure)) { open(MoreDestination.MeasureKinds) }
    SettingsCountRow(R.string.ci_title, countDetail(counts.intervals, SettingCountLabel.Interval)) { open(MoreDestination.CareIntervals) }
}

@Composable
internal fun SettingsAboutLinks(open: (MoreDestination) -> Unit) {
    HelpRow(R.string.dictionary_title, { open(PlantDictionaryPage) }, R.string.collection_dictionary_detail)
    HelpRow(R.string.guides_help_help, { open(HelpPage) })
    BrowserRow(R.string.more_privacy, "https://stikling.app/privacy")
    HelpRow(R.string.guides_help_whats_new, { open(WhatsNewPage) })
    HelpRow(R.string.collection_plant_names, { open(PlantNamesPage) }, R.string.collection_plant_names_detail)
    WriteToMeRows()
}


@Composable
internal fun SettingsCountRow(@StringRes title: Int, detail: String?, click: () -> Unit) {
    ListItem(modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = click),
        supportingContent = detail?.let { { Text(it) } }) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
    }
}
