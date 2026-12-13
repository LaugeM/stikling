using Stikling.Core.Navigation;

namespace Stikling.Core.Tests;

public class MenuSectionsTests
{
    [Theory]
    [InlineData("", MenuSection.Today)]
    [InlineData("today", MenuSection.Today)]
    [InlineData("week", MenuSection.Today)]
    [InlineData("year", MenuSection.Today)]
    [InlineData("plants", MenuSection.Plants)]
    [InlineData("stocktake", MenuSection.Plants)]
    [InlineData("photos", MenuSection.Plants)]
    [InlineData("add-photos", MenuSection.Plants)]
    [InlineData("scan", MenuSection.Plants)]
    [InlineData("l", MenuSection.Plants)]
    [InlineData("labels", MenuSection.Plants)]
    [InlineData("catalogue", MenuSection.Plants)]
    [InlineData("propagations", MenuSection.Propagations)]
    [InlineData("swap", MenuSection.Propagations)]
    [InlineData("received", MenuSection.Propagations)]
    [InlineData("rooms", MenuSection.Rooms)]
    [InlineData("map", MenuSection.Rooms)]
    [InlineData("rooms-and-tags", MenuSection.Rooms)]
    [InlineData("moving-house", MenuSection.Rooms)]
    [InlineData("shelf", MenuSection.Rooms)]
    [InlineData("water", MenuSection.Water)]
    [InlineData("round", MenuSection.Water)]
    [InlineData("pests", MenuSection.Pests)]
    [InlineData("problems", MenuSection.Pests)]
    [InlineData("treatment-plans", MenuSection.Pests)]
    [InlineData("treatment-recipes", MenuSection.Pests)]
    [InlineData("away", MenuSection.Away)]
    [InlineData("sitter-sheet", MenuSection.Away)]
    [InlineData("wishlist", MenuSection.Wishlist)]
    [InlineData("compare", MenuSection.Wishlist)]
    [InlineData("crosses", MenuSection.Crosses)]
    [InlineData("seedlots", MenuSection.Crosses)]
    [InlineData("pollen", MenuSection.Crosses)]
    [InlineData("supplies", MenuSection.Supplies)]
    [InlineData("pots", MenuSection.Supplies)]
    [InlineData("soil-mixes", MenuSection.Supplies)]
    [InlineData("products", MenuSection.Supplies)]
    [InlineData("feeds", MenuSection.Supplies)]
    [InlineData("stock", MenuSection.Supplies)]
    [InlineData("orders", MenuSection.Supplies)]
    [InlineData("sellers", MenuSection.Supplies)]
    [InlineData("money", MenuSection.Supplies)]
    [InlineData("shopping-list", MenuSection.ShoppingList)]
    [InlineData("dictionary", MenuSection.Dictionary)]
    [InlineData("guides", MenuSection.Guides)]
    [InlineData("help", MenuSection.Help)]
    [InlineData("settings", MenuSection.Settings)]
    [InlineData("account", MenuSection.Settings)]
    [InlineData("sign-in", MenuSection.Settings)]
    [InlineData("join", MenuSection.Settings)]
    [InlineData("backup", MenuSection.Settings)]
    [InlineData("deletion", MenuSection.Settings)]
    [InlineData("fields", MenuSection.Settings)]
    [InlineData("kinds-of-care", MenuSection.Settings)]
    [InlineData("care-intervals", MenuSection.Settings)]
    [InlineData("plant-names", MenuSection.Settings)]
    [InlineData("tags", MenuSection.Settings)]
    [InlineData("privacy", MenuSection.Settings)]
    [InlineData("search", MenuSection.Search)]
    [InlineData("more", MenuSection.More)]
    public void The_first_part_of_the_address_picks_the_row(string path, MenuSection expected) =>
        Assert.Equal(expected, MenuSections.Of(path));

    [Theory]
    [InlineData("plants?room=3")]
    [InlineData("plants#flowering")]
    [InlineData("plants?animal=1#top")]
    public void A_query_and_a_hash_are_ignored(string path) =>
        Assert.Equal(MenuSection.Plants, MenuSections.Of(path));

    [Fact]
    public void A_leading_slash_is_ignored() =>
        Assert.Equal(MenuSection.Rooms, MenuSections.Of("/rooms"));

    [Theory]
    [InlineData("Plants", MenuSection.Plants)]
    [InlineData("ROOMS", MenuSection.Rooms)]
    [InlineData("/Settings/Measurements", MenuSection.Settings)]
    public void The_case_is_ignored(string path, MenuSection expected) =>
        Assert.Equal(expected, MenuSections.Of(path));

    [Theory]
    [InlineData("plants/flowering", MenuSection.Plants)]
    [InlineData("settings/tidy-up/removed", MenuSection.Settings)]
    [InlineData("rooms/5c1d/map/edit", MenuSection.Rooms)]
    [InlineData("propagations/results", MenuSection.Propagations)]
    public void Only_the_first_part_of_a_longer_address_counts(string path, MenuSection expected) =>
        Assert.Equal(expected, MenuSections.Of(path));

    [Theory]
    [InlineData("not-found")]
    [InlineData("nonsense")]
    [InlineData("plant")]
    public void A_page_nobody_has_placed_is_in_no_row(string path) =>
        Assert.Equal(MenuSection.None, MenuSections.Of(path));

    [Theory]
    [InlineData(MenuSection.Today, MenuSection.Today)]
    [InlineData(MenuSection.Water, MenuSection.Today)]
    [InlineData(MenuSection.Plants, MenuSection.Plants)]
    [InlineData(MenuSection.Propagations, MenuSection.Propagations)]
    [InlineData(MenuSection.Rooms, MenuSection.Rooms)]
    [InlineData(MenuSection.Pests, MenuSection.More)]
    [InlineData(MenuSection.Away, MenuSection.More)]
    [InlineData(MenuSection.Wishlist, MenuSection.More)]
    [InlineData(MenuSection.Crosses, MenuSection.More)]
    [InlineData(MenuSection.Supplies, MenuSection.More)]
    [InlineData(MenuSection.ShoppingList, MenuSection.More)]
    [InlineData(MenuSection.Dictionary, MenuSection.More)]
    [InlineData(MenuSection.Guides, MenuSection.More)]
    [InlineData(MenuSection.Help, MenuSection.More)]
    [InlineData(MenuSection.Settings, MenuSection.More)]
    [InlineData(MenuSection.More, MenuSection.More)]
    [InlineData(MenuSection.Search, MenuSection.None)]
    [InlineData(MenuSection.None, MenuSection.None)]
    public void The_tabs_light_up_for_the_pages_under_them(MenuSection section, MenuSection tab) =>
        Assert.Equal(tab, MenuSections.Tab(section));

    [Fact]
    public void Every_page_lights_one_of_the_five_tabs_except_search() =>
        Assert.All(Enum.GetValues<MenuSection>().Where(s => s is not MenuSection.None and not MenuSection.Search),
            section => Assert.NotEqual(MenuSection.None, MenuSections.Tab(section)));
}
