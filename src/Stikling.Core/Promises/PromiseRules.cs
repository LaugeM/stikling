using Stikling.Core.Models;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Promises;

/// <summary>A propagation at the stage where it can be handed over, with what is promised from it.</summary>
/// <param name="Propagation">The batch of cuttings, seedlings or offsets.</param>
/// <param name="Promises">The promises still held back for someone, newest made last.</param>
public sealed record RootedReservation(Propagation Propagation, IReadOnlyList<Promise> Promises);

/// <summary>
/// What is promised to someone, read out of the records: which promises belong to one thing, how much of a
/// batch is held back, and which batches are ready to hand over. Nothing here changes a record.
/// </summary>
public static class PromiseRules
{
    /// <summary>
    /// The promises of one plant, batch, seed lot or pollen: the open ones first, since those are what is
    /// still to happen, then the newest made first. A promise a later version of the app wrote, with a kind
    /// this one doesn't know, is left out.
    /// </summary>
    public static IReadOnlyList<Promise> For(IEnumerable<Promise> all, PromiseOf of, Guid subjectId) =>
        [.. all
            .Where(p => !p.IsDeleted && p.Of == of && p.SubjectId == subjectId)
            .OrderByDescending(p => p.IsOpen)
            .ThenByDescending(p => p.MadeOn)];

    /// <summary>
    /// How many units of a batch are held back for someone. A promise of a whole plant or without a count
    /// counts as one.
    /// </summary>
    public static int ReservedCount(IEnumerable<Promise> all, Guid propagationId) =>
        all.Where(p => p.IsReserved && p.Of == PromiseOf.Propagation && p.SubjectId == propagationId)
            .Sum(p => p.Count ?? 1);

    /// <summary>Whether something is held back for someone, so a whole plant is no longer offered to anyone else.</summary>
    public static bool AnyReserved(IEnumerable<Promise> all, PromiseOf of, Guid subjectId) =>
        all.Any(p => p.IsReserved && p.Of == of && p.SubjectId == subjectId);

    /// <summary>
    /// Who the reserved promises of one thing are for, each name once however it was written, oldest promise
    /// first. A promise with no name to show is left out.
    /// </summary>
    public static IReadOnlyList<string> ReservedNames(IEnumerable<Promise> all, PromiseOf of, Guid subjectId) =>
        [.. all
            .Where(p => p.IsReserved && p.Of == of && p.SubjectId == subjectId)
            .OrderBy(p => p.MadeOn)
            .Select(p => p.To?.Trim() ?? "")
            .Where(name => name.Length > 0)
            .Distinct(StringComparer.CurrentCultureIgnoreCase)];

    /// <summary>
    /// The batches that have rooted and still have something left, with the promises held back from them.
    /// This is what Today shows: nothing is ready to hand over before it has roots, and a finished batch has
    /// nothing to give.
    /// </summary>
    public static IReadOnlyList<RootedReservation> RootedReservations(IEnumerable<Propagation> propagations, IEnumerable<Promise> promises)
    {
        var reserved = promises.Where(p => p.IsReserved && p.Of == PromiseOf.Propagation).ToList();
        var rooted = propagations
            .Where(p => !p.IsDeleted && p.IsActive && p.Stage == PropagationStage.Rooted && p.RemainingCount > 0)
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .Select(p => (Propagation: p, Promises: For(reserved, PromiseOf.Propagation, p.Id)))
            .Where(r => r.Promises.Count > 0);
        return [.. rooted.Select(r => new RootedReservation(r.Propagation, r.Promises))];
    }

    /// <summary>Where a promise stands, as the words for it. Null is a state a later version wrote.</summary>
    public static string StateText(PromiseState? state) => state switch
    {
        PromiseState.Asked => Strings.Promises.StateAsked,
        PromiseState.Reserved => Strings.Promises.StateReserved,
        PromiseState.HandedOver => Strings.Promises.StateHandedOver,
        PromiseState.Sold => Strings.Promises.StateSold,
        PromiseState.OwedBack => Strings.Promises.StateOwedBack,
        PromiseState.Dropped => Strings.Promises.StateDropped,
        _ => Strings.Promises.StateUnknown
    };
}
