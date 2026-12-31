package app.stikling.core.today

import app.stikling.core.care.SitterMethod
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringMode
import app.stikling.core.model.DotNetEnum
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Home's expandable soil check. Null hides it; an empty list still shows the general tips.
 * The predicted watering form decides eligibility, not the method chosen on the plant's edit form. */
fun TodaySections.soilCheckMethods(): List<SitterMethod>? {
    val soil = waterNow.filter { it.guess.form == WateringForm.TopWatered && it.guess.mode != WateringMode.Meter }
    if (soil.isEmpty()) return null
    val selected = soil.mapNotNull { due ->
        (due.plant.waterBy as? JsonPrimitive)?.contentOrNull?.let {
            DotNetEnum.parse(it, SitterMethod.entries, ignoreCase = true)
        }
    }.toSet()
    // WaterChecks.ByMethod uses the enum order: Bottom, Top, Soak.
    return SitterMethod.entries.filter { it in selected }
}
