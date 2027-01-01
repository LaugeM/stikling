package app.stikling.core.crosses

import app.stikling.core.catalogueprint.botanicalName
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.value
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.storage.webField
import app.stikling.core.sync.string

/** The same identity as on the propagation page, even when two sowings share a name and a day. */
data class LotSowingLink(
    val child: BreedingChildCard, val botanical: String?, val type: PropagationType, val medium: GrowingMedium,
) {
    val number = PlantFormChecks.number(child.number)
}

fun BreedingPages.sowingLinks(lot: BreedingLot): List<LotSowingLink> = lot.sowings.map { row ->
    fun text(field: String) = row.data.webField(field).string
    val botanical = if (text("nickname").isNullOrBlank()) null else botanicalName(
        text("genus"), text("species"), text("cultivar"),
        text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) }, text("nameNote"),
    )
    // Older rows use the model defaults. A new enum value is Other, as in the main batch list.
    LotSowingLink(childCard(row), botanical,
        row.data.value("type", PropagationType.Cutting) ?: PropagationType.Other,
        row.data.value("medium", GrowingMedium.Water) ?: GrowingMedium.Other,
    )
}
