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
    public static LineageOrigin For(Plant plant, IEnumerable<Plant> all) =>
        For(plant, ById(all));

    /// <summary>The origin of a propagation. Its parent plant is the first ancestor.</summary>
    public static LineageOrigin For(Propagation propagation, IEnumerable<Plant> all) =>
        Walk(CleanNote(propagation.NameNote), propagation.ParentPlantId, ById(all), []);

    /// <summary>
    /// Every plant in the collection that has the code, whether it wrote it itself or only inherits it, except
    /// <paramref name="except"/>. Plants that live elsewhere and deleted ones are left out. Sorted by name.
    /// </summary>
    public static IReadOnlyList<Plant> SharingCode(string code, IEnumerable<Plant> all, Guid? except = null)
    {
        var key = CodeKey(code);
        if (key is null)
            return [];
        var byId = ById(all);
        return byId.Values
            .Where(p => !p.LivesElsewhere && p.Id != except && CodeKey(For(p, byId).Code) == key)
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
    }

    internal static LineageOrigin For(Plant plant, Dictionary<Guid, Plant> byId) =>
        Walk(CleanNote(plant.NameNote), plant.ParentPlantId, byId, [plant.Id]);

    private static LineageOrigin Walk(string? own, Guid? parentId, Dictionary<Guid, Plant> byId, HashSet<Guid> seen)
    {
        Plant? wild = null;
        string? carried = null;
        var code = CodeKey(own) is not null ? own : null;

        while (parentId is { } id && byId.TryGetValue(id, out var parent) && seen.Add(id))
        {
            wild ??= parent.Raised == RaisedAs.WildCollected ? parent : null;
            var note = CleanNote(parent.NameNote);
            carried ??= note;
            if (code is null && CodeKey(note) is not null)
                code = note;
            parentId = parent.ParentPlantId;
        }

        return new LineageOrigin(wild, carried, code);
    }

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
