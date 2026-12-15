using Stikling.Core.Mcp;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Rooms;
using Stikling.Core.Today;

namespace Stikling.Core.Tests;

public class SprayDraftTests
{
    private static readonly DateOnly Today = new(2026, 11, 15);

    private readonly FakePlaceRepository places = new();
    private readonly List<Plant> plants = [];
    private readonly List<PestCase> cases = [];
    private readonly List<PestTreatment> treatments = [];
    private readonly List<TreatmentRecipe> recipes = [];

    private Places Places => places.Current;

    private Plant Plant(string name) =>
        new() { Nickname = name };

    private Plant AddPlant(string name)
    {
        var plant = Plant(name);
        plants.Add(plant);
        return plant;
    }

    private PestCase AddCase(PestScope scope = PestScope.Everywhere, params Plant[] on)
    {
        var item = new PestCase { Scope = scope, StartedOn = Today.AddDays(-5) };
        if (on.Length > 0)
            item.PlantIds = [.. on.Select(p => p.Id)];
        cases.Add(item);
        return item;
    }

    private TreatmentRecipe AddRecipe(string name, int? daysBeforeEating = null)
    {
        var recipe = new TreatmentRecipe
        {
            Name = name,
            Ingredients = [new RecipeIngredient { Name = "Neem" }],
            DaysBeforeEating = daysBeforeEating
        };
        recipes.Add(recipe);
        return recipe;
    }

    private SprayOutcome Build(SprayRequest request, PutOffs? putOffs = null) =>
        SprayDraft.Build(request, plants, cases, treatments, recipes, Places, Today, putOffs);

    // Stops

    [Fact]
    public void No_plants_is_a_stop()
    {
        Assert.Equal(SprayStop.NoPlants, Build(new SprayRequest([])).Stop);
    }

    [Fact]
    public void An_unknown_plant_is_a_stop()
    {
        var known = AddPlant("A");

        Assert.Equal(SprayStop.UnknownPlant, Build(new SprayRequest([Guid.NewGuid()])).Stop);

        var gone = AddPlant("B");
        gone.DeletedAt = DateTimeOffset.UtcNow;
        Assert.Equal(SprayStop.UnknownPlant, Build(new SprayRequest([known.Id, gone.Id])).Stop);
    }

    [Fact]
    public void A_case_that_is_not_open_is_not_found()
    {
        var plant = AddPlant("A");
        var open = AddCase(on: plant);
        var resolved = AddCase(on: plant);
        resolved.Status = PestCaseStatus.Resolved;

        Assert.Equal(SprayStop.CaseNotFound, Build(new SprayRequest([plant.Id], Guid.NewGuid())).Stop);
        Assert.Equal(SprayStop.CaseNotFound, Build(new SprayRequest([plant.Id], resolved.Id)).Stop);
        Assert.Null(Build(new SprayRequest([plant.Id], open.Id, Used: "Soap")).Stop);
    }

    [Fact]
    public void A_case_that_does_not_cover_every_plant_is_a_stop()
    {
        var a = AddPlant("A");
        var b = AddPlant("B");
        var item = AddCase(PestScope.PickedPlants, a);

        Assert.Equal(SprayStop.CaseDoesNotCover, Build(new SprayRequest([a.Id, b.Id], item.Id)).Stop);
    }

    [Fact]
    public void Plants_spread_over_cases_is_a_stop()
    {
        var a = AddPlant("A");
        var b = AddPlant("B");
        AddCase(PestScope.PickedPlants, a);
        AddCase(PestScope.PickedPlants, b);

        Assert.Equal(SprayStop.PlantsInDifferentCases, Build(new SprayRequest([a.Id, b.Id], Used: "Soap")).Stop);
    }

    [Fact]
    public void More_than_one_covering_case_asks_which_one()
    {
        var plant = AddPlant("A");
        var one = AddCase();
        var two = AddCase();

        var outcome = Build(new SprayRequest([plant.Id]));

        Assert.Equal(SprayStop.WhichCase, outcome.Stop);
        Assert.Equal([one.Id, two.Id], outcome.Cases.Select(c => c.Id));
        Assert.All(outcome.Cases, c => Assert.Equal(Pest.SpiderMites, c.Pest));
    }

    [Fact]
    public void No_case_at_all_and_no_pest_asks_which_pest()
    {
        var plant = AddPlant("A");

        Assert.Equal(SprayStop.WhichPest, Build(new SprayRequest([plant.Id])).Stop);
    }

    [Fact]
    public void A_case_being_watched_is_a_stop()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        item.Status = PestCaseStatus.Monitoring;

        Assert.Equal(SprayStop.CaseWatched, Build(new SprayRequest([plant.Id], item.Id, Used: "Soap")).Stop);
    }

    [Fact]
    public void Already_treated_today_is_a_stop()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        treatments.Add(new PestTreatment
        {
            CaseId = item.Id, OccurredOn = Today, Kind = PestTreatmentKind.Treated, What = "Soap", TreatedPlantIds = [plant.Id]
        });

        Assert.Equal(SprayStop.AlreadyTreatedToday, Build(new SprayRequest([plant.Id], item.Id, Used: "Soap")).Stop);
    }

    [Fact]
    public void A_skipped_or_released_treatment_today_is_not_treated()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        treatments.Add(new PestTreatment { CaseId = item.Id, OccurredOn = Today, Kind = PestTreatmentKind.Treated, Skipped = true, TreatedPlantIds = [plant.Id] });
        treatments.Add(new PestTreatment { CaseId = item.Id, OccurredOn = Today, Kind = PestTreatmentKind.Treated, IsRelease = true, What = "Mites", TreatedPlantIds = [plant.Id] });
        treatments.Add(new PestTreatment { CaseId = item.Id, OccurredOn = Today.AddDays(-1), Kind = PestTreatmentKind.Treated, What = "Soap", TreatedPlantIds = [plant.Id] });

        var outcome = Build(new SprayRequest([plant.Id], item.Id, Used: "Soap"));

        Assert.Null(outcome.Stop);
        Assert.NotNull(outcome.Treatment);
    }

    [Fact]
    public void Both_used_and_as_planned_is_a_stop()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);

        Assert.Equal(SprayStop.BothUsedAndAsPlanned,
            Build(new SprayRequest([plant.Id], item.Id, Used: "Soap", AsPlanned: true)).Stop);
    }

    [Fact]
    public void A_step_not_due_today_is_a_stop_with_the_step()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        var step = new PlanStep { What = "Spray", DaysAfter = 3 };
        item.PlanName = "Plan";
        item.PlanSteps = [step];
        item.PlanStartedOn = Today.AddDays(-1);

        var outcome = Build(new SprayRequest([plant.Id], item.Id));

        Assert.Equal(SprayStop.StepNotDue, outcome.Stop);
        Assert.Equal(Today.AddDays(2), outcome.Step!.DueOn);
        Assert.Equal(1, outcome.Step.Number);
        Assert.Equal(1, outcome.Step.Count);
        Assert.Equal("Plan", outcome.Step.PlanName);
        Assert.Equal("Spray", outcome.Step.What);
    }

    [Fact]
    public void A_wait_given_with_a_confirmed_step_is_kept()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        item.PlanSteps = [new PlanStep { What = "Spray", DaysAfter = 0 }];
        item.PlanStartedOn = Today;

        var outcome = Build(new SprayRequest([plant.Id], item.Id, AsPlanned: true, DaysBeforeEating: 14));

        Assert.Null(outcome.Stop);
        Assert.Equal(14, outcome.Treatment!.DaysBeforeEating);
        Assert.Equal("Spray", outcome.Treatment.What);
    }

    [Fact]
    public void A_due_step_with_neither_planned_nor_used_asks_to_confirm()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        var step = new PlanStep { What = "Spray", DaysAfter = 0 };
        item.PlanSteps = [step];
        item.PlanStartedOn = Today;

        var outcome = Build(new SprayRequest([plant.Id], item.Id));

        Assert.Equal(SprayStop.ConfirmStep, outcome.Stop);
        Assert.Equal(1, outcome.Step!.Number);
        Assert.Equal(Today, outcome.Step.DueOn);
    }

    [Fact]
    public void Off_the_plan_with_nothing_used_asks_what_was_used()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);

        Assert.Equal(SprayStop.WhatWasUsed, Build(new SprayRequest([plant.Id], item.Id)).Stop);
        Assert.Equal(SprayStop.WhatWasUsed, Build(new SprayRequest([plant.Id], item.Id, AsPlanned: true)).Stop);
    }

    [Fact]
    public void A_new_case_is_not_handed_back_while_something_is_still_asked()
    {
        var plant = AddPlant("A");

        var outcome = Build(new SprayRequest([plant.Id], NewCasePest: Pest.Thrips));

        Assert.Equal(SprayStop.WhatWasUsed, outcome.Stop);
        Assert.Null(outcome.NewCase);
        Assert.Null(outcome.Treatment);
    }

    [Fact]
    public void An_invalid_treatment_is_not_valid_with_its_errors()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);

        var outcome = Build(new SprayRequest([plant.Id], item.Id, Used: "Soap", DaysBeforeEating: -1));

        Assert.Equal(SprayStop.NotValid, outcome.Stop);
        Assert.NotEmpty(outcome.Errors);
        Assert.Null(outcome.Treatment);
    }

    // Treatments

    [Fact]
    public void Logged_as_planned_the_recipe_and_its_eating_wait_are_copied()
    {
        var plant = AddPlant("A");
        var recipe = AddRecipe("Neem spray", 7);
        var item = AddCase(on: plant);
        var step = new PlanStep { What = "Spray", RecipeId = recipe.Id, DaysAfter = 0 };
        item.PlanName = "Neem plan";
        item.PlanSteps = [step];
        item.PlanStartedOn = Today;

        var outcome = Build(new SprayRequest([plant.Id], item.Id, AsPlanned: true, Notes: "  Extra thorough  "));

        var t = outcome.Treatment!;
        Assert.Null(outcome.Stop);
        Assert.Equal(item.Id, t.CaseId);
        Assert.Equal(Today, t.OccurredOn);
        Assert.Equal(step.Id, t.PlanStepId);
        Assert.Equal(1, t.PlanRound);
        Assert.Equal(recipe.Id, t.RecipeId);
        Assert.Equal("Neem spray", t.What);
        Assert.Equal(["Neem"], t.Ingredients.Select(i => i.Name));
        Assert.Equal(7, t.DaysBeforeEating);
        Assert.Equal("Extra thorough", t.Notes);
        Assert.Equal(PestTreatmentKind.Treated, t.Kind);
        Assert.Equal([plant.Id], t.TreatedPlantIds);
        Assert.Null(t.NextDueOn);

        Assert.Equal(1, outcome.Step!.Number);
        Assert.Equal(1, outcome.Step.Count);
        Assert.Equal(1, outcome.Step.Round);
        Assert.Equal("Neem plan", outcome.Step.PlanName);
        Assert.Equal("Neem spray", outcome.Step.RecipeName);
        Assert.Equal(7, outcome.Step.DaysBeforeEating);
        Assert.Equal(Today, outcome.Step.DueOn);
    }

    [Fact]
    public void Logged_with_what_was_used_keeps_the_step_but_not_the_recipe()
    {
        var plant = AddPlant("A");
        var recipe = AddRecipe("Neem spray", 7);
        var item = AddCase(on: plant);
        var step = new PlanStep { What = "Spray", RecipeId = recipe.Id, DaysAfter = 0 };
        item.PlanSteps = [step];
        item.PlanStartedOn = Today;

        var outcome = Build(new SprayRequest([plant.Id], item.Id, Used: " Alcohol wipes ", DaysBeforeEating: 3));

        var t = outcome.Treatment!;
        Assert.Equal(step.Id, t.PlanStepId);
        Assert.Equal(1, t.PlanRound);
        Assert.Equal("Alcohol wipes", t.What);
        Assert.Null(t.RecipeId);
        Assert.Empty(t.Ingredients);
        Assert.Equal(3, t.DaysBeforeEating);
    }

    [Fact]
    public void A_repeating_plan_in_round_2_gets_round_2()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        var first = new PlanStep { DaysAfter = 0 };
        var second = new PlanStep { DaysAfter = 2 };
        item.PlanSteps = [first, second];
        item.PlanStartedOn = Today.AddDays(-7);
        item.PlanRepeatAfterDays = 7;
        foreach (var step in new[] { first, second })
            treatments.Add(new PestTreatment
            {
                CaseId = item.Id, PlanStepId = step.Id, PlanRound = 1, OccurredOn = Today.AddDays(-7),
                Kind = PestTreatmentKind.Treated, What = "Soap", TreatedPlantIds = [plant.Id]
            });

        var outcome = Build(new SprayRequest([plant.Id], item.Id, AsPlanned: true));

        Assert.Equal(2, outcome.Treatment!.PlanRound);
        Assert.Equal(first.Id, outcome.Treatment.PlanStepId);
        Assert.Equal(2, outcome.Step!.Round);
        Assert.Equal(Today, outcome.Step.DueOn);
    }

    [Fact]
    public void An_extra_treatment_logs_off_the_plan_with_no_step()
    {
        var plant = AddPlant("A");
        var item = AddCase(on: plant);
        var step = new PlanStep { DaysAfter = 0 };
        item.PlanSteps = [step];
        item.PlanStartedOn = Today;

        var outcome = Build(new SprayRequest([plant.Id], item.Id, Used: "Soap", Extra: true));

        var t = outcome.Treatment!;
        Assert.Null(t.PlanStepId);
        Assert.Equal(0, t.PlanRound);
        Assert.Equal("Soap", t.What);
        Assert.Null(outcome.Step);
    }

    [Fact]
    public void A_new_case_is_made_with_the_plants_as_its_plants_and_found_on()
    {
        var plant = AddPlant("A");

        var outcome = Build(new SprayRequest([plant.Id], NewCasePest: Pest.Thrips, Used: "Soap"));

        var newCase = outcome.NewCase!;
        Assert.Equal(Pest.Thrips, newCase.Pest);
        Assert.Equal(PestScope.PickedPlants, newCase.Scope);
        Assert.Equal([plant.Id], newCase.PlantIds);
        Assert.Equal([plant.Id], newCase.FoundOnPlantIds);
        Assert.Equal(Today, newCase.StartedOn);
        Assert.Equal(newCase.Id, outcome.Treatment!.CaseId);
        Assert.Equal([plant.Id], outcome.Treatment.TreatedPlantIds);
    }

    [Fact]
    public void The_treated_plants_are_the_distinct_plant_ids()
    {
        var a = AddPlant("A");
        var b = AddPlant("B");
        var item = AddCase(on: [a, b]);

        var outcome = Build(new SprayRequest([a.Id, b.Id, a.Id], item.Id, Used: "Soap"));

        Assert.Equal([a.Id, b.Id], outcome.Treatment!.TreatedPlantIds);
    }
}
