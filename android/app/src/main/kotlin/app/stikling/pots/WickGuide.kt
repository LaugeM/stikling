package app.stikling.pots

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.guides.GuideLink

/** The guide to wick watering, from the pot form. */
@Composable
internal fun WickGuideLink() = GuideLink("wick-watering", stringResource(R.string.wick_guide_link))
