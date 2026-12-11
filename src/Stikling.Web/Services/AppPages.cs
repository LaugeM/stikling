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
/// <param name="Needs">What the person has to be allowed to open it, or null for everyone.</param>
public sealed record AppPage(string Href, Func<string> Title, AppPageGroup Group, AccessLevel? Needs = null);

/// <summary>
/// Every page in the app, in the order the More page lists them. The titles are the headings of the pages
/// themselves, so a tile never says something other than the page it opens. It lives here rather than in the
/// page because Search will list the same pages.
/// </summary>
public static class AppPages
{
    public static IReadOnlyList<AppPage> All =>
    [
        new("settings", () => Strings.Layout.Settings, AppPageGroup.None),
        new("help", () => Strings.Layout.Help, AppPageGroup.None),

        new("water", () => Strings.Care.WaterTitle, AppPageGroup.Care, AccessLevel.Log),
        new("week", () => Strings.Care.WeekTitle, AppPageGroup.Care, AccessLevel.Log),
        new("today/one-plant", () => Strings.Care.OnePlantTitle, AppPageGroup.Care, AccessLevel.Log),
        new("pests", () => Strings.Pests.PestsTitle, AppPageGroup.Care),
        new("treatment-plans", () => Strings.Pests.PlansTitle, AppPageGroup.Care),
        new("treatment-recipes", () => Strings.Supplies.SuppliesRecipes, AppPageGroup.Care),
        new("away", () => Strings.Care.AwayTitle, AppPageGroup.Care, AccessLevel.Edit),

        new("wishlist", () => Strings.Shared.WishlistTitle, AppPageGroup.Collection),
        new("swap", () => Strings.Shared.SwapTitle, AppPageGroup.Collection),
        new("propagations/results", () => Strings.Layout.MorePropagationResults, AppPageGroup.Collection),
        new("crosses", () => Strings.Crosses.LogTitle, AppPageGroup.Collection),
        new("seedlots", () => Strings.Crosses.LotsTitle, AppPageGroup.Collection),
        new("pollen", () => Strings.Crosses.PollenTitle, AppPageGroup.Collection),
        new("photos", () => Strings.Shared.AllPhotosTitle, AppPageGroup.Collection),
        new("add-photos", () => Strings.AddPhotos.Title, AppPageGroup.Collection, AccessLevel.Log),
        new("plants/flowering", () => Strings.Pests.FloweringTitle, AppPageGroup.Collection),
        new("plants/collection", () => Strings.Plants.CollectionTitle, AppPageGroup.Collection),
        new("year", () => Strings.Layout.MoreYear, AppPageGroup.Collection),
        new("labels", () => Strings.Shared.LabelsTitle, AppPageGroup.Collection),
        new("scan", () => Strings.QrLabels.ScanTitle, AppPageGroup.Collection),
        new("compare", () => Strings.Compare.EntryLink, AppPageGroup.Collection),

        new("rooms", () => Strings.Layout.Rooms, AppPageGroup.Rooms),
        new("shelf", () => Strings.Shelf.ListTitle, AppPageGroup.Rooms),
        new("rooms-and-tags", () => Strings.Shared.RoomsTitle, AppPageGroup.Rooms, AccessLevel.Edit),
        new("moving-house", () => Strings.Moving.RowTitle, AppPageGroup.Rooms, AccessLevel.Edit),

        new("supplies", () => Strings.Layout.AllSupplies, AppPageGroup.Supplies),
        new("shopping-list", () => Strings.Stock.ShoppingTitle, AppPageGroup.Supplies),
        new("stock", () => Strings.Stock.StockTitle, AppPageGroup.Supplies),
        new("orders", () => Strings.Orders.ListTitle, AppPageGroup.Supplies),
        new("sellers", () => Strings.Supplies.SellersTitle, AppPageGroup.Supplies),
        new("money", () => Strings.Money.Title, AppPageGroup.Supplies),
        new("pots", () => Strings.Supplies.PotsTitle, AppPageGroup.Supplies, AccessLevel.Edit),
        new("soil-mixes", () => Strings.Supplies.MixesTitle, AppPageGroup.Supplies, AccessLevel.Edit),
        new("products", () => Strings.Supplies.ProductsTitle, AppPageGroup.Supplies, AccessLevel.Edit),
        new("feeds", () => Strings.Supplies.FeedsTitle, AppPageGroup.Supplies),

        new("dictionary", () => Strings.Dictionary.Title, AppPageGroup.LookUp),
        new("guides", () => Strings.Guides.Title, AppPageGroup.LookUp),
        new("plant-names", () => Strings.Shared.PlantNamesTitle, AppPageGroup.LookUp),

        new("account", () => Strings.Account.AccountTitle, AppPageGroup.Settings),
        new("backup", () => Strings.Account.BackupTitle, AppPageGroup.Settings),
        new("kinds-of-care", () => Strings.Care.KindsTitle, AppPageGroup.Settings, AccessLevel.Edit),
        new("care-intervals", () => Strings.Care.IntervalListTitle, AppPageGroup.Settings, AccessLevel.Edit),
        new("settings/measurements", () => Strings.Measurements.Title, AppPageGroup.Settings, AccessLevel.Edit),
        new("fields", () => Strings.Shared.OwnFieldsTitle, AppPageGroup.Settings, AccessLevel.Edit),
        new("settings/public-page", () => Strings.PublicPage.RowTitle, AppPageGroup.Settings, AccessLevel.Edit),
        new("settings/tidy-up", () => Strings.Tidy.Title, AppPageGroup.Settings, AccessLevel.Edit),
        new("settings/tidy-up/removed", () => Strings.Tidy.RemovedTitle, AppPageGroup.Settings, AccessLevel.Edit),
        new("settings/whats-new", () => Strings.Settings.WhatsNew, AppPageGroup.Settings),
        new("privacy", () => Strings.Settings.Privacy, AppPageGroup.Settings)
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
