using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tidy;

/// <summary>
/// Works out what the Tidy up page lists and does the one-at-a-time fixes on it. Nothing here
/// changes a record unless the person chose that one on the page.
/// </summary>
public sealed class TidyService(
    IPlantRepository plants,
    IPropagationRepository propagations,
    IPhotoRepository photos,
    IPlaceRepository places,
    IProductRepository products,
    ICareLogRepository careLogs,
    IPropagationCareLogRepository propagationCareLogs,
    IFeedRepository feeds,
    ISupplyRepository supplies,
    ISoilMixRepository mixes,
    IPutOffRepository putOffs,
    ISoilBatchRepository soilBatches,
    IFeedMixingRepository feedMixings,
    ISavedViewRepository savedViews,
    ICareIntervalRepository careIntervals)
{
    public async Task<TidyReport> GetAsync() => TidyChecks.Build(await ReadAsync());

    private async Task<TidyInput> ReadAsync()
    {
        var plantsTask = plants.GetAllAsync();
        var propagationsTask = propagations.GetAllAsync();
        var plantPhotosTask = photos.GetOfKindAsync(SubjectType.Plant);
        var placesTask = places.GetPlacesAsync();
        var productsTask = products.GetAllAsync();
        var careLogsTask = careLogs.GetAllAsync();
        var propagationCareLogsTask = propagationCareLogs.GetAllAsync();
        var feedsTask = feeds.GetAllAsync();
        var suppliesTask = supplies.GetAllAsync();
        var mixesTask = mixes.GetAllAsync();
        var putOffsTask = putOffs.GetAllAsync();
        var soilBatchesTask = soilBatches.GetAllAsync();
        var feedMixingsTask = feedMixings.GetAllAsync();
        var savedViewsTask = savedViews.GetAllAsync();
        var careIntervalsTask = careIntervals.GetAllAsync();
        await Task.WhenAll(plantsTask, propagationsTask, plantPhotosTask, placesTask, productsTask, careLogsTask,
            propagationCareLogsTask, feedsTask, suppliesTask, mixesTask, putOffsTask, soilBatchesTask, feedMixingsTask,
            savedViewsTask, careIntervalsTask);
        return new TidyInput(plantsTask.Result, propagationsTask.Result, plantPhotosTask.Result, placesTask.Result,
            productsTask.Result, careLogsTask.Result, propagationCareLogsTask.Result, feedsTask.Result, suppliesTask.Result,
            mixesTask.Result, putOffsTask.Result, soilBatchesTask.Result, feedMixingsTask.Result, savedViewsTask.Result,
            careIntervalsTask.Result);
    }

    // For the checks before a removal, which fill in only the stores they read
    private static TidyInput Empty() => new([], [], [], Places.None, [], [], [], [], [], [], [], [], [], [], []);

    /// <summary>
    /// Says the two plants are not the same one, for good. It is a put-off with a fixed id, so two
    /// devices saying it make one record.
    /// </summary>
    public async Task NotTheSameAsync(Guid first, Guid second)
    {
        var key = TidyChecks.SameKey(first, second);
        var id = PutOff.IdFor(key);
        var putOff = await putOffs.GetAsync(id) ?? new PutOff { Id = id, Key = key };
        putOff.Until = DateOnly.MaxValue;
        await putOffs.SaveAsync(putOff);
    }

    /// <summary>
    /// Takes an unused tag off the plants that are no longer in the collection, which are the only
    /// ones that still carry it. Does nothing when a plant in the collection, a saved view or a care
    /// interval uses the tag after all. Returns whether it was removed.
    /// </summary>
    public async Task<bool> RemoveTagAsync(string tag)
    {
        var plantsTask = plants.GetAllAsync();
        var savedViewsTask = savedViews.GetAllAsync();
        var careIntervalsTask = careIntervals.GetAllAsync();
        await Task.WhenAll(plantsTask, savedViewsTask, careIntervalsTask);
        var all = plantsTask.Result;
        var named = TidyChecks.TagsNamed(Empty() with { SavedViews = savedViewsTask.Result, CareIntervals = careIntervalsTask.Result });
        if (named is null || PlantTags.Clean(tag) is not { } clean || named.Contains(clean)
            || all.Any(p => !p.IsDeleted && p.InCollection && PlantTags.Has(p, tag)))
            return false;

        foreach (var plant in all.Where(p => !p.IsDeleted && PlantTags.Has(p, tag)))
        {
            plant.Tags = PlantTags.Remove(plant.Tags, tag);
            await plants.SaveAsync(plant);
        }
        return true;
    }

    /// <summary>Deletes a product nothing points at. Read again first, so one used since the page loaded stays.</summary>
    public async Task<bool> RemoveProductAsync(Guid id)
    {
        // Only the stores the "in use" check reads are loaded, not all eleven
        var productsTask = products.GetAllAsync();
        var careLogsTask = careLogs.GetAllAsync();
        var propagationCareLogsTask = propagationCareLogs.GetAllAsync();
        var feedsTask = feeds.GetAllAsync();
        var suppliesTask = supplies.GetAllAsync();
        var feedMixingsTask = feedMixings.GetAllAsync();
        await Task.WhenAll(productsTask, careLogsTask, propagationCareLogsTask, feedsTask, suppliesTask, feedMixingsTask);
        var input = Empty() with
        {
            Products = productsTask.Result,
            CareLogs = careLogsTask.Result,
            PropagationCareLogs = propagationCareLogsTask.Result,
            Feeds = feedsTask.Result,
            Supplies = suppliesTask.Result,
            FeedMixings = feedMixingsTask.Result
        };
        if (TidyChecks.ProductsInUse(input).Contains(id) || input.Products.All(p => p.Id != id))
            return false;
        await products.DeleteAsync(id);
        return true;
    }

    /// <summary>Deletes a soil mix no plant, propagation or batch uses. Read again first, like a product.</summary>
    public async Task<bool> RemoveMixAsync(Guid id)
    {
        // Only the stores the "unused mix" check reads are loaded, not all eleven
        var plantsTask = plants.GetAllAsync();
        var propagationsTask = propagations.GetAllAsync();
        var mixesTask = mixes.GetAllAsync();
        var soilBatchesTask = soilBatches.GetAllAsync();
        await Task.WhenAll(plantsTask, propagationsTask, mixesTask, soilBatchesTask);
        var input = Empty() with
        {
            Plants = plantsTask.Result,
            Propagations = propagationsTask.Result,
            Mixes = mixesTask.Result,
            SoilBatches = soilBatchesTask.Result
        };
        if (!TidyChecks.UnusedMixes(input).Any(m => m.Id == id))
            return false;
        await mixes.DeleteAsync(id);
        return true;
    }
}
