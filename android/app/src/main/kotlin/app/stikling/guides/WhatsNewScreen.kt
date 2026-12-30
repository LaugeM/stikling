package app.stikling.guides

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Page
import app.stikling.problems.Panel
import app.stikling.problems.Title
import app.stikling.rooms.LinkButton
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What has changed in the app. [page] gives the name of a page and opens it, or null when this person can't use it. */
@Composable
internal fun WhatsNewScreen(backLabel: String, back: () -> Unit, page: @Composable (String) -> Pair<String, () -> Unit>?) {
    val context = LocalContext.current
    val locale = Locale.forLanguageTag(stringResource(R.string.today_language))
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    val top = @Composable {
        BackButton(backLabel, back)
        Title(stringResource(R.string.guides_help_whats_new))
    }
    WithText(AppText.WhatsNew, top) { news ->
        Page {
            top()
            Muted(stringResource(R.string.guides_help_whats_new_intro))
            version?.let { Muted(stringResource(R.string.guides_help_version, it)) }
            for (month in news.months) {
                Heading(monthTitle(month.month, locale))
                Panel {
                    month.lines.forEachIndexed { index, line ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Body(line.text)
                            line.page?.let { page(it) }?.let { (name, open) ->
                                LinkButton(stringResource(R.string.guides_help_open_page, name), open)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Danish writes months with a small letter, but not as the first word of a heading. */
internal fun monthTitle(month: String, locale: Locale): String =
    DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(YearMonth.parse(month)).replaceFirstChar { it.titlecase(locale) }
