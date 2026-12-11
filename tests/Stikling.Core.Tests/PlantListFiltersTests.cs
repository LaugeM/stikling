using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

public class PlantListFiltersTests
{
    [Fact]
    public void Defaults_write_as_an_empty_string()
    {
        Assert.Equal("", PlantListFilters.Write(new PlantListFilters()));
    }

    [Fact]
    public void Null_or_blank_text_reads_as_the_defaults()
    {
        foreach (var text in new string?[] { null, "", "   " })
        {
            var filters = PlantListFilters.Parse(text);
            Assert.Null(filters.Search);
            Assert.Equal(StatusFilter.Active, filters.Status);
            Assert.Null(filters.GoneAs);
            Assert.Null(filters.Room);
            Assert.Null(filters.Spot);
            Assert.Null(filters.Genus);
            Assert.False(filters.NoGenus);
            Assert.Null(filters.Likes);
            Assert.Empty(filters.Tags);
            Assert.Empty(filters.Picks);
            Assert.False(filters.Quarantine);
            Assert.False(filters.Dormant);
            Assert.False(filters.Problem);
            Assert.False(filters.UnderGrowLight);
            Assert.Null(filters.LightAt);
            Assert.Null(filters.GoodFor);
        }
    }

    [Fact]
    public void A_full_set_round_trips()
    {
        var room = Guid.NewGuid();
        var spot = Guid.NewGuid();
        var field = Guid.NewGuid();
        var otherField = Guid.NewGuid();
        var filters = new PlantListFilters
        {
            Search = "monstera",
            Status = StatusFilter.Gone,
            GoneAs = PlantStatus.Sold,
            Room = room,
            Spot = spot,
            Genus = "Monstera",
            Likes = LikesFilter.StaysMoist,
            Tags = ["for swap", "Rare"],
            Picks = [new FieldPick(null, "Seed"), new FieldPick(field, "Blue"), new FieldPick(otherField, null)],
            Quarantine = true,
            Dormant = true,
            Problem = true,
            UnderGrowLight = true,
            LightAt = LightLevel.BrightIndirect,
            GoodFor = GoodMonthKind.Repotting
        };

        var text = PlantListFilters.Write(filters);
        var back = PlantListFilters.Parse(text);

        Assert.Equal(text, PlantListFilters.Write(back));
        Assert.Equal("monstera", back.Search);
        Assert.Equal(StatusFilter.Gone, back.Status);
        Assert.Equal(PlantStatus.Sold, back.GoneAs);
        Assert.Equal(room, back.Room);
        Assert.Equal(spot, back.Spot);
        Assert.Equal("Monstera", back.Genus);
        Assert.Equal(LikesFilter.StaysMoist, back.Likes);
        Assert.Equal(filters.Tags.OrderBy(t => t, StringComparer.OrdinalIgnoreCase), back.Tags);
        Assert.Equal(
            filters.Picks.OrderBy(p => PlantListFilters.Write(new PlantListFilters { Picks = [p] }), StringComparer.Ordinal),
            back.Picks);
        Assert.True(back.Quarantine);
        Assert.True(back.Dormant);
        Assert.True(back.Problem);
        Assert.True(back.UnderGrowLight);
        Assert.Equal(LightLevel.BrightIndirect, back.LightAt);
        Assert.Equal(GoodMonthKind.Repotting, back.GoodFor);
    }

    [Fact]
    public void Good_for_is_written_last_and_reads_whatever_the_case()
    {
        var filters = new PlantListFilters { LightAt = LightLevel.Low, GoodFor = GoodMonthKind.Pruning };

        var text = PlantListFilters.Write(filters);

        Assert.Equal("light=Low&goodfor=Pruning", text);
        Assert.Equal(GoodMonthKind.Pruning, PlantListFilters.Parse(text).GoodFor);
        Assert.Equal(GoodMonthKind.Dividing, PlantListFilters.Parse("goodfor=dividing").GoodFor);
    }

    [Fact]
    public void An_unknown_good_for_is_skipped()
    {
        var filters = PlantListFilters.Parse("goodfor=Misting&light=Low");

        Assert.Null(filters.GoodFor);
        Assert.Equal(LightLevel.Low, filters.LightAt);
        Assert.Equal("light=Low", PlantListFilters.Write(filters));
    }

    [Fact]
    public void The_keys_are_written_in_a_fixed_order()
    {
        var filters = new PlantListFilters
        {
            Search = "x",
            Status = StatusFilter.All,
            GoneAs = PlantStatus.Died,
            Room = Guid.NewGuid(),
            Spot = Guid.NewGuid(),
            Genus = "Ficus",
            NoGenus = true,
            Likes = LikesFilter.HighHumidity,
            Tags = ["b", "a"],
            Picks = [new FieldPick(null, "Seed"), new FieldPick(Guid.NewGuid(), "v"), new FieldPick(Guid.NewGuid(), null)],
            Quarantine = true,
            Dormant = true,
            Problem = true,
            UnderGrowLight = true,
            LightAt = LightLevel.Low,
            GoodFor = GoodMonthKind.Dividing
        };

        var keys = PlantListFilters.Write(filters).Split('&').Select(p => p.Split('=')[0]);

        Assert.Equal(
            ["q", "status", "gone", "room", "spot", "genus", "nogenus", "likes", "tag", "tag", "field", "field", "raised", "quarantine", "dormant", "problem", "growlight", "light", "goodfor"],
            keys);
    }

    [Fact]
    public void Tags_and_picks_are_written_in_a_fixed_order_whatever_order_they_were_added_in()
    {
        var fieldA = Guid.NewGuid();
        var fieldB = Guid.NewGuid();
        var one = new PlantListFilters
        {
            Tags = ["zebra", "Apple", "mid"],
            Picks = [new FieldPick(null, "Seed"), new FieldPick(fieldB, "b"), new FieldPick(fieldA, "a")]
        };
        var two = new PlantListFilters
        {
            Tags = ["mid", "zebra", "Apple"],
            Picks = [new FieldPick(fieldA, "a"), new FieldPick(fieldB, "b"), new FieldPick(null, "Seed")]
        };

        Assert.Equal(PlantListFilters.Write(one), PlantListFilters.Write(two));
    }

    [Fact]
    public void Text_with_ampersands_equals_colons_and_spaces_survives()
    {
        var field = Guid.NewGuid();
        var filters = new PlantListFilters
        {
            Search = "a & b = c",
            Genus = "Genus: with & stuff",
            Tags = ["tag & = :"],
            Picks = [new FieldPick(null, "Value: with & ="), new FieldPick(field, "v & = : x")]
        };

        var text = PlantListFilters.Write(filters);
        var back = PlantListFilters.Parse(text);

        Assert.Contains("q=a%20%26%20b%20%3D%20c", text);
        Assert.Equal(text, PlantListFilters.Write(back));
        Assert.Equal("a & b = c", back.Search);
        Assert.Equal("Genus: with & stuff", back.Genus);
        Assert.Equal(["tag & = :"], back.Tags);
        Assert.Contains(new FieldPick(null, "Value: with & ="), back.Picks);
        Assert.Contains(new FieldPick(field, "v & = : x"), back.Picks);
    }

    [Fact]
    public void Unknown_keys_bad_enums_bad_guids_and_parts_without_equals_are_skipped()
    {
        var text = "bogus=1&status=Nope&status=9&gone=5&room=xyz&spot=&genus=&nogenus=0&likes=123&tag=&raised&field=nocolon&field=notaguid:x&quarantine=yes&dormant=2&light=Foo&light=9&goodfor=Misting&q=";

        var filters = PlantListFilters.Parse(text);

        Assert.Null(filters.Search);
        Assert.Equal(StatusFilter.Active, filters.Status);
        Assert.Null(filters.GoneAs);
        Assert.Null(filters.Room);
        Assert.Null(filters.Spot);
        Assert.Null(filters.Genus);
        Assert.False(filters.NoGenus);
        Assert.Null(filters.Likes);
        Assert.Empty(filters.Tags);
        Assert.Empty(filters.Picks);
        Assert.False(filters.Quarantine);
        Assert.False(filters.Dormant);
        Assert.False(filters.Problem);
        Assert.False(filters.UnderGrowLight);
        Assert.Null(filters.LightAt);
        Assert.Null(filters.GoodFor);
        Assert.Equal("", PlantListFilters.Write(filters));
    }

    [Fact]
    public void Enum_names_are_read_whatever_the_case()
    {
        var filters = PlantListFilters.Parse("status=gone&gone=givenaway&likes=staysmoist&light=brightindirect");

        Assert.Equal(StatusFilter.Gone, filters.Status);
        Assert.Equal(PlantStatus.GivenAway, filters.GoneAs);
        Assert.Equal(LikesFilter.StaysMoist, filters.Likes);
        Assert.Equal(LightLevel.BrightIndirect, filters.LightAt);
    }

    [Fact]
    public void Raised_with_an_empty_value_is_a_not_set_pick()
    {
        var filters = PlantListFilters.Parse("raised=");

        var pick = Assert.Single(filters.Picks);
        Assert.Equal(new FieldPick(null, null), pick);
        Assert.Equal("raised=", PlantListFilters.Write(filters));
    }

    [Fact]
    public void A_field_with_no_value_is_a_not_set_pick()
    {
        var field = Guid.NewGuid();
        var filters = PlantListFilters.Parse($"field={field:D}");

        var pick = Assert.Single(filters.Picks);
        Assert.Equal(new FieldPick(field, null), pick);
        Assert.Equal($"field={field:D}", PlantListFilters.Write(filters));
    }

    [Fact]
    public void A_second_pick_for_the_same_field_replaces_the_first()
    {
        var field = Guid.NewGuid();
        var filters = PlantListFilters.Parse($"field={field:D}:a&field={field:D}:b&raised=Seed&raised=");

        Assert.Equal([new FieldPick(field, "b"), new FieldPick(null, null)], filters.Picks);
    }

    [Fact]
    public void Repeated_tags_add_up_and_are_tidied()
    {
        var filters = PlantListFilters.Parse("tag=a&tag=%20%20&tag=For%20%20swap&tag=a");

        Assert.Equal(["a", "For swap", "a"], filters.Tags);
    }

    [Fact]
    public void No_genus_round_trips()
    {
        var filters = PlantListFilters.Parse("nogenus=1");

        Assert.True(filters.NoGenus);
        Assert.Equal("nogenus=1", PlantListFilters.Write(filters));
    }

    [Fact]
    public void Guids_are_written_in_the_plain_format()
    {
        var room = Guid.NewGuid();
        var filters = new PlantListFilters { Room = room, Spot = Guid.NewGuid() };

        Assert.Equal($"room={room:D}&spot={filters.Spot:D}", PlantListFilters.Write(filters));
    }
}
