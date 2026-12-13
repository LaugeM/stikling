using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;

namespace Stikling.Core.Today;

/// <summary>Reads everything the to-do sections on Today are worked out from, once.</summary>
public sealed class TodayService(
    IPlantRepository plants,
    IPropagationRepository propagations,
    ITimelineRepository entries,
    IPhotoRepository photos,
    IPestCaseRepository pestCases,
    IPestTreatmentRepository pestTreatments,
    ICareLogRepository careLogs,
    IPropagationCareLogRepository propagationCareLogs,
    IPotRepository pots,
    ICareIntervalRepository careIntervals,
    IFeedRepository feeds,
    SettingsService settings,
    PutOffService putOffs,
    GrowLightService lights,
    AwayService away,
    OwnCareKindService ownKinds,
    ProblemService problems,
    RoomService rooms,
    OrderService orders,
    IStocktakeRepository stocktakeEntries,
    TimeProvider time)
{
    /// <param name="days">How many days from today the list on the day back is read for.</param>
    public async Task<TodayData> LoadAsync(int days = 1)
    {
        var today = time.Today();

        // Every store is read once, all at the same time
        var stretchesTask = away.GetAllAsync();
        var plantsTask = plants.GetAllAsync();
        var propagationsTask = propagations.GetAllAsync();
        var settingsTask = settings.GetAsync();
        var putOffsTask = putOffs.GetAsync(today);
        var latestTask = entries.GetLatestPerSubjectAsync();
        var propagationCareTask = propagationCareLogs.GetAllAsync();
        var problemsTask = problems.AllAsync();
        var problemUpdatesTask = problems.AllUpdatesAsync();
        var placesTask = rooms.GetPlacesAsync();
        var careIntervalsTask = careIntervals.GetAllAsync();
        var careLogsTask = careLogs.GetAllAsync();
        var ownKindsTask = ownKinds.GetAllAsync();
        var feedsTask = feeds.GetAllAsync();
        var newestPhotosTask = photos.GetNewestPerSubjectAsync();
        var lastActivityTask = entries.GetLastActivityBeforeAsync(time.MomentAt(today.ToDateTime(TimeOnly.MinValue)));
        var comingBackTask = entries.GetComingBackAsync();
        var plantChangesTask = entries.GetPlantChangesAsync();
        var lightsTask = lights.GetAllAsync();
        var potsTask = pots.GetAllAsync();
        var pestCasesTask = pestCases.GetAllAsync();
        var pestTreatmentsTask = pestTreatments.GetAllAsync();
        var stocktakeEntriesTask = stocktakeEntries.GetAllAsync();
        await Task.WhenAll(stretchesTask, plantsTask, propagationsTask, settingsTask, putOffsTask, latestTask,
            propagationCareTask, problemsTask, problemUpdatesTask, placesTask, careIntervalsTask, careLogsTask, ownKindsTask,
            feedsTask, newestPhotosTask, lastActivityTask, comingBackTask, plantChangesTask, lightsTask, potsTask,
            pestCasesTask, pestTreatmentsTask, stocktakeEntriesTask);

        var stretches = stretchesTask.Result;
        var propagationCare = propagationCareTask.Result;

        // The list on the day back reads the timeline from the day back, so each distinct day back is read once
        var backDayTasks = new Dictionary<DateOnly, Task<IReadOnlyList<TimelineEntry>>>();
        for (var i = 0; i < Math.Max(days, 1); i++)
            if (AwayTime.BackDay(stretches, today.AddDays(i)) is { } backDay && !backDayTasks.ContainsKey(backDay))
                backDayTasks[backDay] = BackTimeline.LoadAsync(entries, backDay, time);
        await Task.WhenAll(backDayTasks.Values);
        var backTimelines = backDayTasks.ToDictionary(kv => kv.Key, kv => kv.Value.Result);

        return new TodayData
        {
            Plants = plantsTask.Result,
            Propagations = propagationsTask.Result,
            Settings = settingsTask.Result,
            PutOffs = putOffsTask.Result,
            Latest = latestTask.Result,
            // Logging care on a propagation is looking at it too
            PropagationCareDays = PropagationCareService.NewestDays(propagationCare),
            PropagationCareLogs = propagationCare,
            Problems = problemsTask.Result,
            ProblemUpdates = problemUpdatesTask.Result,
            Places = placesTask.Result,
            CareIntervals = careIntervalsTask.Result,
            CareLogs = careLogsTask.Result,
            OwnCareKinds = ownKindsTask.Result,
            Feeds = feedsTask.Result,
            NewestPhotos = newestPhotosTask.Result,
            Stretches = stretches,
            LastActivity = lastActivityTask.Result,
            ComingBack = comingBackTask.Result,
            PlantChanges = plantChangesTask.Result,
            Lights = lightsTask.Result,
            PotsById = potsTask.Result.ToDictionary(p => p.Id),
            PestCases = pestCasesTask.Result,
            PestTreatments = pestTreatmentsTask.Result,
            Orders = await orders.GetAllAsync(plantsTask.Result),
            StocktakeEntries = stocktakeEntriesTask.Result,
            BackTimelines = backTimelines
        };
    }
}
