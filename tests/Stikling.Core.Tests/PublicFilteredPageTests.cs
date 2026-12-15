using Stikling.Core.Compare;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Sharing;

namespace Stikling.Core.Tests;

/// <summary>Pages for part of a collection: one genus, one tag or what is up for swap.</summary>
public class PublicFilteredPageTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 15, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 12, 15);

    private static PublicPageSettings For(PublicPageFilterKind kind, string? value = null, bool cuttings = true, bool stories = false,
        bool swap = false, bool wishlist = false, string? title = null) =>
        new(title, null, PublicPageLayout.Shelves, PublicPageOrder.Name, cuttings, swap, wishlist, stories, new PublicPageFilter(kind, value));

    private static Plant APlant(string name, string? genus = null, Action<Plant>? change = null)
    {
        var plant = new Plant { Nickname = name, Genus = genus, CreatedAt = Now, UpdatedAt = Now };
        change?.Invoke(plant);
        return plant;
    }

    private static Propagation ACutting(string name, string? genus = null, Action<Propagation>? change = null)
    {
        var cutting = new Propagation { Nickname = name, Genus = genus, StartedOn = Today, CreatedAt = Now, UpdatedAt = Now };
        change?.Invoke(cutting);
        return cutting;
    }

    private static PublicSubjects Build(PublicPageSettings settings, IEnumerable<Plant>? plants = null, IEnumerable<Propagation>? cuttings = null,
        IEnumerable<Wish>? wishes = null) =>
        PublicCollectionPage.Subjects(settings, plants ?? [], cuttings ?? [], wishes ?? []);

    [Theory]
    [InlineData(PublicPageFilterKind.Genus, "  hoya ", "Hoya")]
    [InlineData(PublicPageFilterKind.Tag, " Very   rare ", "Very rare")]
    public void A_filter_keeps_the_name_tidied(PublicPageFilterKind kind, string typed, string kept)
    {
        Assert.Equal(new PublicPageFilter(kind, kept), PublicPageFilter.Clean(kind, typed));
    }

    [Fact]
    public void A_filter_without_a_name_or_with_one_too_long_cannot_be_used_and_swap_needs_none()
    {
        Assert.Null(PublicPageFilter.Clean(PublicPageFilterKind.Genus, "  "));
        Assert.Null(PublicPageFilter.Clean(PublicPageFilterKind.Tag, null));
        Assert.Null(PublicPageFilter.Clean(PublicPageFilterKind.Tag, new string('a', PublicPageFilter.MaxValueLength + 1)));
        Assert.Null(PublicPageFilter.Clean((PublicPageFilterKind)42, "Hoya"));
        Assert.Equal(new PublicPageFilter(PublicPageFilterKind.Swap), PublicPageFilter.Clean(PublicPageFilterKind.Swap, "anything"));
    }

    [Fact]
    public void A_genus_page_shows_the_plants_and_cuttings_of_that_genus_whatever_the_case()
    {
        var hoya = APlant("Carnosa", "Hoya");
        var lower = APlant("Kerrii", "hoya");
        var monstera = APlant("Monstera", "Monstera");
        var noGenus = APlant("Mystery");
        var hoyaCutting = ACutting("Hoya cutting", "HOYA");
        var otherCutting = ACutting("Pothos cutting", "Epipremnum");

        var subjects = Build(For(PublicPageFilterKind.Genus, "Hoya"), [hoya, lower, monstera, noGenus], [hoyaCutting, otherCutting]);

        Assert.Equal(new[] { hoya.Id, lower.Id }.Order(), subjects.Plants.Select(p => p.Id).Order());
        Assert.Equal([hoyaCutting.Id], subjects.Cuttings.Select(p => p.Id));
    }

    [Fact]
    public void A_filtered_page_obeys_the_hidden_list_and_never_shows_plants_that_left()
    {
        var shown = APlant("Shown", "Hoya");
        var hidden = APlant("Hidden", "Hoya", p => p.HiddenFromPublicPage = true);
        var died = APlant("Died", "Hoya", p => p.Status = PlantStatus.Died);
        var hiddenCutting = ACutting("Hidden cutting", "Hoya", p => p.HiddenFromPublicPage = true);

        var subjects = Build(For(PublicPageFilterKind.Genus, "Hoya"), [shown, hidden, died], [hiddenCutting]);

        Assert.Equal([shown.Id], subjects.Plants.Select(p => p.Id));
        Assert.Empty(subjects.Cuttings);
    }

    [Fact]
    public void A_tag_page_shows_the_plants_with_the_tag_and_never_cuttings()
    {
        var rare = APlant("Rare one", change: p => p.Tags = ["rare"]);
        var other = APlant("Other", change: p => p.Tags = ["Variegated"]);
        var cutting = ACutting("Cutting", "Hoya");

        var subjects = Build(For(PublicPageFilterKind.Tag, "Rare", cuttings: true), [rare, other], [cutting]);

        Assert.Equal([rare.Id], subjects.Plants.Select(p => p.Id));
        Assert.Empty(subjects.Cuttings);
        Assert.False(subjects.IsOn(PublicPartKind.Cuttings));
    }

    [Fact]
    public void A_swap_page_shows_what_is_offered_with_what_is_on_offer_under_each()
    {
        var swap = APlant("Pothos", change: p => p.Spare = SpareMark.UpForSwap);
        var cuttingsToSpare = APlant("Hoya", change: p => p.Spare = SpareMark.CuttingsToSpare);
        var kept = APlant("Monstera");
        var spare = ACutting("Spare cutting", change: p => { p.InitialCount = 3; p.SpareCount = 2; p.Stage = PropagationStage.Rooted; });
        var notSpare = ACutting("Mine");

        var subjects = Build(For(PublicPageFilterKind.Swap), [swap, cuttingsToSpare, kept], [spare, notSpare]);

        Assert.Equal(["Hoya", "Pothos"], subjects.Plants.Select(p => p.Name));
        Assert.All(subjects.Plants, p => Assert.NotNull(p.Caption));
        Assert.Equal(SpareMark.UpForSwap, subjects.Plants.Single(p => p.Id == swap.Id).Mark);
        var cutting = Assert.Single(subjects.Cuttings);
        Assert.Equal((spare.Id, 2, PropagationStage.Rooted), (cutting.Id, cutting.SpareCount, cutting.Stage));
        Assert.NotNull(cutting.Caption);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void Public_swap_lists_only_offer_what_is_left_and_keep_the_promise_private(bool filtered)
    {
        var plant = APlant("Palm", change: p => p.Spare = SpareMark.UpForSwap);
        var free = APlant("Aloe", change: p => p.Spare = SpareMark.UpForSwap);
        var cutting = ACutting("Hoya", change: p => { p.InitialCount = 3; p.SpareCount = 3; });
        var allReserved = ACutting("Pothos", change: p => { p.InitialCount = 1; p.SpareCount = 1; });
        var settings = For(PublicPageFilterKind.Swap);
        if (!filtered)
            settings = settings with { Filter = null, ShowSwap = true };

        var subjects = PublicCollectionPage.Subjects(settings, [plant, free], [cutting, allReserved], [],
        [
            new Promise { Of = PromiseOf.Plant, SubjectId = plant.Id, To = "Anna", MadeOn = Today },
            new Promise { Of = PromiseOf.Propagation, SubjectId = cutting.Id, To = "Anna", Count = 2, Price = 73.25m, MadeOn = Today },
            new Promise { Of = PromiseOf.Propagation, SubjectId = allReserved.Id, To = "Bo", Count = 1, MadeOn = Today },
            new Promise { Of = PromiseOf.Propagation, SubjectId = cutting.Id, To = "Clara", Count = 1, State = PromiseState.Asked, MadeOn = Today }
        ]);

        var offers = filtered ? [.. subjects.Plants, .. subjects.Cuttings] : subjects.Swap;
        var offer = Assert.Single(offers, s => s.Type == SubjectType.Propagation);
        Assert.Equal(cutting.Id, offer.Id);
        Assert.Equal(1, offer.SpareCount);
        Assert.Equal(["Aloe"], offers.Where(s => s.Type == SubjectType.Plant).Select(s => s.Name));
        var json = System.Text.Json.JsonSerializer.Serialize(offers);
        Assert.DoesNotContain("Anna", json);
        Assert.DoesNotContain("Bo", json);
        Assert.DoesNotContain("73.25", json);
        Assert.Equal(3, cutting.SpareAvailable);
    }

    [Fact]
    public void A_filtered_page_never_has_the_swap_or_wishlist_part()
    {
        var subjects = Build(For(PublicPageFilterKind.Genus, "Hoya", swap: true, wishlist: true),
            [APlant("Hoya", "Hoya", p => p.Spare = SpareMark.UpForSwap)], wishes: [new Wish { Genus = "Hoya" }]);

        Assert.False(subjects.IsOn(PublicPartKind.Swap));
        Assert.False(subjects.IsOn(PublicPartKind.Wishlist));
        Assert.Empty(subjects.Swap);
        Assert.Empty(subjects.Wishlist);
        Assert.Equal([PublicPartKind.Plants], PublicCollectionPage.Links(subjects).Select(l => l.Kind));
    }

    [Fact]
    public void A_page_with_nothing_in_it_still_has_its_plants_part_to_say_so()
    {
        var subjects = Build(For(PublicPageFilterKind.Genus, "Hoya"), [APlant("Monstera", "Monstera")]);

        var front = PublicCollectionPage.Front(subjects, [], Now);

        var plants = Assert.Single(front.Parts);
        Assert.Equal(PublicPartKind.Plants, plants.Kind);
        Assert.Empty(plants.Tiles);
        Assert.Equal(0, front.PlantCount);
    }

    [Fact]
    public void Without_a_title_the_page_is_called_by_what_it_shows()
    {
        Assert.Equal("Hoya", PublicCollectionPage.TitleOf(For(PublicPageFilterKind.Genus, "Hoya")));
        Assert.Equal("Rare", PublicCollectionPage.TitleOf(For(PublicPageFilterKind.Tag, "Rare")));
        Assert.Equal(PublicCollectionPage.PartName(PublicPartKind.Swap), PublicCollectionPage.TitleOf(For(PublicPageFilterKind.Swap)));
        Assert.Equal("My hoyas", PublicCollectionPage.TitleOf(For(PublicPageFilterKind.Genus, "Hoya", title: " My hoyas ")));
        Assert.Equal(PublicCollectionPage.TitleOf((string?)null), PublicCollectionPage.TitleOf(new PublicPageSettings(null, null, default, default, true, false, false, false)));
    }

    [Fact]
    public void A_story_is_only_for_a_plant_in_the_part_and_its_parent_only_when_that_is_too()
    {
        var settings = For(PublicPageFilterKind.Genus, "Hoya", stories: true);
        var parent = APlant("Mother", "Monstera");
        var hoya = APlant("Hoya", "Hoya", p => p.ParentPlantId = parent.Id);
        var monstera = APlant("Monstera", "Monstera");

        Assert.Null(PublicCollectionPage.PlantStory(settings, monstera, null, null, [], [], [], [], TimeZoneInfo.Utc, Today));
        var story = PublicCollectionPage.PlantStory(settings, hoya, parent, null, [], [], [], [], TimeZoneInfo.Utc, Today);
        Assert.NotNull(story);
        Assert.DoesNotContain("Mother", story.Line ?? "");
    }

    [Fact]
    public void A_cutting_story_needs_the_cutting_in_the_part_and_cuttings_on()
    {
        var hoya = ACutting("Hoya cutting", "Hoya");
        var other = ACutting("Other cutting", "Monstera");

        Assert.NotNull(PublicCollectionPage.PropagationStory(For(PublicPageFilterKind.Genus, "Hoya", stories: true), hoya, null, [], [], [], TimeZoneInfo.Utc, Today));
        Assert.Null(PublicCollectionPage.PropagationStory(For(PublicPageFilterKind.Genus, "Hoya", stories: true), other, null, [], [], [], TimeZoneInfo.Utc, Today));
        Assert.Null(PublicCollectionPage.PropagationStory(For(PublicPageFilterKind.Genus, "Hoya", stories: true, cuttings: false), hoya, null, [], [], [], TimeZoneInfo.Utc, Today));
        Assert.Null(PublicCollectionPage.PropagationStory(For(PublicPageFilterKind.Tag, "Hoya", stories: true), hoya, null, [], [], [], TimeZoneInfo.Utc, Today));
    }

    [Fact]
    public void Only_photos_of_plants_in_the_part_are_served()
    {
        var hoya = APlant("Hoya", "Hoya");
        var monstera = APlant("Monstera", "Monstera");
        var hoyaCover = new Photo { SubjectType = SubjectType.Plant, SubjectId = hoya.Id, TakenAt = Now };
        var monsteraCover = new Photo { SubjectType = SubjectType.Plant, SubjectId = monstera.Id, TakenAt = Now };
        var settings = For(PublicPageFilterKind.Genus, "Hoya", stories: true);

        Assert.True(PublicCollectionPage.ServesPhoto(settings, hoyaCover, hoya, null, [hoyaCover], [], TimeZoneInfo.Utc));
        Assert.False(PublicCollectionPage.ServesPhoto(settings, monsteraCover, monstera, null, [monsteraCover], [], TimeZoneInfo.Utc));
    }

    [Fact]
    public void Comparing_with_a_swap_page_says_what_is_spare()
    {
        var swap = APlant("Pothos", change: p => p.Spare = SpareMark.UpForSwap);
        var spare = ACutting("Spare cutting", change: p => { p.InitialCount = 3; p.SpareCount = 2; p.Stage = PropagationStage.Rooted; });
        var subjects = Build(For(PublicPageFilterKind.Swap), [swap], [spare]);

        var list = PublicCollectionPage.ForCompare(subjects, [], swapRequests: false, swapContact: null);

        Assert.Equal([FriendSpare.Cuttings, FriendSpare.UpForSwap], list.Plants.Select(p => p.Spare));
        Assert.False(list.WishlistShared);
    }

    [Fact]
    public void Comparing_with_a_genus_page_says_nothing_is_spare()
    {
        var subjects = Build(For(PublicPageFilterKind.Genus, "Hoya"), [APlant("Hoya", "Hoya", p => p.Spare = SpareMark.UpForSwap)]);

        var list = PublicCollectionPage.ForCompare(subjects, [], swapRequests: false, swapContact: null);

        Assert.Equal(FriendSpare.None, Assert.Single(list.Plants).Spare);
    }
}
