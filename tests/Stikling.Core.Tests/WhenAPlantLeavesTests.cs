using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Wishlist;
using Stikling.Core.Year;

namespace Stikling.Core.Tests;

public class WhenAPlantLeavesTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 1, 18, 0, 0, TimeSpan.Zero);
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

    private readonly FakePlantRepository plants = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly PlantService service;

    public WhenAPlantLeavesTests() => service = new PlantService(plants, timeline, new FixedTime(Now));

    private static string Label(Enum value) => value.ToString();

    private Plant Saved(Plant plant)
    {
        plants.Plants[plant.Id] = plant;
        return plant;
    }

    private async Task Change(Plant plant, Action<Plant> edit)
    {
        var before = plant.Copy();
        edit(plant);
        await service.UpdateAsync(before, plant, Label);
    }

    [Fact]
    public async Task Left_because_is_kept_while_the_plant_is_died()
    {
        var plant = Saved(new Plant { Nickname = "Fern" });

        await Change(plant, p => { p.Status = PlantStatus.Died; p.LeftBecause = LeftReason.Culled; });

        Assert.Equal(LeftReason.Culled, plants.Plants[plant.Id].LeftBecause);
    }

    [Fact]
    public async Task Left_because_is_cleared_when_the_plant_comes_back_or_is_given_away()
    {
        var back = Saved(new Plant { Nickname = "Fern", Status = PlantStatus.Died, LeftBecause = LeftReason.Lost });
        await Change(back, p => p.Status = PlantStatus.Active);
        Assert.Null(plants.Plants[back.Id].LeftBecause);

        var away = Saved(new Plant { Nickname = "Fern", Status = PlantStatus.Died, LeftBecause = LeftReason.Lost });
        await Change(away, p => p.Status = PlantStatus.GivenAway);
        Assert.Null(plants.Plants[away.Id].LeftBecause);
    }

    [Fact]
    public async Task The_get_again_answer_stays_when_the_plant_comes_back()
    {
        var plant = Saved(new Plant { Nickname = "Fern", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.No, GetAgainWhy = "Too fussy" });

        await Change(plant, p => p.Status = PlantStatus.Active);

        var stored = plants.Plants[plant.Id];
        Assert.Equal(GetAgainAnswer.No, stored.GetAgain);
        Assert.Equal("Too fussy", stored.GetAgainWhy);
        Assert.False(stored.ShowsGetAgain);
    }

    [Fact]
    public async Task The_why_is_trimmed_and_blank_becomes_null()
    {
        var plant = Saved(new Plant { Nickname = "Fern" });

        await Change(plant, p => { p.Status = PlantStatus.Died; p.GetAgain = GetAgainAnswer.Maybe; p.GetAgainWhy = "  Too dry here "; });
        Assert.Equal("Too dry here", plants.Plants[plant.Id].GetAgainWhy);

        await Change(plant, p => p.GetAgainWhy = "   ");
        Assert.Null(plants.Plants[plant.Id].GetAgainWhy);
        Assert.Equal(GetAgainAnswer.Maybe, plants.Plants[plant.Id].GetAgain);
    }

    [Fact]
    public async Task History_says_how_it_left_and_whether_they_would_get_it_again()
    {
        var plant = Saved(new Plant { Nickname = "Fern" });

        await Change(plant, p =>
        {
            p.Status = PlantStatus.Died;
            p.LeftBecause = LeftReason.Culled;
            p.GetAgain = GetAgainAnswer.No;
            p.GetAgainWhy = "Too fussy";
        });

        var entry = Assert.Single(timeline.Entries);
        Assert.Equal("Status: Died (was Active)\nLeft because: Culled\nWould get it again: No, Too fussy", entry.Text);
    }

    [Fact]
    public async Task History_has_a_line_for_an_answer_without_why_and_none_when_nothing_changed()
    {
        var plant = Saved(new Plant { Nickname = "Fern", Status = PlantStatus.Died, LeftBecause = LeftReason.Lost });

        await Change(plant, p => p.GetAgain = GetAgainAnswer.Yes);
        Assert.Equal("Would get it again: Yes", Assert.Single(timeline.Entries).Text);

        await Change(plant, p => p.CauseOfDeath = p.CauseOfDeath);
        Assert.Single(timeline.Entries);
    }

    [Fact]
    public async Task Plants_potted_with_a_plant_that_was_lost_get_the_reason_too()
    {
        var host = Saved(new Plant { Nickname = "Host" });
        var pup = Saved(new Plant { Nickname = "Pup", PottedWithPlantId = host.Id });
        await Change(host, p => { p.Status = PlantStatus.Died; p.LeftBecause = LeftReason.Pests; });

        await service.CarryStatusToPottedWithAsync(host, PlantStatus.Active, Label);

        Assert.Equal(PlantStatus.Died, plants.Plants[pup.Id].Status);
        Assert.Equal(LeftReason.Pests, plants.Plants[pup.Id].LeftBecause);
        Assert.Null(plants.Plants[pup.Id].GetAgain);
    }

    [Fact]
    public void Unknown_values_read_as_null_and_known_ones_round_trip_as_text()
    {
        var odd = JsonSerializer.Deserialize<Plant>("""{"Status":"Died","LeftBecause":"Composted","GetAgain":"Never"}""", Web)!;
        Assert.Null(odd.LeftBecause);
        Assert.Null(odd.GetAgain);

        var json = JsonSerializer.Serialize(new Plant { Status = PlantStatus.Died, LeftBecause = LeftReason.Pests, GetAgain = GetAgainAnswer.Maybe, GetAgainWhy = "x" }, Web);
        Assert.Contains("\"leftBecause\":\"Pests\"", json);
        Assert.Contains("\"getAgain\":\"Maybe\"", json);
        var read = JsonSerializer.Deserialize<Plant>(json, Web)!;
        Assert.Equal((LeftReason.Pests, GetAgainAnswer.Maybe, "x"), (read.LeftBecause, read.GetAgain, read.GetAgainWhy));
    }

    [Fact]
    public void A_plant_brought_back_by_an_older_version_does_not_read_as_left()
    {
        var plant = new Plant { Status = PlantStatus.Active, LeftBecause = LeftReason.Lost };

        Assert.Null(plant.LeftHow);
        Assert.False(plant.ReallyDied);
        Assert.False(new Plant { Status = PlantStatus.Died, LeftBecause = LeftReason.Culled }.ReallyDied);
        Assert.True(new Plant { Status = PlantStatus.Died }.ReallyDied);
    }

    [Fact]
    public void Died_before_leaves_out_a_culled_plant()
    {
        var died = new Plant { Genus = "Hoya", Status = PlantStatus.Died };
        var culled = new Plant { Genus = "Hoya", Status = PlantStatus.Died, LeftBecause = LeftReason.Culled };

        Assert.Equal([died], PlantMatches.DiedBefore(new Plant { Genus = "Hoya" }, [died, culled]));
    }

    [Fact]
    public void Would_not_get_again_finds_a_no_by_nickname_and_by_botanical_name()
    {
        var byName = new Plant { Nickname = "Big Bertha", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.No };
        var byBotanical = new Plant { Genus = "Hoya", Species = "carnosa", Status = PlantStatus.Sold, GetAgain = GetAgainAnswer.No };
        Plant[] all =
        [
            byName, byBotanical,
            new() { Nickname = "Big Bertha", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.Yes },
            new() { Nickname = "Big Bertha", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.Maybe },
            new() { Nickname = "Big Bertha", Status = PlantStatus.Died },
            new() { Nickname = "Big Bertha", Status = PlantStatus.Active, GetAgain = GetAgainAnswer.No },
            new() { Nickname = "Big Bertha", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.No, DeletedAt = DateTimeOffset.UnixEpoch }
        ];

        Assert.Equal([byName], PlantMatches.WouldNotGetAgain(new Plant { Nickname = " big bertha " }, all));
        Assert.Equal([byBotanical], PlantMatches.WouldNotGetAgain(new Plant { Genus = "hoya", Species = "Carnosa" }, all));
        Assert.Empty(PlantMatches.WouldNotGetAgain(new Plant { Genus = "Hoya", Species = "pubicalyx" }, all));
        Assert.Empty(PlantMatches.WouldNotGetAgain(byName, [byName]));
    }

    [Fact]
    public void Would_not_get_again_works_for_a_wish()
    {
        var byName = new Plant { Nickname = "Pink syngonium", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.No };
        var byBotanical = new Plant { Genus = "Hoya", Species = "carnosa", Cultivar = "Krimson Queen", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.No };
        var yes = new Plant { Genus = "Ficus", Status = PlantStatus.Died, GetAgain = GetAgainAnswer.Yes };
        Plant[] all = [byName, byBotanical, yes];

        Assert.Equal([byName], PlantMatches.WouldNotGetAgain(new Wish { Name = "pink syngonium" }, all));
        Assert.Equal([byBotanical], PlantMatches.WouldNotGetAgain(new Wish { Genus = "Hoya", Species = "carnosa", Cultivar = "krimson queen" }, all));
        Assert.Empty(PlantMatches.WouldNotGetAgain(new Wish { Genus = "Hoya", Species = "carnosa" }, all));
        Assert.Empty(PlantMatches.WouldNotGetAgain(new Wish { Genus = "Ficus" }, all));
    }

    [Fact]
    public void A_culled_plant_counts_as_culled_and_not_as_died_for_a_seller()
    {
        var seller = new Seller { Name = "Plantorama" };
        Plant Make(PlantStatus status, LeftReason? why = null) => new() { Nickname = "P", SellerId = seller.Id, Status = status, LeftBecause = why };
        Plant[] all =
        [
            Make(PlantStatus.Died), Make(PlantStatus.Died, LeftReason.Culled), Make(PlantStatus.Died, LeftReason.Culled),
            Make(PlantStatus.Died, LeftReason.Lost), Make(PlantStatus.Died, LeftReason.Pests)
        ];

        var summary = SellerSummary.For(seller, new SellerList([seller]), all, [], []);

        Assert.Equal((1, 1, 2, 1), (summary.Died, summary.Lost, summary.Culled, summary.ThrownOutForPests));
    }

    [Theory]
    [InlineData(null, SpotStayEnding.Died)]
    [InlineData(LeftReason.Lost, SpotStayEnding.Lost)]
    [InlineData(LeftReason.Culled, SpotStayEnding.Culled)]
    [InlineData(LeftReason.Pests, SpotStayEnding.ThrownOut)]
    public void A_stay_ends_the_way_the_plant_left(LeftReason? why, SpotStayEnding ending)
    {
        var room = new Place { Name = "Bedroom" };
        var plant = new Plant
        {
            Genus = "Hoya", PlaceId = room.Id, Status = PlantStatus.Died, LeftBecause = why, StatusSince = new DateOnly(2026, 3, 1),
            CreatedAt = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero)
        };

        var result = SpotHistory.Of(room.Id, new Places([room]), [plant], [], at => DateOnly.FromDateTime(at.UtcDateTime));

        Assert.Equal(ending, Assert.Single(Assert.Single(result).Stays).Ending);
    }

    [Fact]
    public void A_culled_plant_is_not_in_the_years_died_list()
    {
        Plant Gone(string name, LeftReason? why) => new()
        {
            Nickname = name, Status = PlantStatus.Died, LeftBecause = why, StatusSince = new DateOnly(2026, 5, 1),
            CreatedAt = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero)
        };
        var died = Gone("Died", null);

        var year = PlantYear.For(2026, [died, Gone("Culled", LeftReason.Culled)], [], [], [],
            new DateOnly(2026, 12, 1), at => DateOnly.FromDateTime(at.UtcDateTime), "Died");

        Assert.Equal([died.Id], year.Lost.Select(l => l.Plant.Id));
    }
}
