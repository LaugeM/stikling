using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;

namespace Stikling.Core.Today;

/// <summary>
/// Day-invariant state precomputed once for a multi-day feed (<see cref="Calendar.CalendarFeed"/>
/// and <see cref="TodayNotice"/>), so working out 30 days doesn't rescan care logs, plant changes,
/// frost history, pest cases or care intervals on every day.
/// </summary>
internal sealed class TodayFeedContext
{
    private readonly TodayData data;
    private readonly TimeProvider time;
    private readonly Dictionary<Guid, DormantPeriods> dormantCache = [];
    private readonly Dictionary<(int Year, int Month), IReadOnlyList<PhotoDue>> photoCache = [];
    private readonly Dictionary<DateOnly, IReadOnlyList<Plant>> putOutCache = [];
    private readonly IReadOnlyList<StocktakeEntry> liveStocktakeEntries;
    private readonly IReadOnlyList<(Propagation Propagation, DateOnly? LastChanged, int Every)> waterChangeCandidates;

    private IReadOnlyList<Plant>? winterLightCandidates;
    private IReadOnlyList<Plant>? bringInCandidates;
    private IReadOnlyList<Plant>? insideForFrost;
    private IReadOnlyList<Guid>? frostPlaceIds;
    private SpotHistory.Settled? settledFrostHistory;
    private bool frostSettled;
    private HashSet<Guid>? litPlaceIds;

    public TodayFeedContext(TodayData data, TimeProvider time, DateOnly feedStart)
    {
        this.data = data;
        this.time = time;

        var settings = data.Settings;
        var index = data.Index;
        var cleanWeeks = settings.CleanWeeks ?? PestService.DefaultCleanWeeks;
        Pot? PotOf(Guid id) => data.PotsById.GetValueOrDefault(id);

        ActivePlants = data.Plants.Where(p => !p.IsDeleted && p.InCollection).ToList();
        ActivePropagations = data.Propagations.Where(p => !p.IsDeleted && p.IsActive).ToList();

        FlaggedCandidates = ActivePlants
            .Where(p => p.Attention is not null)
            .Select(p => new AttentionItem(p, p.DisplayName, p.Attention!, AttentionLater.FromOf(p.Attention, p.AttentionLater)))
            .Concat(ActivePropagations
                .Where(p => p.Attention is not null)
                .Select(p => new AttentionItem(p, p.ListName, p.Attention!, AttentionLater.FromOf(p.Attention, p.AttentionLater))))
            .OrderBy(i => i.StartsOn is { } start && start > i.Attention.Since ? start : i.Attention.Since)
            .ThenBy(i => i.Name, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

        LookAgainCandidates = ProblemService.PrepareLookAgain(data.Problems, data.ProblemUpdates, ActivePlants);

        QuarantineCandidates = ActivePlants
            .Where(p => p.QuarantineEnds is not null)
            .OrderBy(p => p.QuarantineEnds)
            .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

        TransitionCandidates = ActivePlants
            .Where(p => p.InTransition)
            .OrderBy(p => p.TransitionLastNews)
            .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

        RestCandidates = ActivePlants
            .Where(p => !p.IsDormant && p.GrowingSeason is GrowingSeason.Summer or GrowingSeason.Winter)
            .ToList();

        CareItems = data.CareIntervals.Count == 0
            ? []
            : CareIntervals.Plan(data.CareIntervals, ActivePlants, data.Places, data.CareLogs,
                data.OwnCareKinds, data.Feeds, time, settings.RoundDays, data.PutOffs, index.CareLogsByPlant);

        CareItemsByName = CareItems.Count <= 1
            ? CareItems
            : CareItems.OrderBy(i => i.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase).ToList();

        Watering = settings.WateringReminder
            ? WateringRound.Prepared.ForDue(ActivePlants, index, PotOf, data.Lights, data.Places,
                data.Stretches, time, data.PutOffs, settings.RoundDays, seasonFactors: null)
            : null;

        OuterPot = OuterPotReminders.Prepared.Build(ActivePlants, index.CareLogsByPlant, settings, time);

        DailyRound = settings.DailyRound
            ? Today.DailyRound.Prepared.Build(data.Places, ActivePlants, ActivePropagations, data.CareLogs,
                data.LastActivity, time, feedStart)
            : null;

        PestCases = PestService.PreparedCases.Build(
            data.PestCases, ActivePlants, data.PestTreatments, data.Places, cleanWeeks, data.PutOffs);

        OnTheWayOrders = data.Orders
            .Where(o => o.IsOnTheWay && o.Order.ExpectedOn is not null)
            .OrderBy(o => o.Order.ExpectedOn)
            .ThenBy(o => o.Order.CreatedAt)
            .ToList();

        liveStocktakeEntries = data.StocktakeEntries.Where(e => !e.IsDeleted && e.Answer is not null).ToList();

        var waterChangeList = new List<(Propagation, DateOnly?, int)>();
        if (ActivePropagations.Count > 0)
        {
            Dictionary<Guid, List<DateOnly>>? changeDays = null;
            foreach (var p in ActivePropagations)
            {
                if (p.IsDormant || !WaterChangeLog.Takes(p.Medium) || p.WaterChangeDays is not { } every)
                    continue;
                changeDays ??= WaterChangeLog.DaysByBatch(data.PropagationCareLogs);
                DateOnly? last = changeDays.TryGetValue(p.Id, out var days) ? days.Max() : null;
                waterChangeList.Add((p, last, every));
            }
        }
        waterChangeCandidates = waterChangeList;
    }

    public IReadOnlyList<Plant> ActivePlants { get; }
    public IReadOnlyList<Propagation> ActivePropagations { get; }
    public IReadOnlyList<AttentionItem> FlaggedCandidates { get; }
    public IReadOnlyList<LookAgain> LookAgainCandidates { get; }
    public IReadOnlyList<Plant> QuarantineCandidates { get; }
    public IReadOnlyList<Plant> TransitionCandidates { get; }
    public IReadOnlyList<Plant> RestCandidates { get; }
    public IReadOnlyList<IntervalItem> CareItems { get; }
    public IReadOnlyList<IntervalItem> CareItemsByName { get; }
    public WateringRound.Prepared? Watering { get; }
    public OuterPotReminders.Prepared OuterPot { get; }
    public DailyRound.Prepared? DailyRound { get; }
    public PestService.PreparedCases PestCases { get; }
    public IReadOnlyList<OrderView> OnTheWayOrders { get; }

    public DormantPeriods DormantPeriodsOf(Plant plant)
    {
        if (Watering is not null && Watering.TryGet(plant.Id, out var state))
            return state.Periods;
        if (!dormantCache.TryGetValue(plant.Id, out var periods))
            dormantCache[plant.Id] = periods = DormantPeriods.Of(plant, data.Index.PlantChangesBySubject[plant.Id], time);
        return periods;
    }

    public IReadOnlyList<PhotoDue> PhotosDueFor(DateOnly day, TimeProvider clock)
    {
        if (!data.Settings.PhotoReminder)
            return [];
        var key = (day.Year, day.Month);
        if (!photoCache.TryGetValue(key, out var due))
            photoCache[key] = due = PhotoRound.Due(ActivePlants, ActivePropagations, data.NewestPhotos, data.Places, clock);
        return due;
    }

    public int StocktakeRemainingOn(DateOnly day)
    {
        if (liveStocktakeEntries.Count == 0)
            return ActivePlants.Count;

        var from = day.AddDays(-Stocktake.StocktakeRules.RecentDays);
        HashSet<Guid>? checkedIds = null;
        for (var i = 0; i < liveStocktakeEntries.Count; i++)
        {
            var e = liveStocktakeEntries[i];
            if (e.On >= from && e.On <= day)
            {
                checkedIds ??= [];
                checkedIds.Add(e.PlantId);
            }
        }
        if (checkedIds is null)
            return ActivePlants.Count;

        var remaining = 0;
        for (var i = 0; i < ActivePlants.Count; i++)
            if (!checkedIds.Contains(ActivePlants[i].Id))
                remaining++;
        return remaining;
    }

    public IReadOnlyList<Plant> WinterLightOn(DateOnly day, Hemisphere hemisphere)
    {
        if (WinterLight.SeasonOf(day, hemisphere, data.Settings.Latitude) is not { } season
            || data.PutOffs.IsPutOff(WinterLight.Key(season.Start), day))
            return [];

        if (winterLightCandidates is null)
        {
            litPlaceIds ??= WateringRound.Prepared.BuildLitPlaceIds(data.Lights, data.Places);
            winterLightCandidates = [.. ActivePlants
                .Where(p => p.LikesLight is LightLevel.BrightIndirect or LightLevel.DirectSun
                    && !WateringRound.Prepared.IsPlaceLit(p.PlaceId, litPlaceIds, data.Places)
                    && !data.Places.IsOutdoors(p.PlaceId))
                .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];
        }
        return winterLightCandidates;
    }

    public IReadOnlyList<Plant> BringInOn(DateOnly day)
    {
        if (FrostDates.FirstAround(data.Settings.FirstFrost, day) is not { } frost
            || data.PutOffs.IsPutOff(FrostDates.BringInKey(frost), day))
            return [];

        return bringInCandidates ??= [.. ActivePlants
            .Where(p => FrostDates.InFrost(p, data.Places))
            .OrderByDescending(p => p.LowestTemperature > 0 ? p.LowestTemperature : null)
            .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];
    }

    public IReadOnlyList<Plant> PutOutOn(DateOnly day)
    {
        if (FrostDates.LastAround(data.Settings.LastFrost, day) is not { } frost
            || data.PutOffs.IsPutOff(FrostDates.PutOutKey(frost), day))
            return [];

        if (putOutCache.TryGetValue(frost, out var cached))
            return cached;

        if (!frostSettled)
        {
            frostSettled = true;
            frostPlaceIds = data.Places.InFrost.Select(p => p.Id).ToList();
            if (frostPlaceIds.Count > 0)
            {
                insideForFrost = ActivePlants
                    .Where(p => p.PlaceId is not null && !FrostDates.InFrost(p, data.Places))
                    .ToList();
                if (insideForFrost.Count > 0)
                    settledFrostHistory = SpotHistory.SettlePlants(
                        data.Places, insideForFrost, data.PlantChanges, time.LocalDay, data.Index.PlantChangesBySubject);
            }
        }

        var result = settledFrostHistory is not null
            ? FrostDates.PutOutWithSettled(insideForFrost!, settledFrostHistory, frostPlaceIds!, frost)
            : [];
        putOutCache[frost] = result;
        return result;
    }

    public IReadOnlyList<WaterChangeDue> WaterChangesOn(DateOnly day)
    {
        if (waterChangeCandidates.Count == 0)
            return [];

        var due = new List<WaterChangeDue>();
        for (var i = 0; i < waterChangeCandidates.Count; i++)
        {
            var (p, last, every) = waterChangeCandidates[i];
            var since = day.DayNumber - (last ?? p.StartedOn).DayNumber;
            if (since >= every)
                due.Add(new WaterChangeDue(p, last, since));
        }
        return due.Count <= 1
            ? due
            : due
                .OrderByDescending(d => d.DaysSince - d.Propagation.WaterChangeDays!.Value)
                .ThenBy(d => d.Propagation.DisplayName, StringComparer.CurrentCultureIgnoreCase)
                .ToList();
    }
}
