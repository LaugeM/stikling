package app.stikling.guides

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.guides.OutsideSource
import app.stikling.core.guides.PlantGroupGuide
import app.stikling.core.model.Pest

@Composable
internal fun PestOutsideLink(pest: Pest) {
    OutsideLinks(listOf(OutsideSource.forPest(pest)))
}

@Composable
internal fun GenusOutsideLinks(genus: String?, guide: PlantGroupGuide) {
    OutsideLinks(remember(genus, guide) { OutsideSource.forGroup(genus, guide) })
}

/** Resolve only the requested, approved addresses in the bundled shelf for this language. Never guess a replacement. */
internal fun GuideShelf.outsidePages(sources: List<OutsideSource>, language: String): List<OutsidePage> {
    val pages = outside.flatMap { it.pages }
    return sources.mapNotNull { source -> pages.singleOrNull { it.url == source.address(language) } }
}

/** Reads the guides ahead on a list, so the links are there from the start on the pages it opens. */
@Composable
internal fun ReadGuidesAhead() {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    LaunchedEffect(language) { app.texts.get(AppText.Guides, language) }
}

@Composable
private fun OutsideLinks(sources: List<OutsideSource>) {
    if (sources.isEmpty()) return
    val language = stringResource(R.string.today_language)
    key(language) {
        // The room is kept while the pages are read, so buttons below don't move under a finger that is about to tap.
        WhenRead(AppText.Guides, waiting = { Spacer(Modifier.height(48.dp * sources.size)) }) { shelf ->
            val pages = remember(shelf, sources, language) { shelf.outsidePages(sources, language) }
            if (pages.isNotEmpty()) OutsideRows(pages)
        }
    }
}

@Composable
private fun OutsideRows(pages: List<OutsidePage>) {
    val context = LocalContext.current
    val action = stringResource(R.string.outside_open_in_browser)
    val colors = MaterialTheme.colorScheme
    val siteStyle = SpanStyle(color = colors.onSurfaceVariant, fontSize = MaterialTheme.typography.bodySmall.fontSize)
    Column {
        for (page in pages) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = action) { openInBrowser(context, page.url) }
                    .heightIn(min = 48.dp).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_outside_source), null, Modifier.size(20.dp), tint = colors.primary)
                Text(buildAnnotatedString {
                    append(page.title)
                    withStyle(siteStyle) { append(" · "); append(page.site) }
                }, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.primary)
            }
        }
    }
}
