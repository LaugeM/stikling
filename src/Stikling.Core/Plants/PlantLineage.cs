using Strings = Stikling.Core.Resources;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Plants;

/// <summary>Parent/offspring lookups between plants.</summary>
public static class PlantLineage
{
    /// <summary>Plants whose parent is the given plant, sorted by name.</summary>
    public static IReadOnlyList<Plant> Offspring(Plant plant, IEnumerable<Plant> all) =>
        all.Where(p => !p.IsDeleted && p.ParentPlantId == plant.Id)
           .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
           .ToList();

    /// <summary>The plant's parent, then its parent and so on (nearest first). Stops safely on cycles.</summary>
    public static IReadOnlyList<Plant> Ancestors(Plant plant, IEnumerable<Plant> all) =>
        Ancestors(plant, ById(all));

    /// <summary>The plants that aren't deleted by their id, to look up the lines of many plants with one of these.</summary>
    internal static Dictionary<Guid, Plant> ById(IEnumerable<Plant> all) =>
        all.Where(p => !p.IsDeleted).ToDictionary(p => p.Id);

    private static List<Plant> Ancestors(Plant plant, Dictionary<Guid, Plant> byId)
    {
        var result = new List<Plant>();
        var seen = new HashSet<Guid> { plant.Id };

        var parentId = plant.ParentPlantId;
        while (parentId is { } id && byId.TryGetValue(id, out var parent) && seen.Add(id))
        {
            result.Add(parent);
            parentId = parent.ParentPlantId;
        }

        return result;
    }

    /// <summary>
    /// When a cutting, pup, division or the like was last taken from the plant, and how many were taken in the
    /// year up to today. Seed sowings are left out, since seeds aren't taken off the plant. Null when nothing counts.
    /// </summary>
    public static LastTaken? LastTaken(Plant plant, IEnumerable<Propagation> propagations, DateOnly today)
    {
        var taken = propagations
            .Where(p => !p.IsDeleted && p.ParentPlantId == plant.Id && p.Type != PropagationType.Seed)
            .ToList();
        if (taken.Count == 0)
            return null;
        var yearAgo = today.AddDays(-365);
        return new LastTaken(
            taken.Max(p => p.StartedOn),
            taken.Where(p => p.StartedOn > yearAgo).Sum(p => p.StartedCount));
    }

    /// <summary>
    /// How many generations a plant is from the oldest ancestor in its line: the number of ancestors,
    /// counting those that died, left or live elsewhere. Null when it has no parent.
    /// </summary>
    public static Generation? GenerationOf(Plant plant, IEnumerable<Plant> all) =>
        GenerationOf(plant, ById(all));

    /// <inheritdoc cref="GenerationOf(Plant, IEnumerable{Plant})"/>
    internal static Generation? GenerationOf(Plant plant, Dictionary<Guid, Plant> byId)
    {
        if (plant.ParentPlantId is null)
            return null;
        var above = Ancestors(plant, byId);
        return above.Count == 0 ? null : new Generation(above.Count, above[^1]);
    }

    /// <summary>A propagation is one generation below its parent plant. Null when the parent is not there.</summary>
    public static Generation? GenerationOf(Propagation propagation, IEnumerable<Plant> all)
    {
        var byId = ById(all);
        if (propagation.ParentPlantId is not { } parentId || !byId.TryGetValue(parentId, out var parent))
            return null;
        var above = Ancestors(parent, byId);
        return new Generation(above.Count + 1, above.Count == 0 ? parent : above[^1]);
    }

    /// <summary>
    /// The family around one plant: up to three generations above it (oldest first), its siblings,
    /// its offspring with how many plants descend from each, and its cuttings still going.
    /// </summary>
    public static FamilyTree Tree(Plant plant, IEnumerable<Plant> all, IEnumerable<Propagation> propagations)
    {
        var list = all.Where(p => !p.IsDeleted).ToList();

        var above = Ancestors(plant, list);
        var shown = above.Take(3).Reverse().ToList();

        var siblings = plant.ParentPlantId is { } parentId && above.Count > 0
            ? list.Where(p => p.ParentPlantId == parentId && p.Id != plant.Id)
                  .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
                  .ToList()
            : [];

        var byParent = list.ToLookup(p => p.ParentPlantId);
        var children = Offspring(plant, list)
            .Where(p => p.Id != plant.Id)
            .Select(child => new FamilyChild(child, Descendants(child, plant, byParent)))
            .ToList();

        var growing = propagations
            .Where(p => !p.IsDeleted && p.IsActive && p.ParentPlantId == plant.Id)
            .OrderBy(p => p.StartedOn)
            .ToList();

        return new FamilyTree(shown, above.Count > 3, siblings, children, growing);
    }

    // Plants descended from the child in any generation, each counted once. The focus plant is left out so a cycle can't count it.
    private static int Descendants(Plant child, Plant focus, ILookup<Guid?, Plant> byParent)
    {
        var seen = new HashSet<Guid> { focus.Id, child.Id };
        var count = 0;
        var queue = new Queue<Guid>([child.Id]);
        while (queue.TryDequeue(out var id))
        {
            foreach (var next in byParent[id])
            {
                if (seen.Add(next.Id))
                {
                    count++;
                    queue.Enqueue(next.Id);
                }
            }
        }

        return count;
    }

    /// <summary>
    /// Plants that can be chosen as parent: everything except the plant itself and its
    /// descendants, which would create a loop.
    /// </summary>
    public static IReadOnlyList<Plant> PossibleParents(Plant plant, IEnumerable<Plant> all)
    {
        var list = all.Where(p => !p.IsDeleted).ToList();
        var excluded = new HashSet<Guid> { plant.Id };
        var byParent = list.ToLookup(p => p.ParentPlantId);

        // Walk down the family tree, collecting every descendant
        var queue = new Queue<Guid>([plant.Id]);
        while (queue.TryDequeue(out var id))
        {
            foreach (var child in byParent[id])
            {
                if (excluded.Add(child.Id))
                    queue.Enqueue(child.Id);
            }
        }

        // Plants that live with someone else are valid parents too, listed after your own
        return list.Where(p => !excluded.Contains(p.Id))
                   .OrderBy(p => p.LivesElsewhere)
                   .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
                   .ToList();
    }

    /// <summary>
    /// A plant's name in a parent picker. One that lives with someone else says whose it is
    /// ("Pothos · lives with Grandma"), or "not yours" when that isn't said.
    /// </summary>
    public static string ParentLabel(Plant plant) =>
        !plant.LivesElsewhere ? plant.DisplayName
        : plant.LivesWithName is { } owner ? F(Strings.Plants.ParentLivesWith, plant.DisplayName, owner)
        : F(Strings.Plants.ParentNotYours, plant.DisplayName);

    /// <summary>
    /// What a plant has given: units taken per propagation type, how many of them rooted, the
    /// direct offspring given away or sold, and the plants descended from those offspring.
    /// </summary>
    /// <param name="entries">Timeline entries that may include the propagations' histories, for what sold cuttings brought in. Left out, only the plants sold count.</param>
    public static PlantGiven Given(Plant plant, IEnumerable<Plant> all, IEnumerable<Propagation> propagations, IEnumerable<TimelineEntry>? entries = null)
    {
        var list = all.Where(p => !p.IsDeleted).ToList();
        var taken = propagations.Where(p => !p.IsDeleted && p.ParentPlantId == plant.Id).ToList();

        var byParent = list.ToLookup(p => p.ParentPlantId);
        var offspring = byParent[plant.Id].Where(p => p.Id != plant.Id).ToList();
        var seen = new HashSet<Guid> { plant.Id };
        foreach (var child in offspring)
            seen.Add(child.Id);

        // Everything below the offspring, counting each plant once
        var further = 0;
        var queue = new Queue<Guid>(offspring.Select(p => p.Id));
        while (queue.TryDequeue(out var id))
        {
            foreach (var child in byParent[id])
            {
                if (seen.Add(child.Id))
                {
                    further++;
                    queue.Enqueue(child.Id);
                }
            }
        }

        var takenIds = taken.Select(p => p.Id).ToHashSet();
        var broughtIn = offspring.Where(p => p.Status == PlantStatus.Sold).Sum(p => p.SoldPrice ?? 0)
            + (entries ?? []).Where(e => !e.IsDeleted && e.Event == TimelineEvent.GaveAway
                                         && e.SubjectType == SubjectType.Propagation && takenIds.Contains(e.SubjectId))
                             .Sum(e => e.Price ?? 0);

        return new PlantGiven(
            taken.GroupBy(p => p.Type)
                 .Select(g => new KeyValuePair<PropagationType, int>(g.Key, g.Sum(p => p.StartedCount)))
                 .OrderByDescending(g => g.Value).ThenBy(g => g.Key)
                 .ToList(),
            taken.Sum(PropagationResults.Succeeded),
            offspring.Count(p => p.Status == PlantStatus.GivenAway),
            offspring.Count(p => p.Status == PlantStatus.Sold),
            further,
            plant.PricePaid > 0 ? plant.PricePaid : null,
            broughtIn > 0 ? broughtIn : null);
    }
}

/// <param name="On">The newest day something was taken from the plant.</param>
/// <param name="InLastYear">Units taken in the 365 days up to today, 0 when the last was longer ago.</param>
public sealed record LastTaken(DateOnly On, int InLastYear);

/// <param name="Number">1 for a direct child of the oldest ancestor, 2 for its grandchild and so on.</param>
/// <param name="Oldest">The oldest ancestor you have.</param>
public sealed record Generation(int Number, Plant Oldest);

/// <param name="TakenByType">Units taken from the plant per propagation type, the most first.</param>
/// <param name="Rooted">Units that rooted, by the same rule as the propagation results.</param>
/// <param name="GivenAway">Direct offspring that were given away.</param>
/// <param name="Sold">Direct offspring that were sold.</param>
/// <param name="FromThoseInTurn">Plants descended from the offspring, not the offspring themselves.</param>
/// <param name="Cost">What the plant itself cost, or null. Only for the plant's own page, never the printed story.</param>
/// <param name="BroughtIn">What the offspring that were sold and the sold cuttings brought in, or null when none had a price.</param>
public sealed record PlantGiven(
    IReadOnlyList<KeyValuePair<PropagationType, int>> TakenByType,
    int Rooted,
    int GivenAway,
    int Sold,
    int FromThoseInTurn,
    decimal? Cost = null,
    decimal? BroughtIn = null)
{
    public int Taken => TakenByType.Sum(t => t.Value);

    /// <summary>True when there is a price on either side.</summary>
    public bool HasMoney => Cost is not null || BroughtIn is not null;

    /// <summary>Nothing to say about what it has given. Money is not counted, so the printed story stays without it; see <see cref="HasMoney"/>.</summary>
    public bool IsEmpty => TakenByType.Count == 0 && GivenAway == 0 && Sold == 0 && FromThoseInTurn == 0;
}

/// <param name="Ancestors">Up to three, oldest first, ending with the parent.</param>
/// <param name="MoreAbove">There are ancestors beyond the three shown.</param>
public sealed record FamilyTree(
    IReadOnlyList<Plant> Ancestors,
    bool MoreAbove,
    IReadOnlyList<Plant> Siblings,
    IReadOnlyList<FamilyChild> Children,
    IReadOnlyList<Propagation> Growing)
{
    public bool IsEmpty => Ancestors.Count == 0 && Siblings.Count == 0 && Children.Count == 0 && Growing.Count == 0;
}

/// <param name="Below">Plants descended from this one, in every generation.</param>
public sealed record FamilyChild(Plant Plant, int Below);
