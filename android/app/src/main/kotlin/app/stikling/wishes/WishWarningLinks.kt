package app.stikling.wishes

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import app.stikling.R
import app.stikling.core.wishes.WishSubject

/** Only the names are links, even when two plants have the same name or a reason contains that name. */
@Composable
internal fun WishWarningLinks(matches: List<WishSubject>, openPlant: (String) -> Unit) {
    if (matches.isEmpty()) return
    val token = "\u0001"
    val one = matches.singleOrNull()
    val template = when {
        one == null -> stringResource(R.string.wishes_would_not_get_again_some, token)
        one.reason == null -> stringResource(R.string.wishes_would_not_get_again_one_no_why, token)
        else -> stringResource(R.string.wishes_would_not_get_again_one, token, one.reason.orEmpty())
    }
    val styles = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Text(buildAnnotatedString {
        append(template.substringBefore(token))
        matches.forEachIndexed { index, plant ->
            if (index > 0) append("; ")
            val start = length
            append(plant.name)
            if (length > start) addLink(LinkAnnotation.Clickable(plant.id, styles) { openPlant(plant.id) }, start, length)
            if (one == null && !plant.reason.isNullOrBlank()) append(": ${plant.reason}")
        }
        append(template.substringAfter(token))
    }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
