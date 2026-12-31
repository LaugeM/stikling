namespace Stikling.Core.Navigation;

/// <summary>Which row of the menu a page belongs to.</summary>
public enum MenuSection
{
    /// <summary>No row of its own, like the not found page.</summary>
    None,
    Today,
    Plants,
    Propagations,
    Rooms,
    Water,
    Pests,
    Away,
    Wishlist,
    Crosses,
    Supplies,
    ShoppingList,
    Dictionary,
    Guides,
    Help,
    Settings,
    Search,
    More
}

/// <summary>
/// Where each page sits in the menu. The first part of the address decides, so every page under a group goes with
/// it, and a page nobody has placed yet is noticed by the tests rather than quietly left out of the menu.
/// </summary>
public static class MenuSections
{
    private static readonly Dictionary<string, MenuSection> ByFirstPart = new(StringComparer.OrdinalIgnoreCase)
    {
        [""] = MenuSection.Today,
        ["today"] = MenuSection.Today,
        ["week"] = MenuSection.Today,
        ["year"] = MenuSection.Today,

        ["plants"] = MenuSection.Plants,
        ["stocktake"] = MenuSection.Plants,
        ["photos"] = MenuSection.Plants,
        ["add-photos"] = MenuSection.Plants,
        ["scan"] = MenuSection.Plants,
        ["l"] = MenuSection.Plants,
        ["labels"] = MenuSection.Plants,
        ["catalogue"] = MenuSection.Plants,

        ["propagations"] = MenuSection.Propagations,
        ["swap"] = MenuSection.Propagations,
        ["received"] = MenuSection.Propagations,

        ["rooms"] = MenuSection.Rooms,
        ["map"] = MenuSection.Rooms,
        ["rooms-and-tags"] = MenuSection.Rooms,
        ["moving-house"] = MenuSection.Rooms,
        ["shelf"] = MenuSection.Rooms,
        ["light-map"] = MenuSection.Rooms,
        ["cabinet"] = MenuSection.Rooms,

        ["water"] = MenuSection.Water,
        ["round"] = MenuSection.Water,

        ["pests"] = MenuSection.Pests,
        ["problems"] = MenuSection.Pests,
        ["treatment-plans"] = MenuSection.Pests,
        ["treatment-recipes"] = MenuSection.Pests,

        ["away"] = MenuSection.Away,
        ["sitter-sheet"] = MenuSection.Away,

        ["wishlist"] = MenuSection.Wishlist,
        ["compare"] = MenuSection.Wishlist,

        ["crosses"] = MenuSection.Crosses,
        ["seedlots"] = MenuSection.Crosses,
        ["pollen"] = MenuSection.Crosses,

        ["supplies"] = MenuSection.Supplies,
        ["pots"] = MenuSection.Supplies,
        ["soil-mixes"] = MenuSection.Supplies,
        ["products"] = MenuSection.Supplies,
        ["feeds"] = MenuSection.Supplies,
        ["stock"] = MenuSection.Supplies,
        ["orders"] = MenuSection.Supplies,
        ["sellers"] = MenuSection.Supplies,
        ["money"] = MenuSection.Supplies,

        ["shopping-list"] = MenuSection.ShoppingList,

        ["dictionary"] = MenuSection.Dictionary,

        ["guides"] = MenuSection.Guides,

        ["help"] = MenuSection.Help,

        ["settings"] = MenuSection.Settings,
        ["tags"] = MenuSection.Settings,
        ["account"] = MenuSection.Settings,
        ["sign-in"] = MenuSection.Settings,
        ["auth"] = MenuSection.Settings,
        ["join"] = MenuSection.Settings,
        ["backup"] = MenuSection.Settings,
        ["deletion"] = MenuSection.Settings,
        ["fields"] = MenuSection.Settings,
        ["kinds-of-care"] = MenuSection.Settings,
        ["care-intervals"] = MenuSection.Settings,
        ["plant-names"] = MenuSection.Settings,
        ["privacy"] = MenuSection.Settings,

        ["search"] = MenuSection.Search,

        ["more"] = MenuSection.More
    };

    /// <summary>
    /// Which row of the menu a page is under, from its address relative to the app. A query and a hash are
    /// ignored, and so are a leading slash and the case, since a link may be written in either.
    /// </summary>
    public static MenuSection Of(string? path)
    {
        if (path is null)
            return MenuSection.None;

        var end = path.IndexOfAny(['?', '#']);
        var relative = end < 0 ? path : path[..end];
        var first = relative.TrimStart('/').Split('/')[0];

        return ByFirstPart.TryGetValue(first, out var section) ? section : MenuSection.None;
    }

    /// <summary>Which of the five tabs on a phone lights up for a page, or <see cref="MenuSection.None"/> for a page that has none.</summary>
    public static MenuSection Tab(MenuSection section) => section switch
    {
        MenuSection.Today or MenuSection.Water => MenuSection.Today,
        MenuSection.Plants => MenuSection.Plants,
        MenuSection.Propagations => MenuSection.Propagations,
        MenuSection.Rooms => MenuSection.Rooms,
        MenuSection.Search or MenuSection.None => MenuSection.None,
        _ => MenuSection.More
    };
}
