package app.stikling.guides

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.guides.PlantGroupGuide
import app.stikling.core.model.Plant
import app.stikling.dictionary.FactRow
import app.stikling.problems.Muted
import app.stikling.today.SubjectNames

@Composable
internal fun PlantGuideLink(guide: PlantGroupGuide, plant: Plant) {
    Muted(stringResource(R.string.group_guide_read_more))
    val resources = LocalResources.current
    GroupLink(guide, remember(resources) { SubjectNames(resources) }.plant(plant).text)
}

/** Used only for the facts on the accepted genus page, not its species, cultivar or old-name pages. */
@Composable
internal fun GenusGuideFact(genus: String, family: String?) {
    val guide = PlantGroupGuide.forName(genus, family) ?: return
    key(genus, guide) {
        FactRow(stringResource(R.string.group_guide_fact)) { GroupLink(guide, genus) }
        GenusOutsideLinks(genus, guide)
    }
}

@Composable
private fun GroupLink(guide: PlantGroupGuide, backTo: String) =
    GuideLink(guide.id, stringResource(guide.linkText), stringResource(R.string.group_guide_back_to, backTo))

@get:StringRes
private val PlantGroupGuide.linkText: Int get() = when (this) {
    PlantGroupGuide.Aroids -> R.string.group_guide_aroids
    PlantGroupGuide.Begonias -> R.string.group_guide_begonias
    PlantGroupGuide.Bromeliads -> R.string.group_guide_bromeliads
    PlantGroupGuide.Succulents -> R.string.group_guide_succulents
    PlantGroupGuide.Carnivorous -> R.string.group_guide_carnivorous
    PlantGroupGuide.Ferns -> R.string.group_guide_ferns
    PlantGroupGuide.Hoyas -> R.string.group_guide_hoyas
    PlantGroupGuide.Orchids -> R.string.group_guide_orchids
    PlantGroupGuide.PrayerPlants -> R.string.group_guide_prayer
}
