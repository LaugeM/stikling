using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class ExperimentLabelsTests
{
    private static readonly DateOnly Started = new(2026, 3, 10);
    private static readonly DateOnly Today = new(2026, 9, 20);

    // The words a row is built from, in a language of their own so the test reads what the helper does
    private static readonly ExperimentWords Words = new(
        medium => medium.ToString(),
        type => type.ToString(),
        aid => aid.ToString(),
        hours => hours is > 0 ? $"{hours} h" : "no drying");

    private static readonly Place LivingRoom = new() { Name = "Living room" };
    private static readonly Place Kitchen = new() { Name = "Kitchen" };
    private static readonly Places Rooms = new([LivingRoom, Kitchen]);

    private static Propagation Batch(GrowingMedium medium, string nickname, Action<Propagation>? change = null)
    {
        var batch = new Propagation
        {
            Nickname = nickname,
            Experiment = "Test",
            Medium = medium,
            StartedOn = Started
        };
        change?.Invoke(batch);
        return batch;
    }

    private static IReadOnlyDictionary<Guid, string> Labels(params Propagation[] batches)
    {
        var group = Experiments.Group(batches, Today).Single();
        return ExperimentLabels.For(group, Rooms, Words);
    }

    [Fact]
    public void Batches_in_a_medium_each_are_labelled_by_the_medium()
    {
        var water = Batch(GrowingMedium.Water, "One");
        var perlite = Batch(GrowingMedium.Perlite, "Two");

        var labels = Labels(water, perlite);

        Assert.Equal("Water", labels[water.Id]);
        Assert.Equal("Perlite", labels[perlite.Id]);
    }

    [Fact]
    public void Batches_in_one_medium_lead_with_the_room_they_stood_in()
    {
        var here = Batch(GrowingMedium.Soil, "One", p => p.PlaceId = LivingRoom.Id);
        var there = Batch(GrowingMedium.Soil, "Two", p => p.PlaceId = Kitchen.Id);

        var labels = Labels(here, there);

        Assert.Equal("Living room · Soil", labels[here.Id]);
        Assert.Equal("Kitchen · Soil", labels[there.Id]);
    }

    [Fact]
    public void Batches_in_one_medium_lead_with_the_type_when_the_room_is_the_same()
    {
        var cutting = Batch(GrowingMedium.Perlite, "One", p => p.PlaceId = LivingRoom.Id);
        var seed = Batch(GrowingMedium.Perlite, "Two", p => { p.PlaceId = LivingRoom.Id; p.Type = PropagationType.Seed; });

        var labels = Labels(cutting, seed);

        Assert.Equal("Cutting · Perlite", labels[cutting.Id]);
        Assert.Equal("Seed · Perlite", labels[seed.Id]);
    }

    [Fact]
    public void Batches_in_one_medium_lead_with_the_rooting_aid_when_nothing_else_differs()
    {
        var powder = Batch(GrowingMedium.Sphagnum, "One", p => p.RootingAids = [RootingAid.RootingPowder]);
        var gel = Batch(GrowingMedium.Sphagnum, "Two", p => p.RootingAids = [RootingAid.RootingGel]);

        var labels = Labels(powder, gel);

        Assert.Equal("RootingPowder · Sphagnum", labels[powder.Id]);
        Assert.Equal("RootingGel · Sphagnum", labels[gel.Id]);
    }

    [Fact]
    public void Batches_in_one_medium_with_nothing_else_to_tell_them_apart_are_labelled_by_their_name()
    {
        var one = Batch(GrowingMedium.Leca, "One");
        var other = Batch(GrowingMedium.Leca, "Two");

        var labels = Labels(one, other);

        Assert.Equal("One · Leca", labels[one.Id]);
        Assert.Equal("Two · Leca", labels[other.Id]);
    }

    [Fact]
    public void A_batch_sharing_its_medium_with_only_some_of_the_others_keeps_the_medium_first()
    {
        var water = Batch(GrowingMedium.Water, "One", p => p.PlaceId = LivingRoom.Id);
        var soil = Batch(GrowingMedium.Soil, "Two", p => p.PlaceId = LivingRoom.Id);
        var otherSoil = Batch(GrowingMedium.Soil, "Three", p => p.PlaceId = Kitchen.Id);

        var labels = Labels(water, soil, otherSoil);

        // The medium tells the water batch apart from the rest, so it leads
        Assert.Equal("Water · Living room", labels[water.Id]);
        Assert.Equal("Soil · Living room", labels[soil.Id]);
        Assert.Equal("Soil · Kitchen", labels[otherSoil.Id]);
    }

    [Fact]
    public void Two_batches_that_differ_in_nothing_but_their_name_read_apart()
    {
        var one = Batch(GrowingMedium.CormRiser, "One", p => p.DriedForHours = null);
        var other = Batch(GrowingMedium.CormRiser, "Two", p => p.DriedForHours = 24);

        var labels = Labels(one, other);

        Assert.Equal("no drying · CormRiser", labels[one.Id]);
        Assert.Equal("24 h · CormRiser", labels[other.Id]);
    }
}
