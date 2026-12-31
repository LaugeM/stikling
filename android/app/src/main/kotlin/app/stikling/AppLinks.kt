package app.stikling

/** The rows in the More menu for the pages that Help and What's new link to, by their address on the web. */
private val menuRows = mapOf(
    "away" to R.string.away_title,
    "care-intervals" to R.string.ci_title,
    "catalogue" to R.string.catalogueprint_heading,
    "compare" to R.string.r7_transfer_compare_entrylink,
    "crosses" to R.string.breeding_nav_book,
    "dictionary" to R.string.dictionary_title,
    "guides" to R.string.guides_help_guides,
    "help" to R.string.guides_help_help,
    "map" to R.string.map_home_title,
    "money" to R.string.money_title,
    "moving-house" to R.string.r7_transfer_moving_rowtitle,
    "orders" to R.string.orders_list_title,
    "pests" to R.string.problems_pests_title,
    "plant-names" to R.string.plant_names_title,
    "plants/quick-add" to R.string.quick_title,
    "pollen" to R.string.breeding_nav_book,
    "pots" to R.string.pots_title,
    "propagations/results" to R.string.more_propagation_results,
    "rooms" to R.string.rooms_title,
    "rooms-and-tags" to R.string.rooms_title,
    "seedlots" to R.string.breeding_nav_book,
    "settings/public-page" to R.string.publish_title,
    "settings/tidy-up" to R.string.tidy_up_title,
    "settings/tidy-up/removed" to R.string.recently_removed_removed_title,
    "shelf" to R.string.shelf_photos_list_title,
    "soil-mixes" to R.string.soil_mixes_mixes_title,
    "shopping-list" to R.string.supplies_stock_shopping_page_title,
    "stock" to R.string.supplies_stock_shopping_stock_link,
    "stocktake" to R.string.today_stocktake,
    "swap" to R.string.offer_swaptitle,
    "treatment-plans" to R.string.treatment_plans_plans_title,
    "week" to R.string.week_flowering_week_title,
    "wishlist" to R.string.wishes_wishlist_title,
    "year" to R.string.more_year,
)

/**
 * The app's page for an address on the web, or null when the app has none. The pages it doesn't have are listed in
 * tools/app-text/decisions, so their links aren't in the text, and AppTextsTest checks that every other link is here.
 */
internal fun appPage(address: String): MoreEntry? {
    val page = address.substringBefore('?').substringBefore('#')
    menuRows[page]?.let { title -> return moreEntries.first { it.title == title } }
    return when {
        page == "water" -> MoreEntry(MoreGroup.Care, R.string.wp_water_title, logOnly = true) { WaterHelpPage }
        page == "settings" -> MoreEntry(MoreGroup.Settings, R.string.settings) { MoreDestination.Settings }
        page == "backup" -> MoreEntry(MoreGroup.Settings, R.string.backup_title) { MoreDestination.Backup }
        page == "photos" -> MoreEntry(MoreGroup.Collection, R.string.all_photos_title, AllPhotosPage)
        page.startsWith("guides/") -> MoreEntry(MoreGroup.LookUp, R.string.guides_help_the_guide) { GuidePage(page.removePrefix("guides/")) }
        else -> null
    }
}
