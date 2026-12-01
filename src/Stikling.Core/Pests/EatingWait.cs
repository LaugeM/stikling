using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Pests;

/// <summary>
/// The wait before eating from a plant after a treatment, as the label on what was used says.
/// The app only repeats what was typed: it never works out a wait of its own, and never says
/// a harvest is safe.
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
    /// The day the wait over a plant ends: the latest wait on any open case covering it.
    /// Null when no open case has one.
    /// </summary>
    public static DateOnly? ForPlant(
        Plant plant,
        IEnumerable<PestCase> cases,
        IEnumerable<PestTreatment> treatments,
        Places places) =>
        PestService.CasesFor(plant, cases, places)
            .Select(c => Until(treatments, c.Id))
            .Max();

    /// <summary>Whether a wait ending on <paramref name="until"/> still covers <paramref name="day"/>: a day before it is inside the wait.</summary>
    public static bool Covers(DateOnly? until, DateOnly day) => until is { } u && day < u;
}
