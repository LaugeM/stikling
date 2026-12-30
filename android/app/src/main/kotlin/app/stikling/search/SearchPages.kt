package app.stikling.search

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import app.stikling.ActiveRecords
import app.stikling.MoreDestination
import app.stikling.MoreGroup
import app.stikling.R
import app.stikling.moreEntries
import app.stikling.core.search.RecentSearches

private val RowRadius = RoundedCornerShape(12.dp)

/** A page of the app that a search can find by its name and open. */
internal class SearchPage(
    val open: () -> Unit,
    @StringRes val title: Int,
    @StringRes val group: Int,
)

/** More has two rows that open over the tabs and use their own actions. */
internal fun searchPages(
    active: ActiveRecords?,
    onPage: (MoreDestination) -> Unit,
    onPhotos: (() -> Unit)? = null,
    onProblems: (() -> Unit)? = null,
): List<SearchPage> = buildList {
    for (entry in moreEntries) {
        if (!entry.canOpen(active)) continue
        val open: () -> Unit = when (entry.title) {
            R.string.photos_title -> onPhotos ?: continue
            R.string.problems_pests_title -> onProblems ?: continue
            else -> {
                val destination = entry.page ?: continue
                { onPage(destination()) }
            }
        }
        add(SearchPage(open, entry.title, entry.group.heading))
    }
    fun tool(title: Int, page: MoreDestination) {
        add(SearchPage({ onPage(page) }, title, MoreGroup.Settings.heading))
    }
    tool(R.string.settings, MoreDestination.Settings)
    tool(R.string.people_title, MoreDestination.People)
    tool(R.string.more_migrate, MoreDestination.Migration)
    tool(R.string.more_report, MoreDestination.Report)
    if (active != null) tool(R.string.backup_title, MoreDestination.Backup)
}

/**
 * The recent searches of each person on this device, in a preferences file that never syncs. A
 * person only reads and writes their own key, and only while their own collection is the open one.
 */
internal class RecentSearchPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("search_recent", Context.MODE_PRIVATE)

    fun read(personId: String): List<String> = RecentSearches.parse(preferences.getString(personId, null))

    fun write(personId: String, recent: List<String>) {
        preferences.edit { putString(personId, RecentSearches.toJson(recent)) }
    }

    fun clear(personId: String) {
        preferences.edit(commit = true) { remove(personId) }
    }
}

/** The heading of the group of pages a search found, with the number of them. */
@Composable
internal fun PagesHeading(count: Int) {
    val locale = LocalConfiguration.current.locales[0]
    Text(
        text = stringResource(R.string.search_group_heading, stringResource(R.string.search_pages).uppercase(locale), count),
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.03.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun PageRow(page: SearchPage, onOpen: (SearchPage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RowRadius)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RowRadius)
            .clickable(role = Role.Button) { onOpen(page) }
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(page.title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
            // The group says the same as the name on a few pages, like Settings
            if (page.group != page.title) {
                Text(
                    stringResource(page.group),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** The past searches kept on this device, shown while the search box is empty. */
@Composable
internal fun RecentSearchesSection(recent: List<String>, onUse: (String) -> Unit, onClear: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.search_recent).uppercase(locale),
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.03.sp,
                ),
                color = colors.onSurfaceVariant,
            )
            TextButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.search_recent_clear))
            }
        }
        for (past in recent) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clip(RowRadius)
                    .background(colors.surface)
                    .border(1.dp, colors.outlineVariant, RowRadius)
                    .clickable(role = Role.Button) { onUse(past) }
                    .semantics(mergeDescendants = true) {}
                    .heightIn(min = 48.dp)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    past,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                )
            }
        }
    }
}
