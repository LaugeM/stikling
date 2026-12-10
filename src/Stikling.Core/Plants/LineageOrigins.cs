using System.Text.RegularExpressions;
using Stikling.Core.Models;

namespace Stikling.Core.Plants;

/// <summary>
/// Where a plant's wild material and its locality or code come from, worked out from its parents each time.
/// Nothing is written to the descendants, so older plants show it too.
/// </summary>
public static partial class LineageOrigins
{
    /// <summary>
    /// The note with whitespace runs collapsed, upper-cased so two notes written the same way match. Null when
    /// it has no digit: a locality alone like "Sumatra" is not a code and groups nothing.
    /// </summary>
    public static string? CodeKey(string? note)
    {
        var cleaned = CleanNote(note);
        return cleaned is not null && cleaned.Any(char.IsDigit) ? cleaned.ToUpperInvariant() : null;
    }

    /// <summary>The origin of a plant, from its parents. Never reads a deleted plant.</summary>
    /// <param name="crossings">Where the pollen parents are found. Without it every plant follows its one parent.</param>
    public static LineageOrigin For(Plant plant, IEnumerable<Plant> all, LineageCrossings? crossings = null) =>
        For(plant, ById(all), crossings ?? LineageCrossings.None);

    /// <summary>The origin of a propagation. Its parent plant is the first ancestor.</summary>
    public static LineageOrigin For(Propagation propagation, IEnumerable<Plant> all, LineageCrossings? crossings = null)
    {
        crossings ??= LineageCrossings.None;
        return Walk(CleanNote(propagation.NameNote),
            new Step(propagation.ParentPlantId, propagation.ParentIsGuess, crossings.CrossOf(propagation)),
            ById(all), crossings, []);
    }

    /// <summary>
    /// Every plant in the collection that has the code, whether it wrote it itself or only inherits it, except
    /// <paramref name="except"/>. Plants that live elsewhere and deleted ones are left out. Sorted by name.
    /// It follows the same rules as <see cref="For(Plant, IEnumerable{Plant}, LineageCrossings?)"/>.
    /// </summary>
    public static IReadOnlyList<Plant> SharingCode(string code, IEnumerable<Plant> all, Guid? except = null,
        LineageCrossings? crossings = null)
    {
        var key = CodeKey(code);
        if (key is null)
            return [];
        var byId = ById(all);
        crossings ??= LineageCrossings.None;
        return byId.Values
            .Where(p => !p.LivesElsewhere && p.Id != except && CodeKey(For(p, byId, crossings).Code) == key)
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
    }

    private static LineageOrigin For(Plant plant, Dictionary<Guid, Plant> byId, LineageCrossings crossings) =>
        Walk(CleanNote(plant.NameNote), new Step(plant.ParentPlantId, plant.ParentIsGuess, crossings.CrossOf(plant)),
            byId, crossings, [plant.Id]);

    /// <summary>The link from a record to its seed parent, and the cross it was sown from when it has one.</summary>
    private readonly record struct Step(Guid? ParentId, bool Guess, Cross? Cross);

    /// <summary>
    /// Goes up the line from a record. It stops at a guessed parent, at one that is gone, at a cycle, and at a
    /// cross of two different plants. There it carries a code only when both parents lead to the same one, and is wild
    /// only when both parents are or come from wild material.
    /// </summary>
    private static LineageOrigin Walk(string? own, Step step, Dictionary<Guid, Plant> byId, LineageCrossings crossings,
        HashSet<Guid> seen)
    {
        Plant? wild = null;
        string? carried = null;
        var code = CodeKey(own) is not null ? own : null;

        while (!step.Guess && step.ParentId is { } id && byId.TryGetValue(id, out var parent) && seen.Add(id))
        {
            if (HasOtherPollenParent(step.Cross, id))
            {
                var pollen = step.Cross!.PollenParentPlantId is { } pollenId && !seen.Contains(pollenId)
                    && byId.TryGetValue(pollenId, out var found) ? found : null;
                if (pollen is not null)
                {
                    var seedSide = Side(parent, byId, crossings, seen);
                    var pollenSide = Side(pollen, byId, crossings, seen);
                    if (CodeKey(seedSide.Code) is { } key && key == CodeKey(pollenSide.Code))
                    {
                        carried ??= seedSide.Code;
                        code ??= seedSide.Code;
                    }
                    if (seedSide.Wild is not null && pollenSide.Wild is not null)
                        wild ??= seedSide.Wild;
                }
                break;
            }

            wild ??= parent.Raised == RaisedAs.WildCollected ? parent : null;
            var note = CleanNote(parent.NameNote);
            carried ??= note;
            if (code is null && CodeKey(note) is not null)
                code = note;
            step = new Step(parent.ParentPlantId, parent.ParentIsGuess, crossings.CrossOf(parent));
        }

        return new LineageOrigin(wild, carried, code);
    }

    /// <summary>What one parent of a cross is, counting the plant itself: its own note first, then its line.</summary>
    private static (string? Code, Plant? Wild) Side(Plant plant, Dictionary<Guid, Plant> byId, LineageCrossings crossings,
        HashSet<Guid> seen)
    {
        var visited = new HashSet<Guid>(seen) { plant.Id };
        var origin = Walk(CleanNote(plant.NameNote),
            new Step(plant.ParentPlantId, plant.ParentIsGuess, crossings.CrossOf(plant)), byId, crossings, visited);
        return (origin.Code, plant.Raised == RaisedAs.WildCollected ? plant : origin.WildSource);
    }

    /// <summary>
    /// A cross whose pollen parent is not the seed parent: another plant, or only a name. A self, and a cross with
    /// no pollen parent recorded, leave the one parent to follow.
    /// </summary>
    private static bool HasOtherPollenParent(Cross? cross, Guid seedParentId) =>
        cross is not null
        && !cross.IsSelf
        && cross.PollenParentPlantId != seedParentId
        && (cross.PollenParentPlantId is not null || !string.IsNullOrWhiteSpace(cross.PollenParentName));

    private static Dictionary<Guid, Plant> ById(IEnumerable<Plant> all) =>
        all.Where(p => !p.IsDeleted).GroupBy(p => p.Id).ToDictionary(g => g.Key, g => g.First());

    private static string? CleanNote(string? note) =>
        string.IsNullOrWhiteSpace(note) ? null : Spaces().Replace(note.Trim(), " ");

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();
}

/// <param name="WildSource">The nearest ancestor that was wild collected, never the plant itself.</param>
/// <param name="CarriedNote">The nearest locality or code written on an ancestor, never the plant's own.</param>
/// <param name="Code">The first note that has a digit, the plant's own then its parents', as written. Null when none.</param>
public sealed record LineageOrigin(Plant? WildSource, string? CarriedNote, string? Code);

/// <summary>
/// Finds the cross a plant or a propagation was sown from, through its seed lot, so the lineage can see a pollen
/// parent. Records that were deleted are left out, like <see cref="Crosses.CrossBook"/> does.
/// </summary>
public sealed class LineageCrossings
{
    public static LineageCrossings None { get; } = new([], [], []);

    private readonly Dictionary<Guid, Propagation> propagations;
    private readonly Dictionary<Guid, SeedLot> lots;
    private readonly Dictionary<Guid, Cross> crosses;

    public LineageCrossings(IEnumerable<Propagation> propagations, IEnumerable<SeedLot> lots, IEnumerable<Cross> crosses)
    {
        this.propagations = Index(propagations);
        this.lots = Index(lots);
        this.crosses = Index(crosses);
    }

    /// <summary>The cross a propagation was sown from, or null when it was not sown from a lot of one.</summary>
    internal Cross? CrossOf(Propagation propagation) =>
        propagation.SeedLotId is { } lotId && lots.TryGetValue(lotId, out var lot)
        && lot.CrossId is { } crossId && crosses.TryGetValue(crossId, out var cross)
            ? cross
            : null;

    /// <summary>The cross a plant grew from, through the propagation it was potted up from.</summary>
    internal Cross? CrossOf(Plant plant) =>
        plant.FromPropagationId is { } id && propagations.TryGetValue(id, out var propagation)
            ? CrossOf(propagation)
            : null;

    private static Dictionary<Guid, T> Index<T>(IEnumerable<T> records) where T : Entity =>
        records.Where(r => !r.IsDeleted).GroupBy(r => r.Id).ToDictionary(g => g.Key, g => g.First());
}
