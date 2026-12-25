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
        var entriesTask = entries.GetAllAsync();
        var propagationCareTask = propagationCareLogs.GetAllAsync();
        var problemsTask = problems.AllAsync();
        var problemUpdatesTask = problems.AllUpdatesAsync();
        var placesTask = rooms.GetPlacesAsync();
        var careIntervalsTask = careIntervals.GetAllAsync();
        var careLogsTask = careLogs.GetAllAsync();
        var ownKindsTask = ownKinds.GetAllAsync();
        var feedsTask = feeds.GetAllAsync();
        var newestPhotosTask = photos.GetNewestPerSubjectAsync();
        var lightsTask = lights.GetAllAsync();
        var potsTask = pots.GetAllAsync();
        var pestCasesTask = pestCases.GetAllAsync();
        var pestTreatmentsTask = pestTreatments.GetAllAsync();
        var stocktakeEntriesTask = stocktakeEntries.GetAllAsync();
        await Task.WhenAll(stretchesTask, plantsTask, propagationsTask, settingsTask, putOffsTask, entriesTask,
            propagationCareTask, problemsTask, problemUpdatesTask, placesTask, careIntervalsTask, careLogsTask, ownKindsTask,
            feedsTask, newestPhotosTask, lightsTask, potsTask, pestCasesTask, pestTreatmentsTask, stocktakeEntriesTask);

        var stretches = stretchesTask.Result;
        var propagationCare = propagationCareTask.Result;
        var allEntries = entriesTask.Result;
        var latest = TimelineViews.LatestPerSubject(allEntries);
        var lastActivity = TimelineActivity.LastBefore(allEntries, time.MomentAt(today.ToDateTime(TimeOnly.MinValue)));
        var comingBack = allEntries.Where(NotesComingBack.IsWaiting).ToList();
        var plantChanges = TimelineViews.PlantChanges(allEntries);

        // The list on the day back works out its view from the same timeline snapshot
        var backTimelines = new Dictionary<DateOnly, IReadOnlyList<TimelineEntry>>();
        for (var i = 0; i < Math.Max(days, 1); i++)
            if (AwayTime.BackDay(stretches, today.AddDays(i)) is { } backDay && !backTimelines.ContainsKey(backDay))
                backTimelines[backDay] = BackTimeline.From(allEntries, backDay, time, latest, plantChanges);

        return new TodayData
        {
            Plants = plantsTask.Result,
            Propagations = propagationsTask.Result,
            Settings = settingsTask.Result,
            PutOffs = putOffsTask.Result,
            Latest = latest,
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
            LastActivity = lastActivity,
            ComingBack = comingBack,
            PlantChanges = plantChanges,
            Entries = allEntries,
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
