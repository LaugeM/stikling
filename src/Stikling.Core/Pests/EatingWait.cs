using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Pests;

/// <summary>
/// The wait before eating from a plant after a treatment, as the label on what was used says.
/// The app only repeats what was typed: it never works out a wait of its own, and never says
/// a harvest is safe. The wait belongs to the treatment, so a case being resolved doesn't end it.
/// </summary>
public static class EatingWait
{
    /// <summary>
    /// The day the wait on a case ends: the latest day any of its treatments says to wait until.
    /// Null when no treatment carries a wait. A day before this one is inside the wait.
    /// </summary>
    public static DateOnly? Until(IEnumerable<PestTreatment> treatments, Guid caseId) =>
        treatments
            .Where(t => !t.IsDeleted && t.CaseId == caseId)
            .Select(t => t.EatingWaitUntil)
            .Max();

    /// <summary>
    /// The treatments with a wait on any case covering the plant, open or resolved, since the wait
    /// runs on after the case is closed.
    /// </summary>
    public static IReadOnlyList<PestTreatment> WaitsFor(
        Plant plant,
        IEnumerable<PestCase> cases,
        IEnumerable<PestTreatment> treatments,
        Places places)
    {
        var covering = cases
            .Where(c => !c.IsDeleted && PestService.Covers(c, plant, places))
            .Select(c => c.Id)
            .ToHashSet();
        return treatments
            .Where(t => !t.IsDeleted && covering.Contains(t.CaseId) && t.EatingWaitUntil is not null)
            .ToList();
    }

    /// <summary>
    /// The day a harvest on <paramref name="day"/> has to wait until: the latest end among the
    /// treatments whose wait runs over that day. A harvest from before the treatment isn't inside
    /// its wait. Null when none is.
    /// </summary>
    public static DateOnly? On(IEnumerable<PestTreatment> waits, DateOnly day) =>
        waits
            .Where(t => t.EatingWaitUntil is { } until && t.OccurredOn <= day && day < until)
            .Select(t => t.EatingWaitUntil)
            .Max();

    /// <summary>Whether a wait ending on <paramref name="until"/> still covers <paramref name="day"/>: a day before it is inside the wait.</summary>
    public static bool Covers(DateOnly? until, DateOnly day) => until is { } u && day < u;
}
