using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class EatingWaitTests
{
    private static readonly DateOnly Today = new(2026, 12, 10);

    private readonly FakePlaceRepository places = new();

    private Places Places => places.Current;

    private Plant Plant(string name) => new() { Nickname = name };

    private PestCase Case(PestScope scope = PestScope.PickedPlants, PestCaseStatus status = PestCaseStatus.Active) =>
        new()
        {
            Scope = scope,
            Status = status,
            IntervalDays = 4,
            StartedOn = Today.AddDays(-10)
        };

    private static PestTreatment Treated(PestCase item, DateOnly on, int? days) =>
        new() { CaseId = item.Id, OccurredOn = on, DaysBeforeEating = days };

    // The wait on one treatment

    [Fact]
    public void The_wait_ends_the_day_the_label_says()
    {
        var treatment = Treated(Case(), new DateOnly(2026, 12, 1), 3);

        Assert.Equal(new DateOnly(2026, 12, 4), treatment.EatingWaitUntil);
    }

    [Fact]
    public void A_treatment_without_days_has_no_wait()
    {
        Assert.Null(Treated(Case(), Today, null).EatingWaitUntil);
    }

    [Fact]
    public void A_check_or_skipped_step_has_no_wait_even_with_days_typed()
    {
        var item = Case();

        Assert.Null(new PestTreatment { CaseId = item.Id, OccurredOn = Today, Kind = PestTreatmentKind.Checked, DaysBeforeEating = 3 }.EatingWaitUntil);
        Assert.Null(new PestTreatment { CaseId = item.Id, OccurredOn = Today, Skipped = true, DaysBeforeEating = 3 }.EatingWaitUntil);
    }

    [Fact]
    public void A_day_before_the_wait_ends_is_inside_it_and_the_day_itself_is_not()
    {
        var until = new DateOnly(2026, 12, 4);

        Assert.True(EatingWait.Covers(until, new DateOnly(2026, 12, 3)));
        Assert.False(EatingWait.Covers(until, until));
        Assert.False(EatingWait.Covers(null, Today));
    }

    // The wait on a case

    [Fact]
    public void The_case_wait_is_the_latest_one_of_its_treatments()
    {
        var item = Case();
        var treatments = new[]
        {
            Treated(item, Today.AddDays(-8), 3),
            Treated(item, Today.AddDays(-2), 10),
            Treated(item, Today.AddDays(-1), 5)
        };

        Assert.Equal(Today.AddDays(8), EatingWait.Until(treatments, item.Id));
    }

    [Fact]
    public void A_deleted_treatments_wait_does_not_count()
    {
        var item = Case();
        var gone = Treated(item, Today.AddDays(-2), 30);
        gone.DeletedAt = DateTimeOffset.UtcNow;

        Assert.Equal(Today.AddDays(-5), EatingWait.Until([gone, Treated(item, Today.AddDays(-8), 3)], item.Id));
    }

    [Fact]
    public void A_case_with_no_wait_has_none()
    {
        var item = Case();

        Assert.Null(EatingWait.Until([Treated(item, Today, null)], item.Id));
        Assert.Null(EatingWait.Until([], item.Id));
    }

    [Fact]
    public void A_wait_of_0_days_is_no_wait()
    {
        Assert.Null(Treated(Case(), Today, 0).EatingWaitUntil);
    }

    // The waits over a plant

    [Fact]
    public void A_plant_gets_the_waits_of_cases_covering_it()
    {
        var basil = Plant("Basil");
        var item = Case();
        item.PlantIds = [basil.Id];
        var spray = Treated(item, Today.AddDays(-2), 7);

        var waits = EatingWait.WaitsFor(basil, [item], [spray], Places);

        Assert.Equal(Today.AddDays(5), EatingWait.On(waits, Today));
    }

    [Fact]
    public void A_resolved_cases_wait_still_runs()
    {
        var basil = Plant("Basil");
        var done = Case(status: PestCaseStatus.Resolved);
        done.PlantIds = [basil.Id];
        var waits = EatingWait.WaitsFor(basil, [done], [Treated(done, Today.AddDays(-2), 30)], Places);

        Assert.Equal(Today.AddDays(28), EatingWait.On(waits, Today));
    }

    [Fact]
    public void A_deleted_case_or_treatment_gives_no_wait()
    {
        var basil = Plant("Basil");
        var gone = Case();
        gone.PlantIds = [basil.Id];
        gone.DeletedAt = DateTimeOffset.UtcNow;
        var kept = Case();
        kept.PlantIds = [basil.Id];
        var removed = Treated(kept, Today.AddDays(-1), 30);
        removed.DeletedAt = DateTimeOffset.UtcNow;

        Assert.Empty(EatingWait.WaitsFor(basil, [gone, kept], [Treated(gone, Today, 30), removed], Places));
    }

    [Fact]
    public void A_case_for_other_plants_leaves_the_plant_alone()
    {
        var basil = Plant("Basil");
        var monstera = Plant("Monstera");
        var item = Case();
        item.PlantIds = [monstera.Id];

        Assert.Empty(EatingWait.WaitsFor(basil, [item], [Treated(item, Today.AddDays(-2), 7)], Places));
    }

    [Fact]
    public void The_latest_wait_over_all_cases_wins()
    {
        var basil = Plant("Basil");
        var everywhere = Case(PestScope.Everywhere);
        var picked = Case();
        picked.PlantIds = [basil.Id];
        var treatments = new[]
        {
            Treated(everywhere, Today.AddDays(-5), 4),
            Treated(picked, Today.AddDays(-1), 9)
        };

        var waits = EatingWait.WaitsFor(basil, [everywhere, picked], treatments, Places);

        Assert.Equal(Today.AddDays(8), EatingWait.On(waits, Today));
    }

    [Fact]
    public void A_harvest_before_the_treatment_or_after_the_wait_is_not_inside_it()
    {
        var item = Case();
        var spray = Treated(item, Today.AddDays(-2), 7);

        Assert.Null(EatingWait.On([spray], Today.AddDays(-3)));
        Assert.Equal(Today.AddDays(5), EatingWait.On([spray], Today.AddDays(-2)));
        Assert.Null(EatingWait.On([spray], Today.AddDays(5)));
    }

    // Only plants marked as eaten

    [Fact]
    public void The_case_says_the_wait_only_when_it_covers_a_plant_that_is_eaten()
    {
        var basil = new Plant { Nickname = "Basil", EatsIt = true };
        var monstera = Plant("Monstera");
        var item = Case(PestScope.Everywhere);
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        Assert.Equal(Today.AddDays(5), PestService.Describe(item, [basil, monstera], treatments, Places, Today).EatingWaitUntil);
        Assert.Null(PestService.Describe(item, [monstera], treatments, Places, Today).EatingWaitUntil);
    }

    [Fact]
    public async Task A_case_for_a_place_counts_the_eaten_plants_in_it()
    {
        var kitchen = new Place { Name = "Kitchen" };
        await places.SaveAsync(kitchen);
        var basil = new Plant { Nickname = "Basil", EatsIt = true, PlaceId = kitchen.Id };
        var elsewhere = new Plant { Nickname = "Chives", EatsIt = true };
        var item = Case(PestScope.Room);
        item.PlaceId = kitchen.Id;
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        Assert.NotNull(PestService.Describe(item, [basil], treatments, Places, Today).EatingWaitUntil);
        Assert.Null(PestService.Describe(item, [elsewhere], treatments, Places, Today).EatingWaitUntil);
    }

    [Fact]
    public async Task A_plant_potted_up_from_an_eaten_one_is_eaten_too()
    {
        var plants = new FakePlantRepository();
        var parent = new Plant { Nickname = "Basil", Genus = "Ocimum", EatsIt = true };
        plants.Plants[parent.Id] = parent;
        var service = new PropagationService(
            new FakePropagationRepository(), plants, new FakeTimelineRepository(),
            new FakePropagationCareLogRepository(), new FakeCareLogRepository(), new FakePhotoRepository(), new FixedTime(new DateTimeOffset(2026, 12, 10, 12, 0, 0, TimeSpan.Zero)));
        var cuttings = service.StartFrom(parent);
        await service.CreateAsync(cuttings, e => e.ToString());

        var made = await service.PotUpAsync(cuttings, new PotUpRequest(1, Today));

        Assert.True(made[0].EatsIt);
    }

    [Fact]
    public void A_copy_or_duplicate_of_a_plant_keeps_the_mark()
    {
        var basil = new Plant { Nickname = "Basil", EatsIt = true };

        Assert.True(basil.Copy().EatsIt);
        Assert.True(basil.Duplicate().EatsIt);
        Assert.False(new Plant().EatsIt);
    }

    // The case view

    [Fact]
    public void Describe_carries_the_wait_on_the_view()
    {
        var item = Case();
        var basil = new Plant { Nickname = "Basil", EatsIt = true };
        item.PlantIds = [basil.Id];
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        var view = PestService.Describe(item, [basil], treatments, Places, Today);

        Assert.Equal(Today.AddDays(5), view.EatingWaitUntil);
    }

    [Fact]
    public void Describe_without_a_wait_has_none()
    {
        var view = PestService.Describe(Case(), [], [], Places, Today);

        Assert.Null(view.EatingWaitUntil);
    }

    // Validation and copying

    [Fact]
    public void Days_outside_0_to_365_are_refused_on_a_treatment()
    {
        var item = Case();

        Assert.Contains("The days to wait before eating have to be between 0 and 365.", Treated(item, Today, -1).Validate(Today));
        Assert.Contains("The days to wait before eating have to be between 0 and 365.", Treated(item, Today, 366).Validate(Today));
        Assert.DoesNotContain(Treated(item, Today, 0).Validate(Today), e => e.Contains("days to wait"));
        Assert.DoesNotContain(Treated(item, Today, 365).Validate(Today), e => e.Contains("days to wait"));
    }

    [Fact]
    public void Days_outside_0_to_365_are_refused_on_a_recipe()
    {
        var recipe = new TreatmentRecipe { Name = "Neem spray", DaysBeforeEating = 400 };

        Assert.Contains("The days to wait before eating have to be between 0 and 365.", recipe.Validate());
    }

    [Fact]
    public void The_next_treatment_starts_with_the_days_typed_on_the_last_one()
    {
        var item = Case();
        var last = Treated(item, Today.AddDays(-4), 7);
        last.What = "Neem oil";

        var draft = PestService.StartTreatment(item, [last], Today);

        Assert.Equal("Neem oil", draft.What);
        Assert.Equal(7, draft.DaysBeforeEating);
    }

    [Fact]
    public void Using_a_recipe_copies_its_days_onto_the_treatment()
    {
        var item = Case();
        var recipe = new TreatmentRecipe { Name = "Neem spray", DaysBeforeEating = 14 };
        var treatment = Treated(item, Today, null);

        treatment.Use(recipe);

        Assert.Equal(14, treatment.DaysBeforeEating);
        Assert.Equal(Today.AddDays(14), treatment.EatingWaitUntil);
    }
}
