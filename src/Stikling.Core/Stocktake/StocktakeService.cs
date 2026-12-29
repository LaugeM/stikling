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
    public DateOnly Today => time.Today();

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

    /// <summary>Checks an old room card before recording its answer. The page reloads when the card no longer matches.</summary>
    public async Task<bool> AnswerAsync(StocktakePlantRow row, StocktakeAnswer? answer)
    {
        var entries = await stocktakeEntries.GetAllAsync();
        if (await plants.GetAsync(row.Plant.Id) is not { IsDeleted: false, InCollection: true } plant
            || !await MatchesAsync(plant, row.Card, entries))
            return false;
        if (answer is { } mark)
            await RecordAsync(plant.Id, mark, entries);
        else
            await ClearTodayAsync(plant.Id, entries);
        return true;
    }

    /// <summary>Read through the normal guarded departure save, including its retry after a competing plant write.</summary>
    public async Task<Plant?> ReadForDepartureAsync(Guid id, StocktakeCard card)
    {
        var plant = await plants.GetWithDeletedAsync(id);
        // Keep the ordinary, explicit questions about a plant that was deleted or already left another way.
        if (plant is { IsDeleted: false, IsGone: false, InCollection: false })
            throw new StocktakeChangedException();
        if (plant is not { IsDeleted: false, InCollection: true })
            return plant;
        if (!await MatchesAsync(plant, card, await stocktakeEntries.GetAllAsync()))
            throw new StocktakeChangedException();
        return plant;
    }

    /// <summary>The plant's place and answer as they are now, or null when it isn't stored.</summary>
    public async Task<StocktakeCard?> CardAsync(Guid id) =>
        await plants.GetAsync(id) is not { } plant ? null
        : await CardOfAsync(plant, await stocktakeEntries.GetAllAsync());

    private async Task<StocktakeCard> CardOfAsync(Plant plant, IReadOnlyList<StocktakeEntry> entries) =>
        StocktakeCard.For(plant, await rooms.GetPlacesAsync(),
            StocktakeRules.LatestAnswers(entries.Where(e => e.PlantId == plant.Id), Today).GetValueOrDefault(plant.Id));

    private async Task<bool> MatchesAsync(Plant plant, StocktakeCard card, IReadOnlyList<StocktakeEntry> entries)
    {
        // An answer that got too old to count since the page was opened hasn't changed
        if (card.Day < Today.AddDays(-StocktakeRules.RecentDays))
            card = card with { AnswerId = null, Day = null, Answer = null };
        return await CardOfAsync(plant, entries) == card;
    }

    /// <summary>
    /// Marks a plant for today. When it was already marked today, the answer is changed; otherwise
    /// a new record is added, so different days are separate records and sync adds them cleanly.
    /// </summary>
    public async Task RecordAsync(Guid plantId, StocktakeAnswer answer) =>
        await RecordAsync(plantId, answer, await stocktakeEntries.GetAllAsync());

    private async Task RecordAsync(Guid plantId, StocktakeAnswer answer, IReadOnlyList<StocktakeEntry> all)
    {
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
    public async Task ClearTodayAsync(Guid plantId) => await ClearTodayAsync(plantId, await stocktakeEntries.GetAllAsync());

    private async Task ClearTodayAsync(Guid plantId, IReadOnlyList<StocktakeEntry> all)
    {
        foreach (var entry in all.Where(e => !e.IsDeleted && e.PlantId == plantId && e.On == Today))
            await stocktakeEntries.DeleteAsync(entry.Id);
    }

    /// <summary>The last day the plant was seen in a stocktake, or null when it never was.</summary>
    public async Task<DateOnly?> GetLastSeenAsync(Guid plantId) =>
        StocktakeRules.LastSeen(await stocktakeEntries.GetAllAsync(), plantId);
}

/// <summary>The reason for a stocktake action or the place it referred to has changed.</summary>
public sealed class StocktakeChangedException : Exception;
