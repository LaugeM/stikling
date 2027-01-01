package app.stikling.guides

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.BundledNames
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.PlantRegionInfo
import app.stikling.core.guides.PlantGroupGuide
import app.stikling.core.guides.plantGuideMatch
import app.stikling.core.model.Plant
import app.stikling.dictionary.FactRow
import app.stikling.dictionary.rememberRead
import app.stikling.plantform.FoldRow
import app.stikling.problems.Muted
import app.stikling.today.SubjectNames

/**
 * The species' facts and Read more belong to one fold, just after About this plant. When origin rows are supplied,
 * they use the same local lookup as the guide; a genus-only guide does not depend on having any origin facts.
 */
@Composable
internal fun PlantSpeciesSection(
    plant: Plant,
    books: BundledNames = (LocalContext.current.applicationContext as StiklingApplication).names,
    originFacts: (@Composable (PlantRegionInfo) -> Unit)? = null,
) {
    if (plant.genus.isNullOrBlank()) return
    var expanded by rememberSaveable(plant.id) { mutableStateOf(false) }
    DisposableEffect(books) { onDispose { books.forgetRegions() } }
    // Never leave the last plant's guide or areas on screen while reading the new name.
    key(books, plant.id, plant.genus, plant.species, plant.nameQualifier) {
        val match = rememberRead {
            books.regions().plantGuideMatch(plant.genus, plant.species, plant.nameQualifier?.name, books::dictionary)
        }.value
        val facts = match?.origin?.takeIf { originFacts != null && (!it.family.isNullOrBlank() || it.areas.isNotEmpty()) }
        if (match != null && (match.guide != null || facts != null)) {
            FoldRow(stringResource(R.string.group_guide_species), "", expanded, { expanded = !expanded }) {
                if (facts != null) originFacts?.invoke(facts)
                match.guide?.let { guide ->
                    Muted(stringResource(R.string.group_guide_read_more))
                    val resources = LocalResources.current
                    GroupLink(guide, remember(resources) { SubjectNames(resources) }.plant(plant).text)
                }
            }
        }
    }
}

/** Used only for the facts on the accepted genus page, not its species, cultivar or old-name pages. */
@Composable
internal fun GenusGuideFact(genus: String, family: String?) {
    val guide = PlantGroupGuide.forName(genus, family) ?: return
    key(genus, guide) {
        FactRow(stringResource(R.string.group_guide_fact)) { GroupLink(guide, genus) }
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
