using Stikling.Core.Mcp;
using Stikling.Core.Models;

namespace Stikling.Api.Mcp;

/// <summary>The sentences <c>log_pest_treatment</c> answers with, from what <see cref="SprayDraft"/> decided.</summary>
internal static class SprayAnswers
{
    public const string NoSuchPlant = "There is no plant with that id in this collection. Use find_plant to look it up.";

    /// <summary>What to answer when nothing should be saved: a sentence, or an object for the one that lists cases.</summary>
    public static object Stopped(SprayOutcome outcome)
    {
        var step = outcome.Step is { } info ? StepText(info) : "";
        return outcome.Stop switch
        {
            SprayStop.NoPlants => "Say which plants were sprayed. Use find_plant to get their ids.",
            SprayStop.UnknownPlant => NoSuchPlant,
            SprayStop.CaseNotFound => "There is no open pest case with that id.",
            SprayStop.CaseDoesNotCover =>
                "That pest case doesn't cover all of these plants. Log one case at a time, or add the plants to the case in the Stikling app.",
            SprayStop.PlantsInDifferentCases => "These plants are in different pest cases. Log them one case at a time.",
            SprayStop.WhichCase => new
            {
                message = "More than one open pest case covers these plants. Ask which pest they were sprayed against, and call again with that case's id as caseId.",
                cases = outcome.Cases.Select(c => new
                {
                    id = c.Id,
                    pest = c.Pest.ToString(),
                    startedOn = c.StartedOn.ToString("yyyy-MM-dd"),
                    plan = c.PlanName,
                }),
            },
            SprayStop.WhichPest =>
                "There is no open pest case for these plants. Ask what pest they were sprayed against, and call again with pest set. That opens a new case.",
            SprayStop.CaseWatched =>
                "This pest case is being watched to see whether the pest is gone, and a new treatment would restart that. Nothing was saved. Set the case back to treating in the Stikling app first.",
            SprayStop.AlreadyTreatedToday =>
                "This pest case already has a treatment today, from here or from the Stikling app. Nothing was saved, so today's round isn't split in two. Tick the plants off in today's round in the app.",
            SprayStop.StepNotDue =>
                $"This is {step}, and it isn't due until {outcome.Step?.DueOn:yyyy-MM-dd}. Ask whether this was an extra treatment outside the plan. If it was, call again with extra set to true and used set to what was used.",
            SprayStop.ConfirmStep =>
                $"This is {step}, and the plan says {PlanSays(outcome.Step)}. Ask whether that is what was used. If it was, call again with asPlanned set to true. If not, call again with used set to what was used.",
            SprayStop.WhatWasUsed => "Ask what the plants were sprayed or treated with, and call again with used set to it.",
            SprayStop.BothUsedAndAsPlanned => "Give either asPlanned or used, not both.",
            _ => "Stikling can't save this: " + string.Join(" ", outcome.Errors),
        };
    }

    /// <summary>The answer once the treatment is saved.</summary>
    public static object Saved(SprayOutcome outcome, PestCase pestCase, IReadOnlyList<Plant> sprayed, DateOnly today)
    {
        var treatment = outcome.Treatment!;
        var step = outcome.Step is { } info
            ? StepText(info) + (info.Round > 1 ? $", round {info.Round}" : "")
            : null;
        var used = string.IsNullOrWhiteSpace(treatment.What) ? outcome.Step?.RecipeName : treatment.What;
        var names = sprayed.Select(p => p.DisplayName).ToList();
        var newCase = outcome.NewCase is not null;

        var message = $"Saved: treated {string.Join(", ", names)} against {Readable(pestCase.Pest)} today";
        if (step is not null)
            message += $", {step}";
        if (!string.IsNullOrWhiteSpace(used))
            message += $", with {used}";
        message += ".";
        if (newCase)
            message += " Opened a new pest case for this.";

        return new
        {
            saved = "pest treatment",
            plants = names,
            pest = pestCase.Pest.ToString(),
            caseId = pestCase.Id,
            newCase,
            step,
            used = string.IsNullOrWhiteSpace(used) ? null : used,
            daysBeforeEating = treatment.DaysBeforeEating,
            date = today.ToString("yyyy-MM-dd"),
            message,
        };
    }

    private static string StepText(PlanStepInfo step) =>
        string.IsNullOrWhiteSpace(step.PlanName)
            ? $"step {step.Number} of {step.Count} of the plan"
            : $"step {step.Number} of {step.Count} in {step.PlanName}";

    private static string PlanSays(PlanStepInfo? step)
    {
        if (step is null)
            return "";
        var says = step.RecipeName ?? step.What;
        return step.DaysBeforeEating is { } days ? $"{says}, waiting {days} days before eating" : says ?? "";
    }

    private static string Readable(Pest pest) => pest switch
    {
        Pest.SpiderMites => "spider mites",
        Pest.Thrips => "thrips",
        Pest.FungusGnats => "fungus gnats",
        Pest.Mealybugs => "mealybugs",
        Pest.Scale => "scale",
        Pest.Aphids => "aphids",
        Pest.Whitefly => "whitefly",
        _ => "a pest",
    };
}
