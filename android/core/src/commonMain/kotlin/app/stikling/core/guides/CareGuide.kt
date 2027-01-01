package app.stikling.core.guides

import app.stikling.core.model.GrowingMedium

/** The local guide reached from a care context. Ids and opening methods match GuideBook.cs. */
enum class CareGuide(val id: String) {
    Cutting("taking-a-cutting"), SemiHydro("semi-hydro"), Wick("wick-watering"), Mixing("mixing-soil"),
    CheckingForPests("checking-for-pests");

    /** An unrecognised medium starts on the normal first method, not on a guess. */
    fun startMethod(medium: GrowingMedium?): String? = when (this) {
        Cutting -> when (medium) {
            GrowingMedium.Water -> "water"
            GrowingMedium.Soil, GrowingMedium.Perlite -> "mix"
            GrowingMedium.Sphagnum -> "sphagnum"
            else -> null
        }
        Wick -> when (medium) {
            GrowingMedium.Leca, GrowingMedium.Pon -> "semi-hydro"
            GrowingMedium.Soil -> "soil"
            else -> null
        }
        else -> null
    }
}
