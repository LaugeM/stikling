using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Rooms;
using Stikling.Core.Today;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Mcp;

/// <summary>"I sprayed these plants against pests today", as far as it's known yet.</summary>
public sealed record SprayRequest(
    IReadOnlyList<Guid> PlantIds,
    Guid? CaseId = null,
    Pest? NewCasePest = null,
    string? Used = null,
    bool AsPlanned = false,
    bool Extra = false,
    int? DaysBeforeEating = null,
    string? Notes = null);

/// <summary>Why nothing should be saved yet, and what to ask for.</summary>
public enum SprayStop
{
    NoPlants,
    UnknownPlant,
    CaseNotFound,
    CaseDoesNotCover,
    PlantsInDifferentCases,
    WhichCase,
    WhichPest,
    CaseWatched,
    AlreadyTreatedToday,
    StepNotDue,
    ConfirmStep,
    WhatWasUsed,
    BothUsedAndAsPlanned,
    NotValid
}

/// <summary>The plan step that applies, when one does.</summary>
public sealed record PlanStepInfo(int Number, int Count, int Round, string? PlanName,
    string? What, string? RecipeName, int? DaysBeforeEating, DateOnly? DueOn);

/// <summary>An open case, for picking when more than one could be meant.</summary>
public sealed record CaseInfo(Guid Id, Pest Pest, DateOnly StartedOn, string? PlanName);

/// <summary>
/// The answer to a spray request: either why nothing should be saved (Stop), or a treatment
/// ready to save, with NewCase set when that case must be saved first.
/// </summary>
public sealed record SprayOutcome(
    PestTreatment? Treatment,
    PestCase? NewCase,
    SprayStop? Stop,
    PlanStepInfo? Step,
    IReadOnlyList<CaseInfo> Cases,
    IReadOnlyList<string> Errors);

/// <summary>
/// Builds the treatment for "I sprayed these plants against pests today", following the case's
/// plan when it has one running. It saves nothing.
/// </summary>
public static class SprayDraft
{
    public static SprayOutcome Build(SprayRequest request, IReadOnlyList<Plant> plants,
        IReadOnlyList<PestCase> cases, IReadOnlyList<PestTreatment> treatments,
        IReadOnlyList<TreatmentRecipe> recipes, Places places, DateOnly today, PutOffs? putOffs = null)
    {
        // 1. The plants have to be there, and only counted once each
        var ids = request.PlantIds.Distinct().ToList();
        if (ids.Count == 0)
            return Stop(SprayStop.NoPlants);
        var sprayed = new List<Plant>();
        foreach (var id in ids)
        {
            if (plants.FirstOrDefault(p => p.Id == id && !p.IsDeleted) is not { } plant)
                return Stop(SprayStop.UnknownPlant);
            sprayed.Add(plant);
        }

        // 2. A case named has to be open and cover every plant
        var open = cases.Where(c => !c.IsDeleted && c.IsOpen).ToList();
        PestCase? pestCase;
        PestCase? newCase = null;
        if (request.CaseId is { } caseId)
        {
            pestCase = open.FirstOrDefault(c => c.Id == caseId);
            if (pestCase is null)
                return Stop(SprayStop.CaseNotFound);
            if (!sprayed.All(p => PestService.Covers(pestCase, p, places)))
                return Stop(SprayStop.CaseDoesNotCover);
        }
        else
        {
            // 3. The open cases that cover every plant: more than one to pick from, one is it,
            //    none but some plant is in one means they're spread over cases, and none at all
            //    starts a new case when the pest is known
            var covering = open.Where(c => sprayed.All(p => PestService.Covers(c, p, places))).ToList();
            if (covering.Count > 1)
                return new SprayOutcome(null, null, SprayStop.WhichCase, null,
                    [.. covering.Select(c => new CaseInfo(c.Id, c.Pest, c.StartedOn, c.PlanName))], []);
            if (covering.Count == 1)
            {
                pestCase = covering[0];
            }
            else if (open.Any(c => sprayed.Any(p => PestService.Covers(c, p, places))))
            {
                return Stop(SprayStop.PlantsInDifferentCases);
            }
            else if (request.NewCasePest is { } pest)
            {
                newCase = PestService.Start(today);
                newCase.Pest = pest;
                newCase.Scope = PestScope.PickedPlants;
                newCase.PlantIds = [.. ids];
                newCase.FoundOnPlantIds = [.. ids];
                pestCase = newCase;
            }
            else
            {
                return Stop(SprayStop.WhichPest);
            }
        }

        // 4. A case being watched only gets looked at in the app, where the clean count restarts
        if (pestCase.Status == PestCaseStatus.Monitoring)
            return Stop(SprayStop.CaseWatched);

        // 5. Already treated today, whether an earlier call logged it or the app started a round
        var caseTreatments = PestService.TreatmentsFor(treatments, pestCase.Id);
        if (caseTreatments.Any(t => t.Kind == PestTreatmentKind.Treated && !t.Skipped && !t.IsRelease && t.OccurredOn == today))
            return Stop(SprayStop.AlreadyTreatedToday);

        // 6. The plan says what was used, so both can't be given
        if (request.AsPlanned && !string.IsNullOrWhiteSpace(request.Used))
            return Stop(SprayStop.BothUsedAndAsPlanned);

        // 7. A running plan decides the step, unless this is an extra treatment off the plan
        PestTreatment? treatment = null;
        PlanStepInfo? step = null;
        var index = pestCase.PlanRunning ? PlanProgress.CurrentIndex(pestCase, treatments) : -1;
        if (!request.Extra && index >= 0)
        {
            var planStep = pestCase.PlanSteps[index];
            var round = PlanProgress.CurrentRound(pestCase, treatments);
            var due = PlanProgress.DueOn(pestCase, treatments, index, putOffs);
            var recipe = planStep.RecipeId is { } recipeId
                ? recipes.FirstOrDefault(r => r.Id == recipeId && !r.IsDeleted)
                : null;
            step = new PlanStepInfo(index + 1, pestCase.PlanSteps.Count, round, pestCase.PlanName,
                planStep.What, recipe?.Name, recipe?.DaysBeforeEating, due);

            if (due is { } dueOn && dueOn > today)
                return new SprayOutcome(null, null, SprayStop.StepNotDue, step, [], []);
            if (!request.AsPlanned && string.IsNullOrWhiteSpace(request.Used))
                return new SprayOutcome(null, null, SprayStop.ConfirmStep, step, [], []);

            treatment = request.AsPlanned
                ? PlanProgress.StartStep(pestCase, planStep, today, recipes, round)
                : new PestTreatment
                {
                    CaseId = pestCase.Id,
                    OccurredOn = today,
                    PlanStepId = planStep.Id,
                    PlanRound = round,
                    What = Clean(request.Used),
                    DaysBeforeEating = request.DaysBeforeEating,
                };

            // A wait the person gave wins over the recipe's, also on a confirmed step
            if (request.AsPlanned && request.DaysBeforeEating is { } days)
                treatment.DaysBeforeEating = days;
        }
        else
        {
            // 8. Off the plan there is no step to follow, so something has to have been used
            if (string.IsNullOrWhiteSpace(request.Used))
                return new SprayOutcome(null, null, SprayStop.WhatWasUsed, null, [], []);
            treatment = new PestTreatment
            {
                CaseId = pestCase.Id,
                OccurredOn = today,
                What = Clean(request.Used),
                DaysBeforeEating = request.DaysBeforeEating,
            };
        }

        // 9. Every treatment is a treating of exactly these plants, never a whole-case one
        treatment.Kind = PestTreatmentKind.Treated;
        treatment.TreatedPlantIds = [.. ids];
        treatment.NextDueOn = null;
        treatment.Notes = Clean(request.Notes);

        // 10. It has to pass like one saved in the app
        var errors = treatment.Validate(today).ToList();
        if (newCase is not null)
            errors.AddRange(newCase.Validate(today));
        if (errors.Count > 0)
            return new SprayOutcome(null, null, SprayStop.NotValid, step, [], errors);

        return new SprayOutcome(treatment, newCase, null, step, [], []);
    }

    private static SprayOutcome Stop(SprayStop stop) => new(null, null, stop, null, [], []);
}
