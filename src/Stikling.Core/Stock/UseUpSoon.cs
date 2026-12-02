using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Pests;

namespace Stikling.Core.Stock;

public enum UseUpKind
{
    Supply,
    Feed,
    Recipe
}

/// <summary>One thing to use up soon or throw away: a supply, a feed or a treatment recipe.</summary>
/// <param name="Id">The supply, feed or recipe.</param>
/// <param name="Day">The use-by day of an opened supply, or the day to throw a can or bottle away.</param>
public sealed record UseUpLine(UseUpKind Kind, Guid Id, string Name, DateOnly Day, bool IsPast);

/// <summary>
/// What has to be used up soon: opened supplies near their use-by day and cans or bottles near the day
/// to throw them away. Pure, so it is tested without repositories.
/// </summary>
public static class UseUpSoon
{
    /// <summary>How many days ahead a line is shown.</summary>
    public const int SoonDays = 14;

    public static IReadOnlyList<UseUpLine> Build(
        IEnumerable<SupplyStatus> supplies,
        IEnumerable<Feed> feeds,
        IEnumerable<TreatmentRecipe> recipes,
        IEnumerable<FeedMixing> mixings,
        DateOnly today)
    {
        var lines = new List<UseUpLine>();
        var last = mixings.ToList();
        var cans = FeedMixingService.LastMixed(last);
        var bottles = FeedMixingService.LastBottle(last);

        foreach (var status in supplies)
        {
            if (status.Supply.IsDeleted || status.Level == SupplyLevel.Out || status.Supply.UseBy is not { } day)
                continue;
            Add(lines, UseUpKind.Supply, status.Supply.Id, status.Name, day, today);
        }

        foreach (var feed in feeds)
        {
            if (!feed.IsDeleted && cans.TryGetValue(feed.Id, out var madeOn) && feed.KeepsMonths.UseByFrom(madeOn) is { } day)
                Add(lines, UseUpKind.Feed, feed.Id, feed.Name?.Trim() ?? "", day, today);
        }

        foreach (var recipe in recipes)
        {
            if (!recipe.IsDeleted && bottles.TryGetValue(recipe.Id, out var madeOn) && recipe.KeepsMonths.UseByFrom(madeOn) is { } day)
                Add(lines, UseUpKind.Recipe, recipe.Id, recipe.Name?.Trim() ?? "", day, today);
        }

        return [.. lines.OrderBy(l => l.IsPast ? 0 : 1).ThenBy(l => l.Day).ThenBy(l => l.Name, StringComparer.CurrentCultureIgnoreCase).ThenBy(l => l.Id)];
    }

    private static void Add(List<UseUpLine> lines, UseUpKind kind, Guid id, string name, DateOnly day, DateOnly today)
    {
        if (day <= today.AddDays(SoonDays))
            lines.Add(new UseUpLine(kind, id, name, day, day < today));
    }
}

/// <summary>Loads the records and works out the use-up-soon lines for today.</summary>
public sealed class UseUpSoonService(
    StockService stock,
    IFeedRepository feeds,
    ITreatmentRecipeRepository recipes,
    IFeedMixingRepository mixings,
    TimeProvider time)
{
    public async Task<IReadOnlyList<UseUpLine>> GetAsync() => UseUpSoon.Build(
        (await stock.GetAsync()).Supplies,
        await feeds.GetAllAsync(),
        await recipes.GetAllAsync(),
        await mixings.GetAllAsync(),
        time.Today());
}
