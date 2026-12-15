using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Rooms;
using Stikling.Core.Search;

namespace Stikling.Core.Mcp;

/// <summary>One plant a query could be about.</summary>
public sealed record PlantCandidate(Guid Id, string Name, string? Place, string? Number);

/// <summary>The plants a query matches: the first few of them, and how many there are in all.</summary>
public sealed record PlantMatches(IReadOnlyList<PlantCandidate> Candidates, int Total)
{
    /// <summary>Exactly one plant matched.</summary>
    public bool Certain => Total == 1;
}

/// <summary>Finds the plants a name, nickname or collection number could be about.</summary>
public static class PlantFinder
{
    /// <summary>How many candidates to return at most.</summary>
    public const int Max = 5;

    public static PlantMatches Find(string? query, IEnumerable<Plant> plants, Places places)
    {
        var q = query?.Trim();
        if (string.IsNullOrEmpty(q))
            return new([], 0);

        var live = plants.Where(p => !p.IsDeleted && p.InCollection).ToList();

        // A collection number, with or without its #, matches by number only
        var number = q.StartsWith('#') ? q[1..] : q;
        var byNumber = live
            .Where(p => string.Equals(p.CollectionNumber?.Trim(), number, StringComparison.OrdinalIgnoreCase))
            .ToList();
        var matches = byNumber.Count > 0
            ? byNumber
            : live.Where(p => PlantPickSearch.Matches(p, places.NameOf(p.PlaceId), q)).ToList();

        // A plant named exactly like the query comes first, then the rest by name
        var folded = SearchText.Fold(q);
        var ordered = matches
            .OrderBy(p => IsNamedExactly(p, folded) ? 0 : 1)
            .ThenBy(p => p.DisplayName, StringComparer.OrdinalIgnoreCase)
            .ToList();

        return new(
            [.. ordered.Take(Max).Select(p =>
                new PlantCandidate(p.Id, p.DisplayName, places.NameOf(p.PlaceId), p.CollectionNumber))],
            ordered.Count);
    }

    private static bool IsNamedExactly(Plant plant, string foldedQuery) =>
        SearchText.Fold(plant.DisplayName) == foldedQuery || SearchText.Fold(plant.Nickname) == foldedQuery;
}
