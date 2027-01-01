package app.stikling.crosses

import app.stikling.LocalMenuLabel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.crosses.BreedingPages
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.SecondaryButton

/** The host can provide the actual parent's localized title, e.g. when a plant or another breeding tab opened the page. */
internal val LocalBreedingParentTitle = staticCompositionLocalOf<String?> { null }
internal val LocalBreedingParentRecord = staticCompositionLocalOf<String?> { null }

internal fun BreedingRoute.pageTitle(p: BreedingPages, w: BreedingWords): String = when (name) {
    "crosses" -> w.t("LogTitle")
    "lots" -> w.t("LotsTitle")
    "pollen" -> w.t("PollenTitle")
    "cross" -> p.crosses.firstOrNull { it.raw.key.id == id }?.fullName ?: w.t("LogTitle")
    "lot" -> p.lots.firstOrNull { it.raw.key.id == id }?.title ?: w.t("LotsTitle")
    "pair" -> w.t("PairTitle")
    "compare" -> w.t("CompareTitle")
    "crossEdit" -> w.t(if (id == null) "EditNewTitle" else "EditTitle")
    "lotEdit" -> w.t(if (id == null) "LotEditNewTitle" else "LotEditTitle")
    else -> w.t(if (id == null) "PollenEditNewTitle" else "PollenEditTitle")
}

@Composable
internal fun BreedingBack(
    route: BreedingRoute, words: BreedingWords, pages: BreedingPages?, enabled: Boolean,
    returningToDraftOwner: String? = null, onBack: () -> Unit,
) {
    val resources = LocalResources.current
    val recordTitle = breedingRecordParentTitle(
        LocalBreedingParentRecord.current, pages, words.t("CompareKindPlant"),
        stringResource(R.string.plant_story_family_title),
    ) { name -> resources.getString(R.string.plant_story_family_title_of, name) }
    val destination = returningToDraftOwner ?: breedingPreferredParent(
        recordTitle ?: LocalBreedingParentTitle.current, route.name, route.id, route.pod, route.donor,
        pages, words.t("CompareKindPlant"),
    ) ?: when (route.name) {
        "crosses", "lots", "pollen" -> stringResource(LocalMenuLabel.current)
        "cross", "crossEdit", "pair", "compare" ->
            (if (route.name == "cross") null else pages?.crosses?.firstOrNull { it.raw.key.id == route.id }?.fullName)
                ?: words.t("LogTitle")
        "lotEdit" -> pages?.lots?.firstOrNull { it.raw.key.id == route.id }?.title
            ?: route.cross?.let { id -> pages?.crosses?.firstOrNull { it.raw.key.id == id }?.fullName }
            ?: words.t("LotsTitle")
        "lot" -> words.t("LotsTitle")
        else -> words.t("PollenTitle")
    }
    if (enabled) {
        Box(Modifier.testTag("breedingBack")) { BackButton(destination, onBack) }
    } else {
        // The shared BackButton is always enabled. Keep its appearance and label while
        // presenting a genuinely disabled button during a save, without a callable Back action.
        TextButton(
            onClick = {}, enabled = false,
            modifier = Modifier.offset(x = (-12).dp).heightIn(min = 48.dp),
            contentPadding = ButtonDefaults.TextButtonContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(destination)
        }
    }
}

@Composable
internal fun BreedingUi.PageBack(enabled: Boolean = true, returningToDraftOwner: String? = null, click: () -> Unit = back) =
    BreedingBack(route, w, p, enabled, returningToDraftOwner, click)

/** Introductory copy is content for screen-reader users too. */
@Composable
internal fun VisualIntro(text: String) = Muted(text)

@Composable
internal fun MainAction(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    PrimaryButton(text, enabled, onClick, Modifier.fillMaxWidth())

@Composable
internal fun Command(text: String, enabled: Boolean = true, click: () -> Unit) =
    SecondaryButton(text, enabled, click, Modifier.fillMaxWidth())

/** Preserve the whole row's original single spoken label and leave the trailing icon silent. */
@Composable
internal fun RecordRow(label: String, enabled: Boolean = true, open: (() -> Unit)? = null) {
    Panel {
        if (open == null) Body(label) else Row(
            Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.6f)
                .clickable(enabled = enabled, role = Role.Button) { if (enabled) open() }
                .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, Modifier.size(18.dp))
        }
    }
}
