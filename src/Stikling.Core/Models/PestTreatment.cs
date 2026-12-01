using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Models;

/// <summary>
/// Whether something was used on the plants, they were only looked over, or a sticky trap was
/// counted.
/// </summary>
[JsonConverter(typeof(JsonStringEnumConverter<PestTreatmentKind>))]
public enum PestTreatmentKind
{
    Treated,

    /// <summary>Looked the plants over while the case is being watched.</summary>
    Checked,

    /// <summary>Counted what's on a sticky trap, put up a new one, or both.</summary>
    TrapCount
}

/// <summary>The most days a label's wait can be typed as.</summary>
public static class RecipeDaysBeforeEating
{
    public const int Max = 365;
}

/// <summary>
/// One treatment on a case: a spray, a wipe-down, a soil drench. Or, once the case is only being
/// watched, a check that the pests haven't come back, or a count of a sticky trap. It belongs to
/// the case rather than to a plant, because a case is treated as a whole.
/// </summary>
public sealed class PestTreatment : Entity
{
    public Guid CaseId { get; set; }

    /// <summary>
    /// The round of the case's plan this treatment was made for, when the plan starts over. 0 is
    /// every treatment from before rounds existed and is read as round 1.
    /// </summary>
    public int PlanRound { get; set; }

    /// <summary>
    /// The plant a check outside a case was for, and then <see cref="CaseId"/> is empty. It's a
    /// check on a single plant ("checked, no signs"). It is not a new care kind, because an
    /// unknown enum value would stop older versions on other devices from loading care logs,
    /// while older versions simply never match an empty case id.
    /// </summary>
    public Guid? PlantId { get; set; }

    public PestTreatmentKind Kind { get; set; } = PestTreatmentKind.Treated;

    /// <summary>The day it was done, which can be earlier than when it was written down.</summary>
    public DateOnly OccurredOn { get; set; }

    /// <summary>
    /// What was used, e.g. "alcohol spray, both sides of the leaves". With a recipe it's the
    /// recipe's name as it was that day.
    /// </summary>
    public string? What { get; set; }

    /// <summary>The recipe it was made from, for counting how often each one is used.</summary>
    public Guid? RecipeId { get; set; }

    /// <summary>
    /// What went in, copied from the recipe on the day, so editing or deleting the recipe
    /// leaves this entry alone. Empty when no recipe was used.
    /// </summary>
    public List<RecipeIngredient> Ingredients { get; set; } = [];

    /// <summary>How the recipe said to use it, copied the same way.</summary>
    public string? Method { get; set; }

    public string? Notes { get; set; }

    /// <summary>The plants, propagations and pots named with an @ in <see cref="Notes"/>. Null when none are, and on every older treatment.</summary>
    public List<Mention>? Mentions { get; set; }

    /// <summary>
    /// When the next treatment is due, when it shouldn't simply be the case's interval. Left
    /// empty the interval decides, so this is only filled in when you want a different gap.
    /// </summary>
    public DateOnly? NextDueOn { get; set; }

    /// <summary>
    /// A trap count: how many are on the trap in all, not how many are new. The app works out
    /// what was caught since last time. Null when a new trap was only put up.
    /// </summary>
    public int? OnTrap { get; set; }

    /// <summary>
    /// A trap count: a fresh trap went up that day, after counting the old one if there was a
    /// count, so the next count starts from nothing.
    /// </summary>
    public bool NewTrap { get; set; }

    /// <summary>The step of the case's plan this treatment was for. Only on a treatment.</summary>
    public Guid? PlanStepId { get; set; }

    /// <summary>
    /// Natural enemies were released, like predatory mites or nematodes, and <see cref="What"/> says
    /// which and how much. It is an ordinary treatment otherwise, so older versions show it as a
    /// treatment with its text. It is a flag and not a kind, because an unknown enum value would stop
    /// older versions from loading the treatments.
    /// </summary>
    public bool IsRelease { get; set; }

    /// <summary>
    /// A step of the plan that was skipped. Saved as a treatment with nothing in it but the date
    /// and notes, so older versions show it as a treatment without text.
    /// </summary>
    public bool Skipped { get; set; }

    /// <summary>
    /// The plants a treatment has reached so far, when it is being ticked off plant by plant.
    /// Null means it covered the whole case, which is how every older treatment reads. An empty
    /// list is a treatment just started, with nothing ticked yet.
    /// </summary>
    public List<Guid>? TreatedPlantIds { get; set; }

    /// <summary>
    /// Days to wait before eating from the plants, as the label on what was used says. Typed in,
    /// never worked out, and null when the label doesn't say or the entry is older than this field.
    /// </summary>
    public int? DaysBeforeEating { get; set; }

    /// <summary>
    /// The day the label's wait ends, for a treatment that carries one. A harvest from this
    /// day on, and before the day it ends, is inside the wait. Null for 0 days, which is no wait.
    /// </summary>
    [JsonIgnore]
    public DateOnly? EatingWaitUntil =>
        DaysBeforeEating is > 0 and var days && Kind == PestTreatmentKind.Treated && !Skipped
            ? OccurredOn.AddDays(days)
            : null;

    public PestTreatment Copy()
    {
        var copy = (PestTreatment)MemberwiseClone();
        copy.TreatedPlantIds = TreatedPlantIds is null ? null : [.. TreatedPlantIds];
        copy.Ingredients = [.. Ingredients.Select(i => i.Copy())];
        copy.Mentions = Mentions is null ? null : [.. Mentions];
        return copy;
    }

    /// <summary>Fills in the recipe as it is today, replacing whatever was typed.</summary>
    public void Use(TreatmentRecipe recipe)
    {
        RecipeId = recipe.Id;
        What = recipe.Name?.Trim();
        Ingredients = recipe.CopyIngredients();
        Method = Clean(recipe.Method);
        DaysBeforeEating = recipe.DaysBeforeEating;
    }

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();

        if (CaseId == Guid.Empty && PlantId is null)
            errors.Add(Strings.Pests.TreatmentNeedsCase);
        else if (CaseId != Guid.Empty && PlantId is not null)
            errors.Add(Strings.Pests.CheckCaseOrPlant);
        else if (PlantId is not null && Kind != PestTreatmentKind.Checked)
            errors.Add(Strings.Pests.OnlyCheckOnPlant);

        if (OccurredOn > today)
            errors.Add(Strings.Pests.DateInFuture);

        if (NextDueOn is { } next && next < OccurredOn)
            errors.Add(Strings.Pests.NextTreatmentBeforeThis);

        var treated = What is not null || NextDueOn is not null || RecipeId is not null || Ingredients.Count > 0 || Method is not null || DaysBeforeEating is not null;
        var trapped = OnTrap is not null || NewTrap;

        if (Kind == PestTreatmentKind.Checked && (treated || trapped))
            errors.Add(Strings.Pests.CheckOnlyDateNotes);

        if (Kind == PestTreatmentKind.Treated && trapped)
            errors.Add(Strings.Pests.TreatmentNoTrapCount);

        if (Kind == PestTreatmentKind.TrapCount)
        {
            if (treated)
                errors.Add(Strings.Pests.TrapCountOnlyCount);
            else if (OnTrap is null && !NewTrap)
                errors.Add(Strings.Pests.TrapCountFillIn);

            if (OnTrap < 0)
                errors.Add(Strings.Pests.TrapCountBelowZero);
        }

        if (Skipped && (PlanStepId is null || Kind != PestTreatmentKind.Treated || treated || trapped))
            errors.Add(Strings.Pests.SkippedStepOnlyDateNotes);

        if (IsRelease)
        {
            if (Kind != PestTreatmentKind.Treated || Skipped)
                errors.Add(Strings.Pests.ReleaseOnlyTreatment);
            else if (RecipeId is not null || Ingredients.Count > 0 || Method is not null)
                errors.Add(Strings.Pests.ReleaseNoRecipe);

            if (string.IsNullOrWhiteSpace(What))
                errors.Add(Strings.Pests.ReleaseNeedsWhat);
        }

        if (DaysBeforeEating is < 0 or > RecipeDaysBeforeEating.Max)
            errors.Add(Strings.Pests.DaysBeforeEatingRange);

        if (PlanStepId is not null && Kind != PestTreatmentKind.Treated)
            errors.Add(Strings.Pests.OnlyTreatmentIsStep);

        errors.AddRange(RecipeIngredient.Validate(Ingredients));

        return errors;
    }
}
