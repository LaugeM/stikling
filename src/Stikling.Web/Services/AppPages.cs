using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>The headings the More page groups its pages under, in the order they stand there.</summary>
public enum AppPageGroup
{
    /// <summary>The two pages at the top, which have no heading of their own.</summary>
    None,
    Care,
    Collection,
    Rooms,
    Supplies,
    LookUp,
    Settings
}

/// <summary>
/// One page of the app, as the More page lists it.
/// </summary>
/// <param name="Href">Where it goes.</param>
/// <param name="Title">What it is called, read when the page is drawn so it follows the language.</param>
/// <param name="Group">The heading it stands under.</param>
/// <param name="WordsKey">The key in SearchWords.resx with the everyday words people might type to find this page in Search.</param>
/// <param name="Needs">What the person has to be allowed to open it, or null for everyone.</param>
/// <param name="OnMore">Whether the More page lists it. Pages that only Search finds, like the Settings sections, leave it off.</param>
public sealed record AppPage(string Href, Func<string> Title, AppPageGroup Group, string WordsKey, AccessLevel? Needs = null, bool OnMore = true);

/// <summary>
/// Every page in the app, in the order the More page lists them. The titles are the headings of the pages
/// themselves, so a tile never says something other than the page it opens. It lives here rather than in the
/// page because Search will list the same pages.
/// </summary>
public static class AppPages
{
    public static IReadOnlyList<AppPage> All =>
    [
        new("settings", () => Strings.Layout.Settings, AppPageGroup.None, "Settings"),
        new("help", () => Strings.Layout.Help, AppPageGroup.None, "Help"),

        new("water", () => Strings.Care.WaterTitle, AppPageGroup.Care, "Water", AccessLevel.Log),
        new("week", () => Strings.Care.WeekTitle, AppPageGroup.Care, "Week", AccessLevel.Log),
        new("today/one-plant", () => Strings.Care.OnePlantTitle, AppPageGroup.Care, "OnePlant", AccessLevel.Log),
        new("round/due", () => Strings.Care.RoundGoingRound, AppPageGroup.Care, "Round", AccessLevel.Log),
        new("pests", () => Strings.Pests.PestsTitle, AppPageGroup.Care, "Pests"),
        new("treatment-plans", () => Strings.Pests.PlansTitle, AppPageGroup.Care, "TreatmentPlans"),
        new("treatment-recipes", () => Strings.Supplies.SuppliesRecipes, AppPageGroup.Care, "TreatmentRecipes"),
        new("away", () => Strings.Care.AwayTitle, AppPageGroup.Care, "Away", AccessLevel.Edit),

        new("wishlist", () => Strings.Shared.WishlistTitle, AppPageGroup.Collection, "Wishlist"),
        new("swap", () => Strings.Shared.SwapTitle, AppPageGroup.Collection, "Swap"),
        new("propagations/results", () => Strings.Layout.MorePropagationResults, AppPageGroup.Collection, "PropagationResults"),
        new("crosses", () => Strings.Crosses.LogTitle, AppPageGroup.Collection, "Crosses"),
        new("seedlots", () => Strings.Crosses.LotsTitle, AppPageGroup.Collection, "SeedLots"),
        new("pollen", () => Strings.Crosses.PollenTitle, AppPageGroup.Collection, "Pollen"),
        new("photos", () => Strings.Shared.AllPhotosTitle, AppPageGroup.Collection, "Photos"),
        new("add-photos", () => Strings.AddPhotos.Title, AppPageGroup.Collection, "AddPhotos", AccessLevel.Log),
        new("plants/flowering", () => Strings.Pests.FloweringTitle, AppPageGroup.Collection, "Flowering"),
        new("plants/collection", () => Strings.Plants.CollectionTitle, AppPageGroup.Collection, "Collection"),
        new("stocktake", () => Strings.Stocktake.Title, AppPageGroup.Collection, "Stocktake", AccessLevel.Edit),
        new("year", () => Strings.Layout.MoreYear, AppPageGroup.Collection, "Year"),
        new("labels", () => Strings.Shared.LabelsTitle, AppPageGroup.Collection, "Labels"),
        new("scan", () => Strings.QrLabels.ScanTitle, AppPageGroup.Collection, "Scan"),
        new("compare", () => Strings.Compare.EntryLink, AppPageGroup.Collection, "Compare"),

        new("rooms", () => Strings.Layout.Rooms, AppPageGroup.Rooms, "Rooms"),
        new("map", () => Strings.HomeMap.HomeTitle, AppPageGroup.Rooms, "Map"),
        new("shelf", () => Strings.Shelf.ListTitle, AppPageGroup.Rooms, "Shelf"),
        new("cabinet", () => Strings.Cabinet.PageTitle, AppPageGroup.Rooms, "Cabinet"),
        new("light-map", () => Strings.LightMap.PageTitle, AppPageGroup.Rooms, "LightMap"),
        new("moving-house", () => Strings.Moving.RowTitle, AppPageGroup.Rooms, "MovingHouse", AccessLevel.Edit),

        new("supplies", () => Strings.Layout.AllSupplies, AppPageGroup.Supplies, "Supplies"),
        new("shopping-list", () => Strings.Stock.ShoppingTitle, AppPageGroup.Supplies, "ShoppingList"),
        new("stock", () => Strings.Stock.StockTitle, AppPageGroup.Supplies, "Stock"),
        new("orders", () => Strings.Orders.ListTitle, AppPageGroup.Supplies, "Orders"),
        new("sellers", () => Strings.Supplies.SellersTitle, AppPageGroup.Supplies, "Sellers"),
        new("money", () => Strings.Money.Title, AppPageGroup.Supplies, "Money"),
        new("pots", () => Strings.Supplies.PotsTitle, AppPageGroup.Supplies, "Pots", AccessLevel.Edit),
        new("soil-mixes", () => Strings.Supplies.MixesTitle, AppPageGroup.Supplies, "SoilMixes", AccessLevel.Edit),
        new("products", () => Strings.Supplies.ProductsTitle, AppPageGroup.Supplies, "Products", AccessLevel.Edit),
        new("feeds", () => Strings.Supplies.FeedsTitle, AppPageGroup.Supplies, "Feeds"),

        new("dictionary", () => Strings.Dictionary.Title, AppPageGroup.LookUp, "Dictionary"),
        new("guides", () => Strings.Guides.Title, AppPageGroup.LookUp, "Guides"),
        new("plant-names", () => Strings.Shared.PlantNamesTitle, AppPageGroup.LookUp, "PlantNames"),

        new("account", () => Strings.Account.AccountTitle, AppPageGroup.Settings, "Account"),
        new("backup", () => Strings.Account.BackupTitle, AppPageGroup.Settings, "Backup"),
        new("kinds-of-care", () => Strings.Care.KindsTitle, AppPageGroup.Settings, "KindsOfCare", AccessLevel.Edit),
        new("care-intervals", () => Strings.Care.IntervalListTitle, AppPageGroup.Settings, "CareIntervals", AccessLevel.Edit),
        new("settings/measurements", () => Strings.Measurements.Title, AppPageGroup.Settings, "Measurements", AccessLevel.Edit),
        new("fields", () => Strings.Shared.OwnFieldsTitle, AppPageGroup.Settings, "OwnFields", AccessLevel.Edit),
        new("settings/public-page", () => Strings.PublicPage.RowTitle, AppPageGroup.Settings, "PublicPage", AccessLevel.Edit),
        new("settings/tidy-up", () => Strings.Tidy.Title, AppPageGroup.Settings, "TidyUp", AccessLevel.Edit),
        new("settings/tidy-up/removed", () => Strings.Tidy.RemovedTitle, AppPageGroup.Settings, "TidyUpRemoved", AccessLevel.Edit),
        new("settings/whats-new", () => Strings.Settings.WhatsNew, AppPageGroup.Settings, "WhatsNew"),
        new("privacy", () => Strings.Settings.Privacy, AppPageGroup.Settings, "Privacy"),
        new("tags", () => Strings.Shared.RoomsTags, AppPageGroup.Settings, "Tags", AccessLevel.Edit),

        // The sections of the Settings page, found by Search only
        new("settings?section=account", () => Strings.Settings.SectionAccount, AppPageGroup.Settings, "SettingsAccount", OnMore: false),
        new("settings?section=look", () => Strings.Settings.SectionLook, AppPageGroup.Settings, "SettingsLook", OnMore: false),
        new("settings?section=today", () => Strings.Settings.SectionToday, AppPageGroup.Settings, "SettingsToday", OnMore: false),
        new("settings?section=where", () => Strings.Settings.SectionWhere, AppPageGroup.Settings, "SettingsWhere", OnMore: false),
        new("settings?section=plants", () => Strings.Settings.SectionPlants, AppPageGroup.Settings, "SettingsPlants", OnMore: false),
        new("settings?section=notifications", () => Strings.Settings.SectionNotifications, AppPageGroup.Settings, "SettingsNotifications", OnMore: false),
        new("settings?section=calendar", () => Strings.Calendar.SectionTitle, AppPageGroup.Settings, "SettingsCalendar", OnMore: false),
        new("settings?section=pests", () => Strings.Settings.SectionPests, AppPageGroup.Settings, "SettingsPests", OnMore: false),
        new("settings?section=data", () => Strings.Settings.SectionData, AppPageGroup.Settings, "SettingsData", OnMore: false),
        new("settings?section=about", () => Strings.Settings.SectionAbout, AppPageGroup.Settings, "SettingsAbout", OnMore: false)
    ];

    /// <summary>The heading a group stands under, or null for the two pages at the top.</summary>
    public static string? Heading(AppPageGroup group) => group switch
    {
        AppPageGroup.Care => Strings.Layout.GroupCare,
        AppPageGroup.Collection => Strings.Layout.GroupCollection,
        AppPageGroup.Rooms => Strings.Layout.Rooms,
        AppPageGroup.Supplies => Strings.Layout.Supplies,
        AppPageGroup.LookUp => Strings.Layout.GroupLookUp,
        AppPageGroup.Settings => Strings.Layout.Settings,
        _ => null
    };
}
