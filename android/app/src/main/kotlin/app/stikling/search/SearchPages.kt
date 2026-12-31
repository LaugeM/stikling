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

/** SearchWords.resx and SearchWords.da.resx are searchable together, independent of the UI language.
 * An Android-only page that has no web entry still matches its visible title. */
@StringRes
internal fun SearchPage.words(): Int = when (title) {
    R.string.settings -> R.string.search_words_settings
    R.string.people_title -> R.string.search_words_account
    R.string.backup_title -> R.string.search_words_backup
    R.string.week_flowering_week_title -> R.string.search_words_week
    R.string.problems_pests_title -> R.string.search_words_pests
    R.string.treatment_plans_plans_title -> R.string.search_words_treatment_plans
    R.string.feeds_treat_recipes_link -> R.string.search_words_treatment_recipes
    R.string.away_title -> R.string.search_words_away
    R.string.wishes_wishlist_title -> R.string.search_words_wishlist
    R.string.offer_swaptitle -> R.string.search_words_swap
    R.string.more_propagation_results -> R.string.search_words_propagation_results
    R.string.breeding_nav_book -> R.string.search_words_crosses
    R.string.photos_title -> R.string.search_words_add_photos
    R.string.scan_title -> R.string.search_words_scan
    R.string.prop_tl_kind_flowering -> R.string.search_words_flowering
    R.string.collection_title -> R.string.search_words_collection
    R.string.today_stocktake -> R.string.search_words_stocktake
    R.string.more_year -> R.string.search_words_year
    R.string.plant_form_tags -> R.string.search_words_tags
    R.string.recently_removed_removed_title -> R.string.search_words_tidy_up_removed
    R.string.r7_transfer_compare_entrylink -> R.string.search_words_compare
    R.string.rooms_title -> R.string.search_words_rooms
    R.string.map_home_title -> R.string.search_words_map
    R.string.shelf_photos_list_title -> R.string.search_words_shelf
    R.string.r7_transfer_moving_rowtitle -> R.string.search_words_moving_house
    R.string.more_all_supplies -> R.string.search_words_supplies
    R.string.supplies_stock_shopping_page_title -> R.string.search_words_shopping_list
    R.string.supplies_stock_shopping_stock_link -> R.string.search_words_stock
    R.string.orders_list_title -> R.string.search_words_orders
    R.string.promises_sellers_supplies_sellers_title -> R.string.search_words_sellers
    R.string.money_title -> R.string.search_words_money
    R.string.pots_title -> R.string.search_words_pots
    R.string.soil_mixes_mixes_title -> R.string.search_words_soil_mixes
    R.string.feeds_products_title -> R.string.search_words_products
    R.string.feeds_feeds_title -> R.string.search_words_feeds
    R.string.dictionary_title -> R.string.search_words_dictionary
    R.string.plant_names_title -> R.string.search_words_plant_names
    R.string.guides_help_guides -> R.string.search_words_guides
    R.string.guides_help_help -> R.string.search_words_help
    R.string.guides_help_whats_new -> R.string.search_words_whats_new
    R.string.own_kinds_care_title -> R.string.search_words_kinds_of_care
    R.string.ci_title -> R.string.search_words_care_intervals
    R.string.own_kinds_measure_title -> R.string.search_words_measurements
    R.string.plant_form_fields -> R.string.search_words_own_fields
    R.string.publish_title -> R.string.search_words_public_page
    R.string.tidy_up_title -> R.string.search_words_tidy_up
    else -> 0
}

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
    SearchPageHeading(stringResource(R.string.search_group_heading, stringResource(R.string.search_pages).uppercase(locale), count))
}

@Composable
internal fun SearchPageHeading(text: String) {
    Text(
        text = text,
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
internal fun PageRow(page: SearchPage, onOpen: (SearchPage) -> Unit, showGroup: Boolean = true) {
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
            if (showGroup && page.group != page.title) {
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
