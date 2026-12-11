using System.Text.Json;

using Stikling.Core.Models;

using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

/// <summary>Good months: the months picked for each kind of care, and the words for them.</summary>
public class GoodMonthsTests
{
    private static Plant Monstera() => new() { Nickname = "Monstera", Genus = "Monstera", Species = "deliciosa" };

    [Fact]
    public void Set_sorts_dedupes_and_drops_months_out_of_range()
    {
        var plant = Monstera();

        GoodMonths.Set(plant, GoodMonthKind.Cuttings, [5, 3, 3, 0, 13, 4]);

        Assert.Equal([3, 4, 5], GoodMonths.Of(plant, GoodMonthKind.Cuttings));
    }

    [Fact]
    public void Set_leaves_the_other_kinds_and_an_unknown_kind_alone()
    {
        var plant = Monstera();
        plant.GoodMonths = new() { ["Misting"] = [7], ["Pruning"] = [2] };

        GoodMonths.Set(plant, GoodMonthKind.Cuttings, [3, 4]);

        Assert.Equal([3, 4], GoodMonths.Of(plant, GoodMonthKind.Cuttings));
        Assert.Equal([2], GoodMonths.Of(plant, GoodMonthKind.Pruning));
        Assert.Equal([7], plant.GoodMonths!["Misting"]);
    }

    [Fact]
    public void Removing_the_last_kind_gives_no_map()
    {
        var plant = Monstera();
        GoodMonths.Set(plant, GoodMonthKind.Dividing, [1]);

        GoodMonths.Set(plant, GoodMonthKind.Dividing, []);

        Assert.Null(plant.GoodMonths);
        Assert.False(GoodMonths.HasAny(plant));
    }

    [Fact]
    public void A_json_round_trip_keeps_an_unknown_kind()
    {
        var plant = Monstera();
        GoodMonths.Set(plant, GoodMonthKind.Repotting, [6, 7]);
        plant.GoodMonths!["Misting"] = [8];

        var json = JsonSerializer.Serialize(plant);
        var back = JsonSerializer.Deserialize<Plant>(json)!;

        Assert.Equal([6, 7], GoodMonths.Of(back, GoodMonthKind.Repotting));
        Assert.Equal([8], back.GoodMonths!["Misting"]);
    }

    [Fact]
    public void Copy_and_Duplicate_share_no_list_with_the_original()
    {
        var plant = Monstera();
        GoodMonths.Set(plant, GoodMonthKind.Cuttings, [3, 4]);

        var copy = plant.Copy();
        var duplicate = plant.Duplicate();
        GoodMonths.Set(copy, GoodMonthKind.Cuttings, [9]);
        GoodMonths.Set(duplicate, GoodMonthKind.Repotting, [5]);

        Assert.Equal([3, 4], GoodMonths.Of(plant, GoodMonthKind.Cuttings));
        Assert.Empty(GoodMonths.Of(plant, GoodMonthKind.Repotting));
        Assert.Equal([9], GoodMonths.Of(copy, GoodMonthKind.Cuttings));
        Assert.Empty(GoodMonths.Of(copy, GoodMonthKind.Repotting));
        Assert.Equal([3, 4], GoodMonths.Of(duplicate, GoodMonthKind.Cuttings));
        Assert.Equal([5], GoodMonths.Of(duplicate, GoodMonthKind.Repotting));
    }

    [Fact]
    public void In_counts_only_plants_still_in_the_collection_and_skips_gone_ones()
    {
        var kept = Monstera();
        GoodMonths.Set(kept, GoodMonthKind.Cuttings, [3]);
        var alsoKept = Monstera();
        GoodMonths.Set(alsoKept, GoodMonthKind.Cuttings, [3, 4]);
        var sold = Monstera();
        sold.Status = PlantStatus.Sold;
        GoodMonths.Set(sold, GoodMonthKind.Cuttings, [3]);
        var deleted = Monstera();
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;
        GoodMonths.Set(deleted, GoodMonthKind.Repotting, [3]);

        var result = GoodMonths.In(3, [kept, alsoKept, sold, deleted]);

        var count = Assert.Single(result);
        Assert.Equal(GoodMonthKind.Cuttings, count.Kind);
        Assert.Equal(2, count.Plants);
    }

    [Fact]
    public void Suits_reads_one_month()
    {
        var plant = Monstera();
        GoodMonths.Set(plant, GoodMonthKind.Pruning, [4, 5]);

        Assert.True(GoodMonths.Suits(plant, GoodMonthKind.Pruning, 5));
        Assert.False(GoodMonths.Suits(plant, GoodMonthKind.Pruning, 6));
        Assert.False(GoodMonths.Suits(plant, GoodMonthKind.Dividing, 4));
    }

    [Theory]
    [InlineData(GoodMonthKind.Cuttings, "Cuttings", "cuttings")]
    [InlineData(GoodMonthKind.Repotting, "Repotting", "repotting")]
    [InlineData(GoodMonthKind.Pruning, "Pruning", "pruning")]
    [InlineData(GoodMonthKind.Dividing, "Dividing", "dividing")]
    public void Kind_names_are_the_care_in_the_captial_and_lowercase(GoodMonthKind kind, string name, string lower)
    {
        Assert.Equal(name, GoodMonthsText.KindName(kind));
        Assert.Equal(lower, GoodMonthsText.KindNameLower(kind));
    }

    [Theory]
    [InlineData(new[] { 3, 4, 5 }, "Mar–May")]
    [InlineData(new[] { 11, 12, 1, 2 }, "Nov–Feb")]
    [InlineData(new[] { 12, 1 }, "Dec, Jan")]
    [InlineData(new[] { 2, 3, 4, 6 }, "Feb–Apr, Jun")]
    [InlineData(new[] { 3, 5 }, "Mar, May")]
    [InlineData(new[] { 6 }, "Jun")]
    [InlineData(new[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12 }, "All year")]
    [InlineData(new int[0], "")]
    public void Months_are_written_as_text_with_ranges(int[] months, string expected) =>
        Assert.Equal(expected, GoodMonthsText.Months(months));

    [Fact]
    public void MonthsOf_reads_the_months_of_one_plant()
    {
        var plant = Monstera();
        GoodMonths.Set(plant, GoodMonthKind.Pruning, [4, 5, 6]);

        Assert.Equal("Apr–Jun", GoodMonthsText.MonthsOf(plant, GoodMonthKind.Pruning));
        Assert.Equal("", GoodMonthsText.MonthsOf(plant, GoodMonthKind.Dividing));
    }
}
