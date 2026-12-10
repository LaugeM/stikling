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

        await service.SetNameNoteAsync(empty.Id, "  W&H 170 ");
        await service.SetNameNoteAsync(filled.Id, "W&H 170");

        Assert.Equal("W&H 170", plants.Plants[empty.Id].NameNote);
        Assert.Equal("Mine 1", plants.Plants[filled.Id].NameNote);
    }

    [Fact]
    public async Task Setting_a_name_note_checks_the_stored_plant_not_one_read_earlier()
    {
        var plants = new FakePlantRepository();
        var plant = new Plant { Nickname = "Hoya" };
        await plants.SaveAsync(plant);
        // A sync brings in a note written on another device after the page read the plant
        plants.Plants[plant.Id] = new Plant { Id = plant.Id, Nickname = "Hoya", NameNote = "Mine 1" };
        var service = new PlantService(plants, new FakeTimelineRepository(), new FixedTime(Now));

        await service.SetNameNoteAsync(plant.Id, "W&H 170");

        Assert.Equal("Mine 1", plants.Plants[plant.Id].NameNote);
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

        await service.SetNameNoteAsync(empty.Id, "W&H 170");
        await service.SetNameNoteAsync(filled.Id, "W&H 170");

        Assert.Equal("W&H 170", propagations.Propagations[empty.Id].NameNote);
        Assert.Equal("Mine 1", propagations.Propagations[filled.Id].NameNote);
    }

    // A seed lot of a cross, a propagation sown from it, and the plant potted up from that, so the seedling's
    // seed parent is the cross's pod parent and its pollen parent is found through the lot
    private sealed record Sown(Cross Cross, SeedLot Lot, Propagation Sowing, Plant Seedling)
    {
        public LineageCrossings Crossings => new([Sowing], [Lot], [Cross]);

        public Plant[] With(params Plant[] others) => [.. others, Seedling];
    }

    private static Sown SownFrom(Plant seedParent, Plant? pollenParent, string? pollenName = null)
    {
        var cross = new Cross
        {
            PodParentPlantId = seedParent.Id,
            PollenParentPlantId = pollenParent?.Id,
            PollenParentName = pollenName,
            PollinatedOn = new DateOnly(2026, 5, 1)
        };
        var lot = new SeedLot { CrossId = cross.Id };
        var sowing = new Propagation
        {
            Nickname = "Sowing", StartedOn = new DateOnly(2026, 6, 1), ParentPlantId = seedParent.Id, SeedLotId = lot.Id
        };
        var seedling = new Plant
        {
            Nickname = "Seedling", ParentPlantId = seedParent.Id, FromPropagationId = sowing.Id
        };
        return new Sown(cross, lot, sowing, seedling);
    }

    [Fact]
    public void A_guessed_parent_carries_nothing_for_a_plant()
    {
        var grand = Wild("Grand", "Sumatra W&H 170");
        var parent = Child("Parent", grand);
        var cutting = Child("Cutting", parent);
        cutting.ParentIsGuess = true;

        var origin = LineageOrigins.For(cutting, [grand, parent, cutting]);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_guessed_parent_carries_nothing_for_a_propagation()
    {
        var parent = Wild("Parent", "Sumatra W&H 170");
        var propagation = new Propagation { Nickname = "Cuttings", ParentPlantId = parent.Id, ParentIsGuess = true };

        var origin = LineageOrigins.For(propagation, [parent]);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_guess_further_up_stops_the_walk_there()
    {
        var wild = Wild("Wild", "Borneo 9");
        var guessed = Child("Guessed", wild);
        var parent = Child("Parent", guessed, "Java 3");
        guessed.ParentIsGuess = true;
        var cutting = Child("Cutting", parent);

        var origin = LineageOrigins.For(cutting, [wild, guessed, parent, cutting]);

        // The parent and the guessed plant are certain links, so their notes count. The guessed link to the wild plant does not
        Assert.Null(origin.WildSource);
        Assert.Equal("Java 3", origin.CarriedNote);
        Assert.Equal("Java 3", origin.Code);
    }

    [Fact]
    public void Sharing_a_code_leaves_out_a_plant_whose_only_link_to_it_is_a_guess()
    {
        var wild = Wild("Wild", "W&H 170");
        var cutting = Child("Cutting", wild);
        cutting.ParentIsGuess = true;

        var shared = LineageOrigins.SharingCode("W&H 170", [wild, cutting]);

        Assert.Equal([wild], shared);
    }

    [Fact]
    public void A_seedling_of_a_self_follows_its_one_parent()
    {
        var parent = Wild("Parent", "W&H 170");
        var sown = SownFrom(parent, parent);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(parent), sown.Crossings);

        Assert.Same(parent, origin.WildSource);
        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_seedling_with_no_pollen_parent_recorded_follows_its_one_parent()
    {
        var parent = Wild("Parent", "W&H 170");
        var sown = SownFrom(parent, null);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(parent), sown.Crossings);

        Assert.Same(parent, origin.WildSource);
        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_seedling_with_no_cross_at_all_follows_its_one_parent()
    {
        var parent = Wild("Parent", "W&H 170");
        var sown = SownFrom(parent, null);
        sown.Sowing.SeedLotId = null;

        var origin = LineageOrigins.For(sown.Seedling, sown.With(parent), sown.Crossings);

        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_cross_of_two_different_codes_carries_no_code_but_is_wild_when_both_are()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Equal(new LineageOrigin(seed, null, null), origin);
    }

    [Fact]
    public void A_cross_where_only_the_seed_parent_has_a_code_carries_nothing()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = new Plant { Nickname = "Pollen" };
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_cross_of_two_plants_with_the_same_code_carries_that_code_as_wild_when_both_are_wild()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", " w&h  170");
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Same(seed, origin.WildSource);
        Assert.Equal("W&H 170", origin.CarriedNote);
        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_cross_with_the_same_code_is_not_wild_unless_both_sides_trace_to_wild_material()
    {
        var wildGrand = Wild("Wild", "W&H 170");
        var seed = Child("Seed", wildGrand);
        var pollen = new Plant { Nickname = "Pollen", NameNote = "W&H 170" };
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(wildGrand, seed, pollen), sown.Crossings);

        Assert.Null(origin.WildSource);
        Assert.Equal("W&H 170", origin.Code);
        Assert.Equal("W&H 170", origin.CarriedNote);
    }

    [Fact]
    public void Both_sides_of_a_cross_can_reach_their_code_through_their_own_lines()
    {
        var wildA = Wild("A", "W&H 170");
        var wildB = Wild("B", "W&H 170");
        var seed = Child("Seed", wildA);
        var pollen = Child("Pollen", wildB);
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(wildA, wildB, seed, pollen), sown.Crossings);

        Assert.Same(wildA, origin.WildSource);
        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_pollen_parent_that_is_only_a_name_carries_nothing()
    {
        var seed = Wild("Seed", "W&H 170");
        var sown = SownFrom(seed, null, "Someone's plant W&H 170");

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed), sown.Crossings);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_pollen_parent_that_is_gone_carries_nothing()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 170");
        pollen.DeletedAt = Now;
        var sown = SownFrom(seed, pollen);

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void A_deleted_cross_leaves_the_seed_parent_alone()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var sown = SownFrom(seed, pollen);
        sown.Cross.DeletedAt = Now;

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void The_cross_rule_holds_further_up_the_line()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var sown = SownFrom(seed, pollen);
        var cutting = Child("Cutting", sown.Seedling);
        var cuttingOfThat = Child("Cutting of cutting", cutting);

        var all = sown.With(seed, pollen).Append(cutting).Append(cuttingOfThat).ToArray();
        var origin = LineageOrigins.For(cuttingOfThat, all, sown.Crossings);

        Assert.Equal(new LineageOrigin(seed, null, null), origin);
    }

    [Fact]
    public void The_cross_rule_holds_further_up_the_line_when_the_codes_match()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 170");
        var sown = SownFrom(seed, pollen);
        var cutting = Child("Cutting", sown.Seedling);

        var origin = LineageOrigins.For(cutting, sown.With(seed, pollen).Append(cutting).ToArray(), sown.Crossings);

        Assert.Same(seed, origin.WildSource);
        Assert.Equal("W&H 170", origin.Code);
    }

    [Fact]
    public void A_seedlings_own_note_counts_even_when_its_cross_carries_nothing()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var sown = SownFrom(seed, pollen);
        sown.Seedling.NameNote = "Mine 5";

        var origin = LineageOrigins.For(sown.Seedling, sown.With(seed, pollen), sown.Crossings);

        Assert.Equal("Mine 5", origin.Code);
        Assert.Null(origin.CarriedNote);
    }

    [Fact]
    public void A_propagation_sown_from_a_cross_follows_the_same_rule()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var sown = SownFrom(seed, pollen);
        var matching = Wild("Matching", "W&H 170");
        var matchingSown = SownFrom(seed, matching);

        var differing = LineageOrigins.For(sown.Sowing, [seed, pollen], sown.Crossings);
        var same = LineageOrigins.For(matchingSown.Sowing, [seed, matching], matchingSown.Crossings);

        Assert.Equal(new LineageOrigin(seed, null, null), differing);
        Assert.Equal("W&H 170", same.Code);
        Assert.Same(seed, same.WildSource);
    }

    [Fact]
    public void A_cross_in_a_loop_in_bad_data_ends()
    {
        var a = Wild("A", "W&H 170");
        var b = Wild("B", "W&H 170");
        var sown = SownFrom(a, b);
        // The pollen parent is the seedling itself, and the seed parent comes from the seedling
        sown.Cross.PollenParentPlantId = sown.Seedling.Id;
        a.ParentPlantId = sown.Seedling.Id;

        var origin = LineageOrigins.For(sown.Seedling, sown.With(a, b), sown.Crossings);

        Assert.Equal(new LineageOrigin(null, null, null), origin);
    }

    [Fact]
    public void Sharing_a_code_follows_the_guess_and_cross_rules()
    {
        var seed = Wild("Seed", "W&H 170");
        var pollen = Wild("Pollen", "W&H 171");
        var crossed = SownFrom(seed, pollen);
        var selfed = SownFrom(seed, seed);
        selfed.Seedling.Nickname = "Selfed";
        var guessed = Child("Guessed", seed);
        guessed.ParentIsGuess = true;
        var crossings = new LineageCrossings([crossed.Sowing, selfed.Sowing], [crossed.Lot, selfed.Lot], [crossed.Cross, selfed.Cross]);
        Plant[] all = [seed, pollen, crossed.Seedling, selfed.Seedling, guessed];

        var shared = LineageOrigins.SharingCode("W&H 170", all, null, crossings);

        Assert.Equal(["Seed", "Selfed"], shared.Select(p => p.Nickname));
    }

    [Fact]
    public void Sharing_a_code_stays_quick_with_thousands_of_plants_and_crosses()
    {
        var plants = new List<Plant>();
        var propagations = new List<Propagation>();
        var lots = new List<SeedLot>();
        var crosses = new List<Cross>();
        var founder = Wild("Founder", "W&H 170");
        var other = Wild("Other", "W&H 170");
        plants.Add(founder);
        plants.Add(other);
        var line = founder;
        // A long line where every generation is a cross of the line with a plant of the same code, so a walk
        // that did the work again for every plant and every side would take far too long
        for (var i = 0; i < 3000; i++)
        {
            var sown = SownFrom(line, i % 2 == 0 ? other : founder);
            sown.Seedling.Nickname = $"Plant {i}";
            plants.Add(sown.Seedling);
            propagations.Add(sown.Sowing);
            lots.Add(sown.Lot);
            crosses.Add(sown.Cross);
            if (i % 50 == 0)
                line = sown.Seedling;
        }
        var crossings = new LineageCrossings(propagations, lots, crosses);

        var watch = System.Diagnostics.Stopwatch.StartNew();
        var shared = LineageOrigins.SharingCode("W&H 170", plants, null, crossings);
        watch.Stop();

        Assert.Equal(3002, shared.Count);
        Assert.True(watch.Elapsed < TimeSpan.FromSeconds(5), $"Took {watch.Elapsed}");
    }
}
