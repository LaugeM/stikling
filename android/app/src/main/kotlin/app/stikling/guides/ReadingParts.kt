package app.stikling.guides

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.problems.ErrorLine
import app.stikling.problems.Muted
import app.stikling.problems.Page

private class Reading<T>(val text: T?, val done: Boolean)

/**
 * Shows [content] once [text] is read. What is under [content] is only drawn when the text is there, so the place on
 * the page is kept when someone comes back to it. [around] draws what the page always has, like its way back.
 */
@Composable
internal fun <T : Any> WithText(text: AppText<T>, around: @Composable () -> Unit, content: @Composable (T) -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val first = remember(text, language) { app.texts.cached(text, language) }
    val reading by produceState(Reading(first, first != null), text, language) {
        if (!value.done || first == null) value = Reading(app.texts.get(text, language), true)
    }
    val shown = first ?: reading.text
    when {
        shown != null -> content(shown)
        else -> Page {
            around()
            if (reading.done) ErrorLine(stringResource(R.string.guides_help_failed)) else Loading()
        }
    }
}

/** A row that opens a page of the app. */
@Composable
internal fun PageRow(title: String, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            detail?.let { Muted(it) }
        }
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A paragraph with bold words, and links that open in the browser. */
@Composable
internal fun HtmlText(html: String) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val text = remember(html, colors.secondary, context) {
        AnnotatedString.fromHtml(
            html, TextLinkStyles(SpanStyle(color = colors.secondary, textDecoration = TextDecoration.Underline)),
            linkInteractionListener = { link -> (link as? LinkAnnotation.Url)?.let { openInBrowser(context, it.url) } },
        )
    }
    Text(text, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
}

/** Opens a page on another site, or shows its address when no browser can. */
internal fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        return
    } catch (_: ActivityNotFoundException) {
        // The address is shown instead.
    } catch (_: SecurityException) {
        // The device may block opening links.
    }
    Toast.makeText(context, context.getString(R.string.more_no_browser, url), Toast.LENGTH_LONG).show()
}

/** The guides, or null until they are read and when they can't be. */
@Composable
internal fun rememberGuides(): GuideShelf? {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    return produceState(app.texts.cached(AppText.Guides, language), language) {
        value = app.texts.get(AppText.Guides, language)
    }.value
}
