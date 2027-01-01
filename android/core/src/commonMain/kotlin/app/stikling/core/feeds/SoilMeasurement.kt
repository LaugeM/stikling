package app.stikling.core.feeds

import app.stikling.core.model.DotNetText
import app.stikling.core.sync.guid

/** Measure out is a read of the current recipe, not an edit of the copy the sheet opened on. */
fun SoilMixPage.measureRecipe(id: String?): SoilMixDraft? =
    guid(id)?.let { key -> mixes.firstOrNull { it.record.key.id == key }?.mix }

data class SoilShare(val name: String, val litres: String)

/** Keep each amount with its named ingredient, in recipe order, as in SoilMix.Batch. */
fun SoilMixDraft.measuredBatch(litres: String): List<SoilShare>? =
    shares(litres)?.zip(named) { amount, ingredient -> SoilShare(DotNetText.trim(ingredient.name.orEmpty()), amount) }
