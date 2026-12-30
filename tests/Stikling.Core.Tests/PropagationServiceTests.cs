using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests;

public class PropagationServiceTests
{
    private static readonly DateTimeOffset Now = new(2026, 9, 19, 18, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 9, 19);

    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FakePropagationCareLogRepository propagationCare = new();
    private readonly FakeCareLogRepository plantCare = new();
    private readonly FakePhotoRepository photos = new();
    private readonly PropagationService service;

    private static readonly FakePlaceRepository Places = new();

    private readonly Plant parent = new() { Nickname = "Big alocasia", Genus = "Alocasia", Species = "zebrina", PlaceId = Places.IdOf("Living room") };

    public PropagationServiceTests()
    {
        service = new PropagationService(propagations, plants, timeline, propagationCare, plantCare, photos, new FixedTime(Now));
        plants.Plants[parent.Id] = parent;
    }

    private static string Label(Enum value) => value switch
    {
        GrowingMedium.Leca => "LECA",
        _ => value.ToString()
    };

    private IEnumerable<TimelineEntry> HistoryOf(Guid id) => timeline.Entries.Where(e => e.SubjectId == id);

    private async Task<Propagation> StartCormsAsync(int count = 3)
    {
        var corms = service.StartFrom(parent);
        corms.Type = PropagationType.Corm;
        corms.Medium = GrowingMedium.Leca;
        corms.InitialCount = count;
        await service.CreateAsync(corms, Label);
        return corms;
    }

    [Fact]
    public async Task Create_with_photos_makes_the_newest_the_cover_and_writes_their_entries()
    {
        var old = new Photo { SubjectType = SubjectType.Propagation, TakenAt = new(2026, 9, 10, 9, 0, 0, TimeSpan.Zero) };
        var recent = new Photo { SubjectType = SubjectType.Propagation, TakenAt = Now.AddHours(-1) };
        var cuttings = service.StartFrom(parent);
        cuttings.StartedOn = new DateOnly(2026, 9, 10);

        await service.CreateAsync(cuttings, Label, [recent, old]);

        Assert.Equal(recent.Id, cuttings.CoverPhotoId);
        Assert.Equal(
            [old.TakenAt, recent.TakenAt],
            HistoryOf(cuttings.Id).Where(e => e.Kind == TimelineKind.Photo).Select(e => e.OccurredAt).Order());
        Assert.Equal(1, HistoryOf(cuttings.Id).Count(e => e.Kind == TimelineKind.Created));
    }

    [Fact]
    public async Task Create_puts_the_started_entry_before_a_photo_taken_earlier_the_same_day()
    {
        var morning = new DateTimeOffset(2026, 9, 10, 9, 0, 0, TimeSpan.Zero);
        var photo = new Photo { SubjectType = SubjectType.Propagation, TakenAt = morning };
        var cuttings = service.StartFrom(parent);
        cuttings.StartedOn = new DateOnly(2026, 9, 10);

        await service.CreateAsync(cuttings, Label, [photo]);

        var started = Assert.Single(HistoryOf(cuttings.Id), e => e.Kind == TimelineKind.Created);
        Assert.True(started.OccurredAt < morning);
        Assert.Equal(new DateOnly(2026, 9, 10), new FixedTime(Now).LocalDay(started.OccurredAt));
    }

    [Fact]
    public async Task Create_without_photos_has_no_cover_and_only_the_started_entry()
    {
        var cuttings = service.StartFrom(parent);

        await service.CreateAsync(cuttings, Label);

        Assert.Null(cuttings.CoverPhotoId);
        var entry = Assert.Single(HistoryOf(cuttings.Id));
        Assert.Equal(TimelineKind.Created, entry.Kind);
    }

    [Fact]
    public async Task Create_run_twice_adds_the_history_once()
    {
        var first = new Photo { SubjectType = SubjectType.Propagation, TakenAt = Now.AddDays(-2) };
        var second = new Photo { SubjectType = SubjectType.Propagation, TakenAt = Now.AddHours(-1) };
        var cuttings = service.StartFrom(parent);

        await service.CreateAsync(cuttings, Label, [first, second]);
        await service.CreateAsync(cuttings, Label, [first, second]);

        Assert.Single(propagations.Propagations);
        Assert.Equal(1, HistoryOf(cuttings.Id).Count(e => e.Kind == TimelineKind.Created));
        Assert.Equal(2, HistoryOf(cuttings.Id).Count(e => e.Kind == TimelineKind.Photo));
        Assert.Equal(1, HistoryOf(parent.Id).Count(e => e.Kind == TimelineKind.Propagated && e.RelatedId == cuttings.Id));
    }

    [Fact]
    public async Task Moving_away_from_soil_clears_the_mix()
    {
        var mix = Guid.NewGuid();
        var cuttings = service.StartFrom(parent);
        cuttings.Medium = GrowingMedium.Soil;
        cuttings.SoilMixId = mix;
        await service.CreateAsync(cuttings, Label);
        Assert.Equal(mix, propagations.Propagations[cuttings.Id].SoilMixId);

        var before = cuttings.Copy();
        cuttings.Medium = GrowingMedium.Water;
        await service.UpdateAsync(before, cuttings, Label);

        Assert.Null(propagations.Propagations[cuttings.Id].SoilMixId);
    }

    [Fact]
    public async Task Potting_up_into_soil_uses_the_mix_picked_on_the_form()
    {
        var mix = Guid.NewGuid();
        var cuttings = service.StartFrom(parent);
        cuttings.Medium = GrowingMedium.Soil;
        await service.CreateAsync(cuttings, Label);

        var made = await service.PotUpAsync(cuttings, new PotUpRequest(1, Today, Medium: GrowingMedium.Soil, SoilMixId: mix));

        Assert.Equal(mix, made[0].SoilMixId);
    }

    [Fact]
    public async Task Potting_up_with_the_mix_cleared_leaves_the_plant_without_one()
    {
        var cuttings = service.StartFrom(parent);
        cuttings.Medium = GrowingMedium.Soil;
        cuttings.SoilMixId = Guid.NewGuid();
        await service.CreateAsync(cuttings, Label);

        var made = await service.PotUpAsync(cuttings, new PotUpRequest(1, Today, Medium: GrowingMedium.Soil));

        Assert.Null(made[0].SoilMixId);
    }

    [Fact]
    public async Task Potting_up_into_something_other_than_soil_leaves_the_mix_behind()
    {
        var cuttings = service.StartFrom(parent);
        cuttings.Medium = GrowingMedium.Soil;
        cuttings.SoilMixId = Guid.NewGuid();
        await service.CreateAsync(cuttings, Label);

        var made = await service.PotUpAsync(cuttings, new PotUpRequest(1, Today, Medium: GrowingMedium.Leca));

        Assert.Null(made[0].SoilMixId);
    }

    [Fact]
    public void Start_from_copies_names_and_room_from_the_parent()
    {
        var corms = service.StartFrom(parent);

        Assert.Equal(parent.Id, corms.ParentPlantId);
        Assert.Equal("Alocasia zebrina", corms.DisplayName);
        Assert.Null(corms.Nickname);
        Assert.Equal(parent.PlaceId, corms.PlaceId);
        Assert.Equal(Today, corms.StartedOn);
    }

    [Fact]
    public void Start_from_keeps_the_nickname_when_the_parent_has_no_genus()
    {
        var cutting = service.StartFrom(new Plant { Nickname = "Kitchen basil" });

        Assert.Equal("Kitchen basil", cutting.Nickname);
        Assert.Empty(cutting.Validate(Today));
    }

    [Fact]
    public async Task Create_records_the_start_on_the_propagation_and_the_parent()
    {
        var corms = await StartCormsAsync();

        Assert.Same(corms, propagations.Propagations[corms.Id]);

        var started = Assert.Single(HistoryOf(corms.Id));
        Assert.Equal(TimelineKind.Created, started.Kind);
        Assert.Equal("Started 3× corm in LECA", started.Text);

        var onParent = Assert.Single(HistoryOf(parent.Id));
        Assert.Equal(TimelineKind.Propagated, onParent.Kind);
        Assert.Equal("3× corm in LECA", onParent.Text);
        Assert.Equal(SubjectType.Propagation, onParent.RelatedType);
        Assert.Equal(corms.Id, onParent.RelatedId);
    }

    [Fact]
    public async Task Create_without_a_parent_only_writes_its_own_history()
    {
        var seeds = new Propagation { Genus = "Laurus", Species = "nobilis", Type = PropagationType.Seed, Medium = GrowingMedium.Soil, InitialCount = 5, StartedOn = new DateOnly(2026, 3, 1), Source = "Seed shop" };

        await service.CreateAsync(seeds, Label);

        var entry = Assert.Single(timeline.Entries);
        Assert.Equal(seeds.Id, entry.SubjectId);
        Assert.Equal(new DateOnly(2026, 3, 1), DateOnly.FromDateTime(entry.OccurredAt.UtcDateTime));
    }

    [Fact]
    public async Task Stage_change_is_recorded()
    {
        var corms = await StartCormsAsync();

        await service.SetStageAsync(corms, PropagationStage.Rooting, Label);
        await service.SetStageAsync(corms, PropagationStage.Rooting, Label); // no change, no entry

        var change = Assert.Single(HistoryOf(corms.Id), e => e.Kind == TimelineKind.Change);
        Assert.Equal("Stage: Rooting (was Started)", change.Text);
        Assert.Equal(Now, change.OccurredAt);
    }

    [Fact]
    public async Task Update_records_count_and_setup_changes()
    {
        var corms = await StartCormsAsync();
        var before = corms.Copy();
        corms.InitialCount = 4;
        corms.Medium = GrowingMedium.Sphagnum;
        corms.Container = "Humidity box";

        await service.UpdateAsync(before, corms, Label);

        var change = Assert.Single(HistoryOf(corms.Id), e => e.Kind == TimelineKind.Change);
        Assert.Equal("Count: 4 (was 3)\nNow grows in Sphagnum (was LECA)\nNew setup: Humidity box", change.Text);
    }

    [Fact]
    public async Task Correcting_the_counts_when_editing_is_recorded_and_opens_it_again()
    {
        var corms = await StartCormsAsync(count: 2);
        await service.MarkFailedAsync(corms, 2);
        Assert.Equal(PropagationStage.Failed, corms.Stage);

        var before = corms.Copy();
        corms.FailedCount = 1;
        await service.UpdateAsync(before, corms, Label);

        Assert.True(corms.IsActive);
        var change = HistoryOf(corms.Id).Last(e => e.Kind == TimelineKind.Change);
        Assert.Equal("Stage: Started (was Failed)\nFailed: 1 (was 2)", change.Text);
    }

    [Fact]
    public async Task Pot_up_creates_plants_with_the_lineage()
    {
        var corms = await StartCormsAsync();

        var pot = Guid.NewGuid();

        var made = await service.PotUpAsync(corms, new PotUpRequest(2, Today, "Zebrina", Places.IdOf("Bedroom"), GrowingMedium.Pon, pot));

        Assert.Equal(2, made.Count);
        Assert.All(made, plant =>
        {
            Assert.Same(plant, plants.Plants[plant.Id]);
            Assert.Equal(parent.Id, plant.ParentPlantId);
            Assert.Equal(corms.Id, plant.FromPropagationId);
            Assert.Equal(PlantOrigin.Propagated, plant.Origin);
            Assert.Equal("Alocasia zebrina", plant.BotanicalName);
            Assert.Equal(Places.IdOf("Bedroom"), plant.PlaceId);
            Assert.Equal(GrowingMedium.Pon, plant.Medium);
            Assert.Equal(LooseDate.Of(Today), plant.AcquiredOn);
            Assert.Equal(pot, plant.InnerPotId);

            var created = Assert.Single(HistoryOf(plant.Id));
            Assert.Equal("Potted up from a propagation", created.Text);
            Assert.Equal(corms.Id, created.RelatedId);
        });
        Assert.Equal(["Zebrina 1", "Zebrina 2"], made.Select(p => p.Nickname));

        Assert.Equal(1, corms.RemainingCount);
        Assert.True(corms.IsActive);
        var change = Assert.Single(HistoryOf(corms.Id), e => e.Kind == TimelineKind.Change);
        Assert.Equal("Potted up 2: Zebrina 1, Zebrina 2", change.Text);
        Assert.Null(change.RelatedId); // several plants: they're listed on the page instead

        // The parent now lists them as offspring
        Assert.Equal(2, PlantLineage.Offspring(parent, plants.Plants.Values).Count);
    }

    [Fact]
    public async Task Potting_up_the_last_one_finishes_the_propagation()
    {
        var corms = await StartCormsAsync(2);
        await service.MarkFailedAsync(corms, 1, FailReason.Rotted);

        var made = await service.PotUpAsync(corms, new PotUpRequest(1, Today));

        Assert.Equal(PropagationStage.Done, corms.Stage);
        var last = HistoryOf(corms.Id).Last();
        Assert.Equal("Potted up 1: Alocasia zebrina\nFinished: 1 potted up, 1 failed", last.Text);
        Assert.Equal(SubjectType.Plant, last.RelatedType);
        Assert.Equal(made[0].Id, last.RelatedId);
    }

    [Fact]
    public async Task Seeds_become_plants_grown_from_seed()
    {
        var seeds = new Propagation { Genus = "Laurus", Type = PropagationType.Seed, InitialCount = 1, StartedOn = Today, Source = "Seed shop" };
        await service.CreateAsync(seeds, Label);

        var made = await service.PotUpAsync(seeds, new PotUpRequest(1, Today));

        Assert.Equal(PlantOrigin.GrownFromSeed, made[0].Origin);
        Assert.Null(made[0].ParentPlantId);
        Assert.Equal("Seed shop", made[0].Source);
    }

    [Fact]
    public async Task Pot_up_saves_nothing_when_the_count_is_too_high()
    {
        var corms = await StartCormsAsync(1);
        var entriesBefore = timeline.Entries.Count;

        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.PotUpAsync(corms, new PotUpRequest(2, Today)));

        Assert.Single(plants.Plants); // only the parent
        Assert.Equal(entriesBefore, timeline.Entries.Count);
        Assert.Equal(0, corms.PottedUpCount);
    }

    [Fact]
    public async Task Pot_up_saves_nothing_when_the_plants_would_have_no_name()
    {
        var cutting = new Propagation { Nickname = "Kitchen basil", StartedOn = Today };
        await service.CreateAsync(cutting, Label);

        await Assert.ThrowsAsync<InvalidOperationException>(() => service.PotUpAsync(cutting, new PotUpRequest(1, Today)));

        Assert.Equal(0, cutting.PottedUpCount);
        Assert.Single(plants.Plants);
    }

    [Fact]
    public async Task Marking_all_as_failed_finishes_it_as_failed()
    {
        var corms = await StartCormsAsync(2);

        await service.MarkFailedAsync(corms, 2, null, "  ");

        Assert.Equal(PropagationStage.Failed, corms.Stage);
        Assert.Equal("2 failed\nFinished: 2 failed", HistoryOf(corms.Id).Last().Text);
    }

    [Fact]
    public async Task Giving_some_away_is_neither_potted_up_nor_failed()
    {
        var corms = await StartCormsAsync(3);

        await service.GiveAwayAsync(corms, 1, "  Anna ");

        Assert.Equal(1, corms.GivenAwayCount);
        Assert.Equal(2, corms.RemainingCount);
        Assert.True(corms.IsActive);
        var entry = HistoryOf(corms.Id).Last();
        Assert.Equal("Gave 1 to Anna", entry.Text);
        Assert.Equal(TimelineEvent.GaveAway, entry.Event);
    }

    [Fact]
    public async Task Giving_away_without_a_name_says_so_and_the_last_ones_finish_the_propagation()
    {
        var corms = await StartCormsAsync(3);
        await service.MarkFailedAsync(corms, 1);

        await service.GiveAwayAsync(corms, 2, " ");

        Assert.Equal(PropagationStage.Done, corms.Stage);
        Assert.Equal(Today, corms.FinishedOn);
        Assert.Equal("Gave 2 away\nFinished: 2 given away, 1 failed", HistoryOf(corms.Id).Last().Text);
    }

    [Fact]
    public async Task Giving_everything_away_finishes_it_as_done_and_failing_everything_does_not()
    {
        var given = await StartCormsAsync(1);
        await service.GiveAwayAsync(given, 1);
        var failed = await StartCormsAsync(1);
        await service.MarkFailedAsync(failed, 1);

        Assert.Equal(PropagationStage.Done, given.Stage);
        Assert.Equal(PropagationStage.Failed, failed.Stage);
    }

    [Fact]
    public async Task Units_split_off_at_Started_take_none_of_the_batch_s_root_dates()
    {
        var corms = await StartCormsAsync(4);
        corms.StartedOn = Today.AddDays(-20);
        corms.FirstRootOn = Today.AddDays(-10);
        corms.FirstLeafOn = Today.AddDays(-5);
        corms.RootedOn = Today.AddDays(-2);
        corms.Stage = PropagationStage.Rooted;

        var split = await service.SplitOffAsync(corms, 1, PropagationStage.Started);

        Assert.Equal(PropagationStage.Started, split.Stage);
        Assert.Null(split.FirstRootOn);
        Assert.Null(split.RootedOn);
        Assert.Null(split.FirstGerminatedOn);
        Assert.Equal(Today.AddDays(-5), split.FirstLeafOn);
    }

    [Fact]
    public async Task Units_split_off_while_rooting_keep_the_first_root_but_are_not_rooted()
    {
        var corms = await StartCormsAsync(4);
        corms.StartedOn = Today.AddDays(-20);
        corms.FirstRootOn = Today.AddDays(-10);
        corms.RootedOn = Today.AddDays(-2);
        corms.Stage = PropagationStage.Rooted;

        var split = await service.SplitOffAsync(corms, 1, PropagationStage.Rooting);

        Assert.Equal(Today.AddDays(-10), split.FirstRootOn);
        Assert.Null(split.RootedOn);
    }

    [Fact]
    public async Task Units_split_off_rooted_keep_the_batch_s_dates()
    {
        var corms = await StartCormsAsync(4);
        corms.StartedOn = Today.AddDays(-20);
        corms.FirstRootOn = Today.AddDays(-10);
        corms.RootedOn = Today.AddDays(-2);
        corms.Stage = PropagationStage.Rooted;

        var split = await service.SplitOffAsync(corms, 1, PropagationStage.Rooted);

        Assert.Equal(Today.AddDays(-10), split.FirstRootOn);
        Assert.Equal(Today.AddDays(-2), split.RootedOn);
    }

    [Fact]
    public async Task Seeds_split_off_at_Rooting_have_come_up_rather_than_rooted()
    {
        var seeds = service.StartFrom(parent);
        seeds.Type = PropagationType.Seed;
        seeds.InitialCount = 10;
        seeds.StartedOn = Today.AddDays(-14);
        await service.CreateAsync(seeds, Label);

        var split = await service.SplitOffAsync(seeds, 3, PropagationStage.Rooting);

        Assert.Equal(Today, split.FirstGerminatedOn);
        Assert.Null(split.FirstRootOn);

        // A batch that already has a day the first seed came up passes it on
        seeds.FirstGerminatedOn = Today.AddDays(-7);
        var second = await service.SplitOffAsync(seeds, 2, PropagationStage.Rooting);
        Assert.Equal(Today.AddDays(-7), second.FirstGerminatedOn);
    }

    [Fact]
    public async Task Splitting_one_off_makes_a_propagation_of_its_own_linked_to_the_batch()
    {
        var corms = await StartCormsAsync(2);
        corms.Nickname = "Gladiolus";
        corms.CollectionNumber = "117a";
        corms.CormSizeMm = 30;
        corms.DriedForHours = 12;
        corms.RootingAids = [RootingAid.Cinnamon];
        corms.Notes = "stays";
        corms.StartedOn = Today.AddDays(-10);
        corms.SeedLotId = Guid.NewGuid();

        var split = await service.SplitOffAsync(corms, 1, PropagationStage.Rooting);
        Assert.Equal(corms.SeedLotId, split.SeedLotId);

        Assert.Equal(1, corms.RemainingCount);
        Assert.Equal(1, corms.SplitOffCount);
        Assert.Equal(PropagationStage.Started, corms.Stage);
        Assert.Equal(1, split.InitialCount);
        Assert.Equal(1, split.RemainingCount);
        Assert.Equal(corms.Id, split.SplitFromId);
        Assert.NotEqual(corms.Id, split.Id);
        Assert.Equal(PropagationStage.Rooting, split.Stage);
        Assert.Equal(Today, split.FirstRootOn);
        Assert.Null(split.RootedOn);
        Assert.Equal("Gladiolus", split.Nickname);
        Assert.Equal("117a", split.CollectionNumber);
        Assert.Equal(parent.Id, split.ParentPlantId);
        Assert.Equal(PropagationType.Corm, split.Type);
        Assert.Equal(GrowingMedium.Leca, split.Medium);
        Assert.Equal(30, split.CormSizeMm);
        Assert.Equal(12, split.DriedForHours);
        Assert.Equal(corms.StartedOn, split.StartedOn);
        Assert.Equal([RootingAid.Cinnamon], split.RootingAids);
        Assert.NotSame(corms.RootingAids, split.RootingAids);
        Assert.Null(split.Notes);
        Assert.Equal(1, propagations.Propagations[corms.Id].SplitOffCount);
        Assert.Equal(corms.Id, propagations.Propagations[split.Id].SplitFromId);
    }

    [Fact]
    public async Task Splitting_off_rooted_units_sets_the_rooted_day_unless_the_batch_has_one()
    {
        var corms = await StartCormsAsync(3);
        var first = await service.SplitOffAsync(corms, 1, PropagationStage.Rooted);
        Assert.Equal(Today, first.RootedOn);

        corms.RootedOn = Today.AddDays(-2);
        corms.StartedOn = Today.AddDays(-5);
        var second = await service.SplitOffAsync(corms, 1, PropagationStage.Rooted);
        Assert.Equal(Today.AddDays(-2), second.RootedOn);
    }

    [Fact]
    public async Task Splitting_off_cant_take_every_unit_or_none_or_from_a_finished_one()
    {
        var corms = await StartCormsAsync(2);

        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.SplitOffAsync(corms, 2, PropagationStage.Rooting));
        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.SplitOffAsync(corms, 0, PropagationStage.Rooting));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SplitOffAsync(corms, 1, PropagationStage.Rooting, Today.AddDays(1)));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SplitOffAsync(corms, 1, PropagationStage.Rooting, corms.StartedOn.AddDays(-1)));
        Assert.Equal(0, corms.SplitOffCount);
        Assert.Single(propagations.Propagations);

        await service.GiveAwayAsync(corms, 2);
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SplitOffAsync(corms, 1, PropagationStage.Rooting));
    }

    [Fact]
    public async Task Splitting_off_adds_a_history_line_on_both()
    {
        var corms = await StartCormsAsync(2);
        corms.Nickname = "Gladiolus";

        var split = await service.SplitOffAsync(corms, 1, PropagationStage.Rooting);

        var onSource = HistoryOf(corms.Id).Last();
        var onSplit = HistoryOf(split.Id).Last();
        Assert.Equal("Split 1 off into its own propagation", onSource.Text);
        Assert.Null(onSource.Event);
        Assert.Equal("Split off from Gladiolus", onSplit.Text);
        Assert.Null(onSplit.Event);
    }

    [Fact]
    public async Task Giving_away_checks_the_count_and_the_date()
    {
        var corms = await StartCormsAsync(2);

        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.GiveAwayAsync(corms, 3));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.GiveAwayAsync(corms, 1, null, Today.AddDays(1)));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.GiveAwayAsync(corms, 1, null, corms.StartedOn.AddDays(-1)));
        Assert.Equal(0, corms.GivenAwayCount);
    }

    [Fact]
    public async Task Given_away_units_are_in_the_outcome_and_the_edit_note_but_not_the_success_rate()
    {
        var corms = await StartCormsAsync(4);
        await service.PotUpAsync(corms, new PotUpRequest(1, Today));
        await service.GiveAwayAsync(corms, 1);
        await service.MarkFailedAsync(corms, 1);

        Assert.Equal("1 potted up, 1 given away, 1 failed", PropagationService.Outcome(corms));
        var result = PropagationResults.Overall([corms])!;
        Assert.Equal(1, result.Succeeded);
        Assert.Equal(1, result.Failed);
        Assert.Equal(0.5, result.SuccessRate);

        var before = corms.Copy();
        corms.GivenAwayCount = 0;
        await service.UpdateAsync(before, corms, Label);
        Assert.Contains("Given away: 0 (was 1)", HistoryOf(corms.Id).Last().Text);
    }

    [Fact]
    public void Given_away_counts_are_validated()
    {
        var p = new Propagation { Nickname = "x", InitialCount = 2, GivenAwayCount = 3, StartedOn = Today };
        Assert.Contains(p.Validate(Today), e => e.Contains("potted up, given away or failed"));
        p.GivenAwayCount = -1;
        Assert.Contains("The number potted up, given away or failed can't be negative.", p.Validate(Today));
    }

    [Theory]
    [InlineData(null, 2, 0, new string?[] { null, null })]
    [InlineData("Coleus", 1, 0, new string?[] { "Coleus" })]
    [InlineData("Coleus", 2, 0, new string?[] { "Coleus 1", "Coleus 2" })]
    [InlineData("Coleus", 1, 2, new string?[] { "Coleus 3" })]
    public void Pot_up_names_are_numbered_within_a_batch(string? nickname, int count, int already, string?[] expected)
    {
        Assert.Equal(expected, PropagationService.PotUpNames(nickname, count, already));
    }

    private async Task<Propagation> StartInSoilAsync()
    {
        var pup = service.StartFrom(parent);
        pup.Type = PropagationType.Offset;
        pup.Medium = GrowingMedium.Soil;
        pup.InitialCount = 2;
        pup.StartedOn = Today.AddDays(-10);
        await service.CreateAsync(pup, Label);
        return pup;
    }

    private static PropagationCareLog CareLog(Propagation pup, PropagationCareKind kind, int daysAgo, bool deleted = false) => new()
    {
        PropagationId = pup.Id,
        Kind = kind,
        OccurredOn = Today.AddDays(-daysAgo),
        DeletedAt = deleted ? Now : null
    };

    [Fact]
    public async Task Potting_up_carries_the_last_watering_over_to_each_new_plant()
    {
        var pup = await StartInSoilAsync();
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.Watered, 6));
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.Watered, 2));

        var made = await service.PotUpAsync(pup, new PotUpRequest(2, Today));

        Assert.Equal(2, plantCare.Logs.Count);
        Assert.All(plantCare.Logs, l =>
        {
            Assert.Equal(CareKind.Watered, l.Kind);
            Assert.Equal(Today.AddDays(-2), l.OccurredOn);
        });
        Assert.Equal(made.Select(p => p.Id).Order(), plantCare.Logs.Select(l => l.PlantId).Order());
    }

    [Fact]
    public async Task Potting_up_carries_nothing_over_without_a_watering()
    {
        var pup = await StartInSoilAsync();

        await service.PotUpAsync(pup, new PotUpRequest(1, Today));

        Assert.Empty(plantCare.Logs);
    }

    [Fact]
    public async Task A_water_change_or_moisture_reading_alone_is_not_carried_over()
    {
        var pup = await StartInSoilAsync();
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.ChangedWater, 1));
        await propagationCare.SaveAsync(new PropagationCareLog
        {
            PropagationId = pup.Id, Kind = PropagationCareKind.MoistureReading, Moisture = 5, OccurredOn = Today
        });

        await service.PotUpAsync(pup, new PotUpRequest(1, Today));

        Assert.Empty(plantCare.Logs);
    }

    [Fact]
    public async Task A_water_change_newer_than_the_watering_means_nothing_is_carried_over()
    {
        var pup = await StartInSoilAsync();
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.Watered, 5));
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.ChangedWater, 1));

        await service.PotUpAsync(pup, new PotUpRequest(1, Today));

        Assert.Empty(plantCare.Logs);
    }

    [Fact]
    public async Task A_deleted_watering_is_not_carried_over()
    {
        var pup = await StartInSoilAsync();
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.Watered, 4));
        await propagationCare.SaveAsync(CareLog(pup, PropagationCareKind.Watered, 1, deleted: true));

        await service.PotUpAsync(pup, new PotUpRequest(1, Today));

        Assert.Equal(Today.AddDays(-4), Assert.Single(plantCare.Logs).OccurredOn);
    }

    [Fact]
    public async Task Another_propagations_watering_is_not_carried_over()
    {
        var pup = await StartInSoilAsync();
        await propagationCare.SaveAsync(new PropagationCareLog
        {
            PropagationId = Guid.NewGuid(), Kind = PropagationCareKind.Watered, OccurredOn = Today
        });

        await service.PotUpAsync(pup, new PotUpRequest(1, Today));

        Assert.Empty(plantCare.Logs);
    }

    [Fact]
    public async Task Pot_up_with_plant_ids_uses_them_and_a_rerun_after_a_failure_makes_no_duplicates()
    {
        var corms = await StartCormsAsync(3);
        var ids = new[] { Guid.NewGuid(), Guid.NewGuid() };
        var request = new PotUpRequest(2, Today, "Corm", PlantIds: ids);

        // The first run stopped after saving one plant
        await plants.SaveAsync(new Plant { Id = ids[0], Nickname = "Corm 1", FromPropagationId = corms.Id });
        await timeline.AddAsync(new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = ids[0], Kind = TimelineKind.Created, Text = "Potted up from a propagation" });

        var made = await service.PotUpAsync(corms, request);

        Assert.Equal(ids, made.Select(p => p.Id));
        Assert.Equal(2, plants.Plants.Values.Count(p => p.FromPropagationId == corms.Id));
        Assert.All(ids, id => Assert.Single(timeline.Entries, e => e.SubjectId == id && e.Kind == TimelineKind.Created));
        Assert.Equal(2, corms.PottedUpCount);
    }

    [Fact]
    public async Task Pot_up_with_too_few_plant_ids_is_refused_before_anything_is_written()
    {
        var corms = await StartCormsAsync(3);

        await Assert.ThrowsAsync<ArgumentException>(() =>
            service.PotUpAsync(corms, new PotUpRequest(2, Today, PlantIds: [Guid.NewGuid()])));

        Assert.Equal(0, corms.PottedUpCount);
        Assert.DoesNotContain(plants.Plants.Values, p => p.FromPropagationId == corms.Id);
    }

    [Theory]
    [InlineData("da", true, "Knold, givet videre efter 2 dage.", "givet videre")]
    [InlineData("en", true, "Corm, passed on after 2 days.", "passed on")]
    [InlineData("da", false, "Knold, givet videre efter 2 dage.", "givet videre")]
    [InlineData("en", false, "Corm, passed on after 2 days.", "passed on")]
    public async Task A_gift_and_a_sale_share_the_same_neutral_card_text(string lang, bool sold, string line, string caption)
    {
        var corms = service.StartFrom(parent);
        corms.Type = PropagationType.Corm;
        corms.StartedOn = Today.AddDays(-2);
        await service.CreateAsync(corms, Label);
        await service.GiveAwayAsync(corms, 1, "Synthetic recipient", soldFor: sold ? 97m : null);

        var stored = propagations.Propagations[corms.Id];
        Assert.Equal(1, stored.GivenAwayCount);
        Assert.Equal(PropagationStage.Done, stored.Stage);
        Assert.Equal(0, stored.PottedUpCount);
        Assert.Equal(sold ? 97m : (decimal?)null, HistoryOf(corms.Id).Single(e => e.Event == TimelineEvent.GaveAway).Price);

        var before = System.Globalization.CultureInfo.CurrentUICulture;
        try
        {
            System.Globalization.CultureInfo.CurrentUICulture = System.Globalization.CultureInfo.GetCultureInfo(lang);
            var card = Stikling.Core.Sharing.ShareCardText.ForPropagation(stored, null, Today);
            Assert.Equal(line, card.Line);
            Assert.Equal(new Stikling.Core.Sharing.ShareFigure(1, caption), card.Figure);
        }
        finally { System.Globalization.CultureInfo.CurrentUICulture = before; }
    }

    [Fact]
    public async Task Selling_cuttings_writes_the_sale_line_and_keeps_the_price_and_count_on_the_entry()
    {
        var corms = await StartCormsAsync(5);

        await service.GiveAwayAsync(corms, 2, " Anna ", soldFor: 45.5m);
        await service.GiveAwayAsync(corms, 1, null, soldFor: 10);

        Assert.Equal(3, corms.GivenAwayCount);
        var entries = HistoryOf(corms.Id).Where(e => e.Event == TimelineEvent.GaveAway).ToList();
        var toAnna = entries.Single(e => e.Count == 2);
        Assert.Equal("Sold 2 to Anna for 45.5", toAnna.Text);
        Assert.Equal(45.5m, toAnna.Price);
        var loose = entries.Single(e => e.Count == 1);
        Assert.Equal("Sold 1 for 10", loose.Text);
        Assert.Equal("SoldCuttings", loose.Lines![0].Key);
    }

    [Fact]
    public async Task Giving_away_without_a_price_keeps_the_count_but_no_price_and_a_negative_price_is_refused()
    {
        var corms = await StartCormsAsync(3);

        await service.GiveAwayAsync(corms, 1, "Anna");
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.GiveAwayAsync(corms, 1, "Anna", soldFor: -1));

        var entry = HistoryOf(corms.Id).Single(e => e.Event == TimelineEvent.GaveAway);
        Assert.Null(entry.Price);
        Assert.Equal(1, entry.Count);
        Assert.Equal(1, corms.GivenAwayCount);
    }
}
