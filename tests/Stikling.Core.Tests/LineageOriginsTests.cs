using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests;

public class LineageOriginsTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 1, 12, 0, 0, TimeSpan.Zero);

    private static Plant Wild(string name, string? note = null) =>
        new() { Nickname = name, RaisedAs = RaisedAs.WildCollected, NameNote = note };

    private static Plant Child(string name, Plant parent, string? note = null) =>
        new() { Nickname = name, Origin = PlantOrigin.Propagated, ParentPlantId = parent.Id, NameNote = note };

    [Fact]
    public void A_wild_grandparent_is_found_through_a_parent_that_is_not_wild()
    {
        var grand = Wild("Grand", "Sumatra W&H 170");
        var parent = Child("Parent", grand);
        var cutting = Child("Cutting", parent);

        var origin = LineageOrigins.For(cutting, [grand, parent, cutting]);

        Assert.Same(grand, origin.WildSource);
        Assert.Equal("Sumatra W&H 170", origin.CarriedNote);
        Assert.Equal("Sumatra W&H 170", origin.Code);
    }

    [Fact]
    public void A_wild_collected_plant_is_not_its_own_wild_source()
    {
        var plant = Wild("Wild", "Sumatra");

        var origin = LineageOrigins.For(plant, [plant]);

        Assert.Null(origin.WildSource);
        Assert.Null(origin.CarriedNote);
    }

    [Fact]
    public void The_nearest_note_is_carried()
    {
        var grand = Wild("Grand", "Sumatra");
        var parent = Child("Parent", grand, " Java   ridge ");
        var cutting = Child("Cutting", parent, "Mine");

        var origin = LineageOrigins.For(cutting, [grand, parent, cutting]);

        Assert.Equal("Java ridge", origin.CarriedNote);
    }

    [Fact]
    public void A_deleted_parent_stops_the_walk()
    {
        var grand = Wild("Grand", "Sumatra W&H 170");
        var parent = Child("Parent", grand);
        parent.DeletedAt = Now;
        var cutting = Child("Cutting", parent);

        var origin = LineageOrigins.For(cutting, [grand, parent, cutting]);

        Assert.Null(origin.WildSource);
        Assert.Null(origin.CarriedNote);
        Assert.Null(origin.Code);
    }

    [Fact]
    public void A_deleted_wild_parent_gives_nothing()
    {
        var parent = Wild("Parent", "Sumatra 1");
        parent.DeletedAt = Now;
        var cutting = Child("Cutting", parent);

        var origin = LineageOrigins.For(cutting, [parent, cutting]);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_missing_parent_ends_the_walk()
    {
        var cutting = new Plant { Nickname = "Cutting", ParentPlantId = Guid.NewGuid() };

        var origin = LineageOrigins.For(cutting, [cutting]);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_loop_in_bad_data_ends_and_returns_what_was_found()
    {
        var a = new Plant { Nickname = "A" };
        var b = Wild("B", "Borneo 7");
        a.ParentPlantId = b.Id;
        b.ParentPlantId = a.Id;

        var origin = LineageOrigins.For(a, [a, b]);

        Assert.Same(b, origin.WildSource);
        Assert.Equal("Borneo 7", origin.Code);
    }

    [Fact]
    public void A_propagations_parent_plant_counts()
    {
        var parent = Wild("Parent", "Sumatra W&H 170");
        var propagation = new Propagation { Nickname = "Cuttings", ParentPlantId = parent.Id };

        var origin = LineageOrigins.For(propagation, [parent]);

        Assert.Same(parent, origin.WildSource);
        Assert.Equal("Sumatra W&H 170", origin.CarriedNote);
    }

    [Fact]
    public void A_locality_alone_is_not_a_code()
    {
        Assert.Null(LineageOrigins.CodeKey("Sumatra"));
        Assert.Null(LineageOrigins.CodeKey("  "));
        Assert.Null(LineageOrigins.CodeKey(null));
    }

    [Fact]
    public void Codes_written_the_same_way_match_whatever_the_case_and_spacing()
    {
        Assert.Equal(LineageOrigins.CodeKey("W&H 170"), LineageOrigins.CodeKey(" w&h  170 "));
    }

    [Fact]
    public void An_own_code_beats_the_parents_and_an_own_locality_inherits_one()
    {
        var parent = Wild("Parent", "Sumatra W&H 170");
        var own = Child("Own", parent, "Borneo 9");
        var locality = Child("Locality", parent, "Sumatra");
        var all = new[] { parent, own, locality };

        Assert.Equal("Borneo 9", LineageOrigins.For(own, all).Code);
        Assert.Equal("Sumatra W&H 170", LineageOrigins.For(locality, all).Code);
    }

    [Fact]
    public void Sharing_a_code_includes_a_cutting_that_only_inherits_it()
    {
        var parent = Wild("Parent", "W&H 170");
        var cutting = Child("Cutting", parent);
        var other = Wild("Other", "w&h  170");
        var unrelated = Wild("Unrelated", "W&H 171");

        var shared = LineageOrigins.SharingCode("W&H 170", [parent, cutting, other, unrelated]);

        Assert.Equal(["Cutting", "Other", "Parent"], shared.Select(p => p.Nickname));
    }

    [Fact]
    public void Sharing_a_code_leaves_out_deleted_elsewhere_and_the_excepted_plant()
    {
        var kept = Wild("Kept", "W&H 170");
        var deleted = Wild("Deleted", "W&H 170");
        deleted.DeletedAt = Now;
        var away = Wild("Away", "W&H 170");
        away.LivesElsewhere = true;
        var me = Wild("Me", "W&H 170");

        var shared = LineageOrigins.SharingCode("W&H 170", [kept, deleted, away, me], me.Id);

        Assert.Equal([kept], shared);
    }

    [Fact]
    public void The_filter_narrows_to_the_plants_sharing_a_code()
    {
        var a = Wild("A", "W&H 170");
        var b = Wild("B", "W&H 5");

        var shown = new PlantFilter(CodeIds: new HashSet<Guid> { a.Id }).Apply([a, b]).ToList();

        Assert.Equal([a], shown);
    }

    [Fact]
    public async Task Setting_a_name_note_fills_an_empty_one_and_leaves_an_existing_one()
    {
        var plants = new FakePlantRepository();
        var empty = new Plant { Nickname = "Empty" };
        var filled = new Plant { Nickname = "Filled", NameNote = "Mine 1" };
        await plants.SaveAsync(empty);
        await plants.SaveAsync(filled);
        var service = new PlantService(plants, new FakeTimelineRepository(), new FixedTime(Now));

        await service.SetNameNoteAsync(empty, "  W&H 170 ");
        await service.SetNameNoteAsync(filled, "W&H 170");

        Assert.Equal("W&H 170", plants.Plants[empty.Id].NameNote);
        Assert.Equal("Mine 1", plants.Plants[filled.Id].NameNote);
    }

    [Fact]
    public async Task Setting_a_propagations_name_note_fills_an_empty_one_and_leaves_an_existing_one()
    {
        var propagations = new FakePropagationRepository();
        var empty = new Propagation { Nickname = "Empty", StartedOn = new DateOnly(2026, 11, 1) };
        var filled = new Propagation { Nickname = "Filled", StartedOn = new DateOnly(2026, 11, 1), NameNote = "Mine 1" };
        await propagations.SaveAsync(empty);
        await propagations.SaveAsync(filled);
        var service = new PropagationService(propagations, new FakePlantRepository(), new FakeTimelineRepository(),
            new FakePropagationCareLogRepository(), new FakeCareLogRepository(), new FakePhotoRepository(), new FixedTime(Now));

        await service.SetNameNoteAsync(empty, "W&H 170");
        await service.SetNameNoteAsync(filled, "W&H 170");

        Assert.Equal("W&H 170", propagations.Propagations[empty.Id].NameNote);
        Assert.Equal("Mine 1", propagations.Propagations[filled.Id].NameNote);
    }
}
