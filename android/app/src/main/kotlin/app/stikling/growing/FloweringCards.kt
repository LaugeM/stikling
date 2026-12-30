package app.stikling.growing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.model.FloweringStage
import app.stikling.core.today.FloweringPeriod
import app.stikling.plants.MenuRow
import app.stikling.plants.Meta
import app.stikling.plants.ProblemLine
import app.stikling.plants.iconSize
import app.stikling.plants.inMenu
import app.stikling.rooms.LinkButton

@Composable
internal fun GrowingCard(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            title?.let { Text(it, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
            content()
        }
    }
}

/** Under the name of a plant that has buds or flowers now. */
@Composable
internal fun FloweringBadge(growing: Growing, modifier: Modifier = Modifier) {
    val now = growing.read?.now?.takeUnless { it.stale } ?: return
    FloweringBadge(now.stage, modifier)
}

internal fun floweringBadgeLabel(stage: FloweringStage) =
    if (stage == FloweringStage.Buds) R.string.growing_badge_bud else R.string.growing_badge_flower

@Composable
internal fun FloweringBadge(stage: FloweringStage, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(50), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_flower), null, Modifier.size(iconSize(18)))
            Text(stringResource(floweringBadgeLabel(stage)), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Asks about a flowering that nothing was marked on for a long time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StillFlowering(growing: Growing, modifier: Modifier = Modifier) {
    val model = growing.model ?: return
    val read = growing.read ?: return
    val now = read.now?.takeIf { it.stale && growing.canEdit } ?: return
    val buds = now.stage == FloweringStage.Buds
    GrowingCard(null, modifier) {
        Text(stringResource(if (buds) R.string.growing_still_bud else R.string.growing_still_flower, growing.words.days.date(now.period.lastMarked, read.today)))
        model.problem?.takeIf { it.first == GrowingAction.Still }?.let { ProblemLine(stringResource(it.second.inMenu)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(stringResource(R.string.newer_yes), {
                model.write(GrowingAction.Still) { still(growing.subjectId, if (buds) FlowerStage.Buds else FlowerStage.InFlower) }
            }, enabled = !model.busy)
            OutlineButton(stringResource(R.string.growing_stage_done), growing::openMark, enabled = !model.busy)
        }
    }
}

/** The plant's flowerings, newest first. There is no card before the first one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloweringCard(growing: Growing, calendar: (() -> Unit)?, modifier: Modifier = Modifier) {
    val read = growing.read?.takeIf { it.flowerings.isNotEmpty() } ?: return
    GrowingCard(stringResource(R.string.prop_tl_kind_flowering), modifier) {
        read.usual?.let { usual ->
            Text(stringResource(if (usual.lateThisYear) R.string.growing_usually_late else R.string.growing_usually, growing.words.monthName(usual.month)))
            Meta(pluralStringResource(R.plurals.growing_learned_from, usual.years, usual.years))
        }
        Column {
            for (period in read.flowerings.asReversed()) PeriodRow(period, growing)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (growing.canEdit) LinkButton(stringResource(R.string.growing_add_past), growing::openPast)
            calendar?.let { LinkButton(stringResource(R.string.growing_see_calendar), it) }
        }
    }
}

@Composable
private fun PeriodRow(period: FloweringPeriod, growing: Growing) {
    val open = if (growing.canEdit) Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.growing_this)) { growing.openPeriod(period) }
        else Modifier.semantics(mergeDescendants = true) {}
    Row(Modifier.fillMaxWidth().then(open).heightIn(min = 48.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(period.start.start.year.toString(), fontWeight = FontWeight.SemiBold)
        Text(growing.words.describe(period), Modifier.weight(1f))
    }
}

/** The row in the plant's menu that marks a flowering. Its sheet opens on the page under the menu, as on the web. */
@Composable
internal fun FloweringMenuRow(plantId: String, closeMenu: () -> Unit) {
    val growing = rememberGrowing(SubjectType.Plant, plantId)
    val model = growing.model ?: return
    val read = growing.read
    MenuRow(R.drawable.ic_flower, stringResource(R.string.prop_tl_kind_flowering),
        if (read == null) stringResource(R.string.growing_menu_hint) else growing.words.hint(read.now, read.today), true) {
        closeMenu()
        model.requested = Growing.MARK
    }
}
