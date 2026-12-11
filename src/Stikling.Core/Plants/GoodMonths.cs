using Stikling.Core.Models;

namespace Stikling.Core.Plants;

/// <summary>The kinds of care a plant can have good months for. Stored by name, as text.</summary>
public enum GoodMonthKind
{
    Cuttings,
    Repotting,
    Pruning,
    Dividing
}

/// <summary>
/// The months that suit taking cuttings from a plant, repotting, pruning and dividing it, as the person
/// picked them. A hint only: nothing is ever due or overdue because of it, and none of it is written to
/// the plant's history. A kind this version doesn't know is kept as it is stored and skipped.
/// </summary>
public static class GoodMonths
{
    public static IReadOnlyList<GoodMonthKind> Kinds { get; } = Enum.GetValues<GoodMonthKind>();

    /// <summary>The months picked for a kind of care, 1 to 12 in order. Empty when none are.</summary>
    public static IReadOnlyList<int> Of(Plant plant, GoodMonthKind kind) =>
        plant.GoodMonths?.GetValueOrDefault(kind.ToString()) is { } months
            ? [.. months.Where(m => m is >= 1 and <= 12).Distinct().Order()]
            : [];

    public static bool HasAny(Plant plant) => Kinds.Any(kind => Of(plant, kind).Count > 0);

    public static bool Suits(Plant plant, GoodMonthKind kind, int month) => Of(plant, kind).Contains(month);

    public static bool Same(Plant a, Plant b, GoodMonthKind kind) => Of(a, kind).SequenceEqual(Of(b, kind));

    /// <summary>
    /// Sets the months for one kind of care and leaves the other kinds alone. No months removes the kind, and
    /// a plant with no kinds left has no map, so it is stored like a plant that never had one.
    /// </summary>
    public static void Set(Plant plant, GoodMonthKind kind, IEnumerable<int> months)
    {
        var map = plant.GoodMonths is null ? [] : new Dictionary<string, List<int>>(plant.GoodMonths);
        List<int> picked = [.. months.Where(m => m is >= 1 and <= 12).Distinct().Order()];
        if (picked.Count > 0)
            map[kind.ToString()] = picked;
        else
            map.Remove(kind.ToString());
        plant.GoodMonths = map.Count > 0 ? map : null;
    }

    /// <summary>A copy of the map that shares nothing with it, so a copy of a plant can be changed on its own.</summary>
    public static Dictionary<string, List<int>>? CopyOf(Dictionary<string, List<int>>? map) =>
        map?.ToDictionary(pair => pair.Key, pair => pair.Value is null ? [] : new List<int>(pair.Value));

    /// <summary>How many plants in the collection each kind of care suits in the month, for the kinds that suit any.</summary>
    public static IReadOnlyList<GoodMonthCount> In(int month, IEnumerable<Plant> plants)
    {
        var here = plants.Where(p => !p.IsDeleted && p.InCollection).ToList();
        return
        [
            .. Kinds.Select(kind => new GoodMonthCount(kind, here.Count(p => Suits(p, kind, month))))
                .Where(count => count.Plants > 0)
        ];
    }
}

/// <summary>How many plants a kind of care suits in a month.</summary>
public sealed record GoodMonthCount(GoodMonthKind Kind, int Plants);
