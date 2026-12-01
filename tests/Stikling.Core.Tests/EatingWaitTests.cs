using Stikling.Core.Models;
using Stikling.Core.Pests;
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

    // The wait over a plant

    [Fact]
    public void The_plant_wait_comes_from_an_open_case_covering_it()
    {
        var basil = Plant("Basil");
        var item = Case();
        item.PlantIds = [basil.Id];
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        Assert.Equal(Today.AddDays(5), EatingWait.ForPlant(basil, [item], treatments, Places));
    }

    [Fact]
    public void A_resolved_cases_wait_does_not_count_for_the_plant()
    {
        var basil = Plant("Basil");
        var done = Case(status: PestCaseStatus.Resolved);
        done.PlantIds = [basil.Id];
        var treatments = new[] { Treated(done, Today.AddDays(-2), 30) };

        Assert.Null(EatingWait.ForPlant(basil, [done], treatments, Places));
    }

    [Fact]
    public void A_case_for_other_plants_leaves_the_plant_alone()
    {
        var basil = Plant("Basil");
        var monstera = Plant("Monstera");
        var item = Case();
        item.PlantIds = [monstera.Id];
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        Assert.Null(EatingWait.ForPlant(basil, [item], treatments, Places));
    }

    [Fact]
    public void The_latest_wait_over_all_open_cases_wins()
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

        Assert.Equal(Today.AddDays(8), EatingWait.ForPlant(basil, [everywhere, picked], treatments, Places));
    }

    // The case view

    [Fact]
    public void Describe_carries_the_wait_on_the_view()
    {
        var item = Case();
        var treatments = new[] { Treated(item, Today.AddDays(-2), 7) };

        var view = PestService.Describe(item, [], treatments, Places, Today);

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
        Assert.Empty(Treated(item, Today, 0).Validate(Today).Where(e => e.Contains("days to wait")));
        Assert.Empty(Treated(item, Today, 365).Validate(Today).Where(e => e.Contains("days to wait")));
    }

    [Fact]
    public void Days_outside_0_to_365_are_refused_on_a_recipe()
    {
        var recipe = new TreatmentRecipe { Name = "Neem spray", DaysBeforeEating = 400 };

        Assert.Contains("The days to wait before eating have to be between 0 and 365.", recipe.Validate());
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
