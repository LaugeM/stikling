package app.stikling.core.problems

import app.stikling.core.model.LightLevel

/** PlantDetail only warns for a known mismatch, the same comparison used by the symptom check. */
fun standingLightFit(stands: LightLevel?, likes: LightLevel?): LightFit? = when {
    stands == null || likes == null || stands == likes -> null
    stands < likes -> LightFit.Darker
    else -> LightFit.Brighter
}
