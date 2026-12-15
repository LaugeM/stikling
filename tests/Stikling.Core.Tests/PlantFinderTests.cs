using Stikling.Core.Mcp;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class PlantFinderTests
{
    private readonly FakePlaceRepository places = new();
    private readonly List<Plant> plants = [];

    private Plant Add(string name, string? number = null, PlantStatus status = PlantStatus.Active,
        bool deleted = false, string? place = null)
    {
        var plant = new Plant { Nickname = name, CollectionNumber = number, Status = status, PlaceId = places.IdOf(place) };
        if (deleted)
            plant.DeletedAt = DateTimeOffset.UtcNow;
        plants.Add(plant);
        return plant;
    }

    [Fact]
    public void A_blank_query_matches_nothing()
    {
        Add("Monstera");

        Assert.Equal(0, PlantFinder.Find(null, plants, places.Current).Total);
        Assert.Equal(0, PlantFinder.Find("", plants, places.Current).Total);
        Assert.Equal(0, PlantFinder.Find("   ", plants, places.Current).Total);
    }

    [Fact]
    public void A_collection_number_matches_with_and_without_the_hash()
    {
        var numbered = Add("Monstera", "117");
        Add("Ficus", "42");

        foreach (var query in new[] { "117", "#117" })
        {
            var found = PlantFinder.Find(query, plants, places.Current);
            Assert.True(found.Certain);
            Assert.Equal(numbered.Id, Assert.Single(found.Candidates).Id);
        }
    }

    [Fact]
    public void A_number_match_ignores_case()
    {
        var numbered = Add("Monstera", "117C");

        var found = PlantFinder.Find("#117c", plants, places.Current);

        Assert.Equal(numbered.Id, Assert.Single(found.Candidates).Id);
    }

    [Fact]
    public void A_number_matches_by_number_only_even_when_a_name_contains_it()
    {
        var numbered = Add("Monstera", "117");
        Add("117 special");

        var found = PlantFinder.Find("#117", plants, places.Current);

        Assert.Equal(1, found.Total);
        Assert.Equal(numbered.Id, Assert.Single(found.Candidates).Id);
    }

    [Fact]
    public void A_word_matches_by_name_ignoring_case_and_gives_the_place_and_number()
    {
        var monstera = Add("Monstera", "117", place: "Living room");
        Add("Ficus");

        var found = PlantFinder.Find("monstera", plants, places.Current);

        var candidate = Assert.Single(found.Candidates);
        Assert.Equal(monstera.Id, candidate.Id);
        Assert.Equal("Monstera", candidate.Name);
        Assert.Equal("Living room", candidate.Place);
        Assert.Equal("117", candidate.Number);
    }

    [Fact]
    public void Inactive_and_deleted_plants_are_left_out()
    {
        Add("Monstera", status: PlantStatus.Died);
        Add("Monstera", status: PlantStatus.GivenAway);
        Add("Monstera", deleted: true);
        Add("Monstera").PottedWithPlantId = Guid.NewGuid();
        Add("Monstera").LivesElsewhere = true;
        var active = Add("Monstera");

        var found = PlantFinder.Find("monstera", plants, places.Current);

        Assert.Equal(1, found.Total);
        Assert.Equal(active.Id, Assert.Single(found.Candidates).Id);
    }

    [Fact]
    public void A_plant_named_exactly_like_the_query_comes_first()
    {
        var exact = Add("Aloe");
        Add("Aardvark aloe");
        Add("Aloe vera");

        var found = PlantFinder.Find("aloe", plants, places.Current);

        Assert.Equal(3, found.Total);
        Assert.Equal(exact.Id, found.Candidates[0].Id);
        Assert.Equal(["Aloe", "Aardvark aloe", "Aloe vera"], found.Candidates.Select(c => c.Name));
    }

    [Fact]
    public void At_most_five_candidates_come_back_with_the_total_of_all_matches()
    {
        for (var i = 0; i < 8; i++)
            Add($"Fern {i}");

        var found = PlantFinder.Find("fern", plants, places.Current);

        Assert.Equal(8, found.Total);
        Assert.False(found.Certain);
        Assert.Equal(PlantFinder.Max, found.Candidates.Count);
        Assert.Equal("Fern 0", found.Candidates[0].Name);
        Assert.Equal("Fern 4", found.Candidates[^1].Name);
    }
}
