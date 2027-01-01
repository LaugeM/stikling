package app.stikling.problems

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.model.Pest
import app.stikling.guides.GuideLink

/** GuideBook.For: the list follows the selection even before a new case is saved. */
@Composable
internal fun PestCaseGuide(pest: Pest, from: String? = null) {
    val (guide, link) = when (pest) {
        Pest.Thrips -> "thrips" to R.string.problems_guide_thrips
        Pest.SpiderMites -> "spider-mites" to R.string.problems_guide_spider_mites
        Pest.FungusGnats -> "fungus-gnats" to R.string.problems_guide_fungus_gnats
        Pest.Mealybugs -> "mealybugs" to R.string.problems_guide_mealybugs
        Pest.Scale -> "scale" to R.string.problems_guide_scale
        Pest.Aphids -> "aphids" to R.string.problems_guide_aphids
        Pest.Whitefly -> "whitefly" to R.string.problems_guide_whitefly
        Pest.Other -> "checking-for-pests" to R.string.problems_guide_checking_for_pests
    }
    GuideLink(guide, stringResource(link), from?.let { stringResource(R.string.group_guide_back_to, it) })
}
