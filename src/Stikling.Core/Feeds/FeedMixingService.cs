using Stikling.Core.Models;
using Stikling.Core.Products;
using Stikling.Core.Stock;

namespace Stikling.Core.Feeds;

/// <summary>
/// "Mixed a can": a can of a feed was made up with some water. Each is a record of its own with the doses
/// as they were, and it is what the products come off the stock for. Logging a feed on a plant changes
/// nothing on stock, so watering ten plants from one can counts once.
/// </summary>
public sealed class FeedMixingService(
    IFeedMixingRepository mixings,
    IProductRepository products,
    ISupplyRepository supplies,
    StockService stock)
{
    /// <summary>The day each feed was last mixed, for the feeds that have been.</summary>
    public static IReadOnlyDictionary<Guid, DateOnly> LastMixed(IEnumerable<FeedMixing> all) => all
        .Where(m => !m.IsDeleted && m.RecipeId is null)
        .GroupBy(m => m.FeedId)
        .ToDictionary(g => g.Key, g => g.Max(m => m.MixedOn));

    /// <summary>The day each treatment recipe was last mixed as a bottle, for the recipes that have been.</summary>
    public static IReadOnlyDictionary<Guid, DateOnly> LastBottle(IEnumerable<FeedMixing> all) => all
        .Where(m => !m.IsDeleted && m.RecipeId is not null)
        .GroupBy(m => m.RecipeId!.Value)
        .ToDictionary(g => g.Key, g => g.Max(m => m.MixedOn));

    public async Task<IReadOnlyDictionary<Guid, DateOnly>> GetLastMixedAsync() => LastMixed(await mixings.GetAllAsync());

    /// <summary>The cans mixed of one feed, newest first.</summary>
    public async Task<IReadOnlyList<FeedMixing>> GetForFeedAsync(Guid feedId) =>
        [.. (await mixings.GetAllAsync()).Where(m => m.FeedId == feedId && m.RecipeId is null && !m.IsDeleted).OrderByDescending(m => m.MixedOn).ThenByDescending(m => m.CreatedAt).ThenBy(m => m.Id)];

    /// <summary>The bottles mixed of one treatment recipe, newest first.</summary>
    public async Task<IReadOnlyList<FeedMixing>> GetForRecipeAsync(Guid recipeId) =>
        [.. (await mixings.GetAllAsync()).Where(m => m.RecipeId == recipeId && !m.IsDeleted).OrderByDescending(m => m.MixedOn).ThenByDescending(m => m.CreatedAt).ThenBy(m => m.Id)];

    public async Task<IReadOnlyDictionary<Guid, DateOnly>> GetLastBottleAsync() => LastBottle(await mixings.GetAllAsync());

    /// <summary>
    /// Saves a bottle of a treatment recipe. It is a record like a can, with no feed and no doses, and it
    /// takes nothing off the stock, since the ingredients of a recipe are typed and not supplies.
    /// </summary>
    public async Task<FeedMixing> MixBottleAsync(TreatmentRecipe recipe, decimal litres, DateOnly day)
    {
        var mixing = new FeedMixing
        {
            FeedId = Guid.Empty,
            RecipeId = recipe.Id,
            FeedName = recipe.Name?.Trim(),
            MixedOn = day,
            Litres = litres
        };
        await mixings.SaveAsync(mixing);
        return mixing;
    }

    /// <summary>Saves a can with the feed's doses as they are today.</summary>
    public async Task<FeedMixing> MixAsync(Feed feed, decimal litres, DateOnly day)
    {
        var mixing = new FeedMixing
        {
            FeedId = feed.Id,
            FeedName = feed.Name?.Trim(),
            MixedOn = day,
            Litres = litres,
            Doses = feed.Doses(await products.GetAllAsync())
        };
        await mixings.SaveAsync(mixing);
        return mixing;
    }

    /// <summary>The lines for the check sheet: each product that has a supply, its dose times the water.</summary>
    public async Task<IReadOnlyList<TakeoffLine>> TakeoffAsync(FeedMixing mixing) =>
        Takeoff.ForCan(mixing.Doses, mixing.Litres, await supplies.GetAllAsync());

    /// <summary>Deletes a can and what it took off the stock, so the levels go back up.</summary>
    public async Task DeleteAsync(Guid mixingId)
    {
        await stock.ReturnAsync(mixingId);
        await mixings.DeleteAsync(mixingId);
    }
}
