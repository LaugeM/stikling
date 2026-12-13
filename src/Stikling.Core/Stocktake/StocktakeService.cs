using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Stocktake;

/// <summary>Everything the stocktake page shows at once: the rooms to walk, the results and today.</summary>
public sealed record StocktakeOverview(IReadOnlyList<StocktakeRoom> Rooms, StocktakeSummary Summary, DateOnly Today);

/// <summary>
/// The stocktake: going room by room and marking each plant Here, Can't find it or Label lost.
/// An answer only confirms the plant exists, so it's its own record and nothing else is written:
/// no history line, no care log, no change to the plant.
/// </summary>
public sealed class StocktakeService(
    IStocktakeRepository stocktakeEntries,
    IPlantRepository plants,
    IPhotoRepository photos,
    RoomService rooms,
    TimeProvider time)
{
    private DateOnly Today => time.Today();

    /// <summary>The rooms to walk with their plants, and the results, all loaded at once.</summary>
    public async Task<StocktakeOverview> LoadAsync()
    {
        var plantsTask = plants.GetAllAsync();
        var placesTask = rooms.GetPlacesAsync();
        var plantPhotosTask = photos.GetOfKindAsync(SubjectType.Plant);
        var entriesTask = stocktakeEntries.GetAllAsync();
        await Task.WhenAll(plantsTask, placesTask, plantPhotosTask, entriesTask);

        var allPlants = plantsTask.Result;
        var places = placesTask.Result;
        var currentAnswers = StocktakeRules.LatestAnswers(entriesTask.Result, Today);
        return new StocktakeOverview(
            StocktakeRules.BuildRooms(allPlants, places, currentAnswers),
            StocktakeRules.BuildSummary(allPlants, places, plantPhotosTask.Result, currentAnswers),
            Today);
    }

    /// <summary>
    /// Marks a plant for today. When it was already marked today, the answer is changed; otherwise
    /// a new record is added, so different days are separate records and sync adds them cleanly.
    /// </summary>
    public async Task RecordAsync(Guid plantId, StocktakeAnswer answer)
    {
        var all = await stocktakeEntries.GetAllAsync();
        var existing = all
            .Where(e => !e.IsDeleted && e.PlantId == plantId && e.On == Today)
            .OrderByDescending(e => e.UpdatedAt)
            .ThenByDescending(e => e.Id)
            .FirstOrDefault();
        if (existing is not null)
        {
            existing.Answer = answer;
            await stocktakeEntries.SaveAsync(existing);
        }
        else
        {
            await stocktakeEntries.SaveAsync(new StocktakeEntry { PlantId = plantId, On = Today, Answer = answer });
        }
    }

    /// <summary>Takes today's mark off a plant, so a mis-tap is easy to undo.</summary>
    public async Task ClearTodayAsync(Guid plantId)
    {
        var all = await stocktakeEntries.GetAllAsync();
        foreach (var entry in all.Where(e => !e.IsDeleted && e.PlantId == plantId && e.On == Today))
            await stocktakeEntries.DeleteAsync(entry.Id);
    }

    /// <summary>The last day the plant was seen in a stocktake, or null when it never was.</summary>
    public async Task<DateOnly?> GetLastSeenAsync(Guid plantId) =>
        StocktakeRules.LastSeen(await stocktakeEntries.GetAllAsync(), plantId);
}
