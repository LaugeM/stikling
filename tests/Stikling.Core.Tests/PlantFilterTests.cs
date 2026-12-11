using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

public class PlantFilterTests
{
    private static readonly FakePlaceRepository Places = new();

    private static readonly Plant Thai = new() { Genus = "Monstera", Species = "deliciosa", Cultivar = "Thai Constellation", PlaceId = Places.IdOf("Living room") };
    private static readonly Plant Monstera = new() { Nickname = "Big Monstera", Genus = "Monstera", Species = "deliciosa", PlaceId = Places.IdOf("living room ") };
    private static readonly Plant Basil = new() { Nickname = "Kitchen basil", Genus = "Ocimum", PlaceId = Places.IdOf("Kitchen") };
    private static readonly Plant DeadColeus = new() { Nickname = "Coleus", Status = PlantStatus.Died };
    private static readonly Plant GivenAway = new() { Nickname = "Pothos", Status = PlantStatus.GivenAway };
    private static readonly Plant Deleted = new() { Nickname = "Deleted", DeletedAt = DateTimeOffset.UnixEpoch };

    private static readonly Plant[] All = [Thai, Monstera, Basil, DeadColeus, GivenAway, Deleted];

    private static IReadOnlySet<Guid> In(string place) => Places.Current.IdsIn(Places.IdOf(place));

    [Fact]
    public void Default_shows_active_plants_sorted_by_name()
    {
        var result = new PlantFilter().Apply(All).ToList();

        Assert.Equal([Monstera, Basil, Thai], result);
    }

    [Fact]
    public void Gone_shows_plants_that_are_no_longer_in_the_collection()
    {
        var result = new PlantFilter(Status: StatusFilter.Gone).Apply(All).ToList();

        Assert.Equal([DeadColeus, GivenAway], result);
    }

    [Fact]
    public void All_never_includes_deleted_plants()
    {
        var result = new PlantFilter(Status: StatusFilter.All).Apply(All).ToList();

        Assert.Equal(5, result.Count);
        Assert.DoesNotContain(Deleted, result);
    }

    [Theory]
    [InlineData("thai monstera")]
    [InlineData("CONSTELLATION")]
    [InlineData("  thai  ")]
    public void Search_matches_every_word_in_any_name_field(string search)
    {
        var result = new PlantFilter(search).Apply(All).ToList();

        Assert.Equal([Thai], result);
    }

    [Fact]
    public void Search_finds_nicknames()
    {
        Assert.Equal([Basil], new PlantFilter("basil").Apply(All));
    }

    [Fact]
    public void Search_finds_the_everyday_name_shown()
    {
        var filter = new PlantFilter("swiss cheese", Everyday: p => p.Species == "deliciosa" ? "Swiss cheese plant" : null);

        Assert.Equal([Monstera, Thai], filter.Apply(All));
    }

    [Fact]
    public void A_room_shows_the_plants_in_it()
    {
        var result = new PlantFilter(PlaceIds: In("Living room")).Apply(All).ToList();

        Assert.Equal([Monstera, Thai], result);
    }

    [Fact]
    public void A_room_also_shows_what_sits_in_its_spots()
    {
        var pc = new Plant { Nickname = "Pilea", PlaceId = Places.IdOf("Living room / On top of the PC") };

        var result = new PlantFilter(PlaceIds: In("Living room")).Apply([.. All, pc]).ToList();

        Assert.Equal([Monstera, Thai, pc], result);
    }

    [Fact]
    public void A_spot_shows_only_what_sits_in_it()
    {
        var pc = new Plant { Nickname = "Pilea", PlaceId = Places.IdOf("Living room / On top of the PC") };

        var result = new PlantFilter(PlaceIds: In("Living room / On top of the PC")).Apply([.. All, pc]).ToList();

        Assert.Equal([pc], result);
    }

    [Fact]
    public void Picked_tags_must_all_be_on_the_plant()
    {
        var rare = new Plant { Nickname = "Rare one", Tags = ["Rare"] };
        var both = new Plant { Nickname = "Swap one", Tags = ["rare", "For swap"] };

        Assert.Equal([rare, both], new PlantFilter(Tags: ["RARE"]).Apply([.. All, rare, both]));
        Assert.Equal([both], new PlantFilter(Tags: ["Rare", "for swap"]).Apply([.. All, rare, both]));
    }

    [Fact]
    public void Quarantine_shows_only_plants_in_quarantine()
    {
        var isolated = new Plant { Nickname = "New alocasia", QuarantinedSince = new DateOnly(2026, 9, 1) };

        Assert.Equal([isolated], new PlantFilter(Quarantine: true).Apply([.. All, isolated]));
    }

    [Fact]
    public void Search_also_finds_tags()
    {
        var swap = new Plant { Nickname = "Hoya", Tags = ["For swap"] };

        Assert.Equal([swap], new PlantFilter("swap").Apply([.. All, swap]));
    }

    [Fact]
    public void Favourites_come_first_with_the_default_sort()
    {
        Plant zinnia = new() { Nickname = "Zinnia", Favourite = true };
        Plant aloe = new() { Nickname = "Aloe" };
        Plant yucca = new() { Nickname = "Yucca", Favourite = true };

        var result = new PlantFilter().Apply([aloe, zinnia, yucca]).ToList();

        Assert.Equal([yucca, zinnia, aloe], result);
    }

    [Fact]
    public void Favourites_come_first_and_the_chosen_sort_applies_within_each_group()
    {
        Plant oldFavourite = new() { Nickname = "A", Favourite = true, CreatedAt = DateTimeOffset.UnixEpoch };
        Plant newFavourite = new() { Nickname = "B", Favourite = true, CreatedAt = DateTimeOffset.UnixEpoch.AddDays(2) };
        Plant newest = new() { Nickname = "C", CreatedAt = DateTimeOffset.UnixEpoch.AddDays(9) };
        Plant older = new() { Nickname = "D", CreatedAt = DateTimeOffset.UnixEpoch.AddDays(5) };

        var result = new PlantFilter(Sort: PlantSort.Newest).Apply([older, oldFavourite, newest, newFavourite]).ToList();

        Assert.Equal([newFavourite, oldFavourite, newest, older], result);
    }

    [Fact]
    public void Newest_puts_the_latest_added_first()
    {
        Plant old = new() { Nickname = "A", CreatedAt = DateTimeOffset.UnixEpoch };
        Plant recent = new() { Nickname = "B", CreatedAt = DateTimeOffset.UnixEpoch.AddDays(5) };

        var result = new PlantFilter(Sort: PlantSort.Newest).Apply([old, recent]).ToList();

        Assert.Equal([recent, old], result);
    }

    [Fact]
    public void Room_sorts_by_place_name_with_plants_without_a_place_last()
    {
        Plant homeless = new() { Nickname = "Aloe" };

        var result = new PlantFilter(Sort: PlantSort.Room, PlaceName: Places.Current.NameOf)
            .Apply([Thai, homeless, Basil, Monstera]).ToList();

        Assert.Equal([Basil, Monstera, Thai, homeless], result);
    }

    [Fact]
    public void Genus_sorts_by_genus_with_plants_without_one_last()
    {
        Plant nameless = new() { Nickname = "Aloe" };
        Plant hoyaB = new() { Nickname = "B", Genus = "hoya" };
        Plant hoyaA = new() { Nickname = "A", Genus = " Hoya " };

        var result = new PlantFilter(Sort: PlantSort.Genus).Apply([nameless, Thai, hoyaB, hoyaA, Basil]).ToList();

        Assert.Equal([hoyaA, hoyaB, Thai, Basil, nameless], result);
    }

    [Fact]
    public void Genus_sort_puts_favourites_first_in_each_genus_when_favourites_do_not_lead()
    {
        Plant plain = new() { Nickname = "A", Genus = "Hoya" };
        Plant favourite = new() { Nickname = "B", Genus = "Hoya", Favourite = true };
        Plant ficus = new() { Nickname = "C", Genus = "Ficus" };

        var result = new PlantFilter(Sort: PlantSort.Genus, FavouritesFirst: false).Apply([plain, favourite, ficus]).ToList();

        Assert.Equal([ficus, favourite, plain], result);
    }

    [Fact]
    public void Favourites_leading_the_list_can_be_turned_off()
    {
        Plant ficus = new() { Nickname = "F", Genus = "Ficus" };
        Plant hoya = new() { Nickname = "H", Genus = "Hoya" };
        Plant favouriteFicus = new() { Nickname = "Z", Genus = "Ficus", Favourite = true };

        var withFavourites = new PlantFilter(Sort: PlantSort.Genus).Apply([ficus, hoya, favouriteFicus]).ToList();
        var without = new PlantFilter(Sort: PlantSort.Genus, FavouritesFirst: false).Apply([ficus, hoya, favouriteFicus]).ToList();

        Assert.Equal([favouriteFicus, ficus, hoya], withFavourites);
        Assert.Equal([favouriteFicus, ficus, hoya], without);
        Assert.Equal([ficus, hoya, favouriteFicus], new PlantFilter(Sort: PlantSort.Name, FavouritesFirst: false).Apply([favouriteFicus, hoya, ficus]).ToList());
    }

    [Fact]
    public void Genus_filter_matches_ignoring_case_and_spacing()
    {
        Assert.Equal([Monstera, Thai], new PlantFilter(Genus: " monstera ").Apply(All));
    }

    [Fact]
    public void Without_genus_shows_only_plants_with_none()
    {
        Plant nameless = new() { Nickname = "Aloe" };
        Plant blank = new() { Nickname = "Blank", Genus = "  " };

        var result = new PlantFilter(WithoutGenus: true).Apply([Thai, nameless, blank]).ToList();

        Assert.Equal([nameless, blank], result);
    }

    [Fact]
    public void Room_sort_groups_a_room_with_its_spots_and_the_room_level_plants_come_first()
    {
        var places = new FakePlaceRepository();
        var living = places.Add("Living room");
        var kitchen = places.Add("Kitchen");
        var sill = places.Add("Windowsill", living);
        Plant onSill = new() { Nickname = "A on sill", PlaceId = sill.Id };
        Plant inLiving = new() { Nickname = "Z in room", PlaceId = living.Id };
        Plant inKitchen = new() { Nickname = "M kitchen", PlaceId = kitchen.Id };
        Plant homeless = new() { Nickname = "Aloe" };
        var current = places.Current;

        var result = new PlantFilter(Sort: PlantSort.Room, PlaceName: current.NameOf, RoomName: id => current.RoomOf(id)?.Name, FavouritesFirst: false)
            .Apply([homeless, onSill, inKitchen, inLiving]).ToList();

        Assert.Equal([inKitchen, inLiving, onSill, homeless], result);
    }

    [Fact]
    public void Last_activity_uses_the_latest_timeline_entry_or_else_when_the_plant_was_added()
    {
        Plant quiet = new() { Nickname = "A", CreatedAt = DateTimeOffset.UnixEpoch.AddDays(3) };
        Plant busy = new() { Nickname = "B", CreatedAt = DateTimeOffset.UnixEpoch };
        var activity = new Dictionary<Guid, DateTimeOffset> { [busy.Id] = DateTimeOffset.UnixEpoch.AddDays(10) };

        var result = new PlantFilter(Sort: PlantSort.LastActivity, LastActivity: activity).Apply([quiet, busy]).ToList();

        Assert.Equal([busy, quiet], result);
    }

    [Fact]
    public void Activity_takes_the_newest_of_timeline_and_care()
    {
        var plant = Guid.NewGuid();
        var entries = new Dictionary<Guid, TimelineEntry>
        {
            [plant] = new() { SubjectId = plant, OccurredAt = new DateTimeOffset(2026, 5, 1, 12, 0, 0, TimeSpan.Zero) }
        };
        CareLog[] care =
        [
            new() { PlantId = plant, OccurredOn = new DateOnly(2026, 5, 3) },
            new() { PlantId = plant, OccurredOn = new DateOnly(2026, 6, 1), DeletedAt = DateTimeOffset.UnixEpoch }
        ];

        var latest = PlantActivity.Latest(entries, care);

        Assert.Equal(new DateTimeOffset(2026, 5, 3, 0, 0, 0, TimeSpan.Zero), latest[plant]);
    }

    [Theory]
    [InlineData(PlantStatus.Died, "Coleus")]
    [InlineData(PlantStatus.GivenAway, "Pothos")]
    [InlineData(PlantStatus.Sold, "Sold fern")]
    public void Gone_can_be_narrowed_to_how_the_plants_left(PlantStatus how, string name)
    {
        Plant[] plants = [.. All, new() { Nickname = "Sold fern", Status = PlantStatus.Sold }];

        var result = new PlantFilter(Status: StatusFilter.Gone, GoneAs: how).Apply(plants).ToList();

        Assert.Equal([name], result.Select(p => p.DisplayName));
    }

    [Fact]
    public void How_they_left_is_ignored_unless_the_status_is_gone()
    {
        Assert.Equal(3, new PlantFilter(GoneAs: PlantStatus.Died).Apply(All).Count());
        Assert.Equal(5, new PlantFilter(Status: StatusFilter.All, GoneAs: PlantStatus.Died).Apply(All).Count());
    }

    [Fact]
    public void Total_counts_only_plants_under_the_status_picked()
    {
        Assert.Equal(3, new PlantFilter(Search: "basil").Total(All));
        Assert.Equal(2, new PlantFilter(Status: StatusFilter.Gone).Total(All));
        Assert.Equal(1, new PlantFilter(Status: StatusFilter.Gone, GoneAs: PlantStatus.Died).Total(All));
        Assert.Equal(5, new PlantFilter(Status: StatusFilter.All).Total(All));
    }

    [Fact]
    public void GoodFor_narrows_to_the_plants_whose_months_for_the_kind_include_the_month()
    {
        Plant[] plants =
        [
            new() { Nickname = "March", GoodMonths = new() { ["Repotting"] = [3, 4] } },
            new() { Nickname = "Any", GoodMonths = new() { ["Repotting"] = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] } },
            new() { Nickname = "Prune", GoodMonths = new() { ["Pruning"] = [3] } },
            new() { Nickname = "None" }
        ];

        Assert.Equal(["Any", "March"], new PlantFilter(GoodFor: GoodMonthKind.Repotting, Month: 3).Apply(plants).Select(p => p.Nickname));
        Assert.Equal(["Prune"], new PlantFilter(GoodFor: GoodMonthKind.Pruning, Month: 3).Apply(plants).Select(p => p.Nickname));
        Assert.Equal(["Any"], new PlantFilter(GoodFor: GoodMonthKind.Repotting, Month: 5).Apply(plants).Select(p => p.Nickname));
        Assert.Equal(4, new PlantFilter().Apply(plants).Count());
    }
}
