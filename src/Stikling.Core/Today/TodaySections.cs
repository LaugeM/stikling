using Stikling.Core.Away;
using Strings = Stikling.Core.Resources;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Stocktake;

namespace Stikling.Core.Today;

/// <summary>A pest group on Today: what it is called and the cases in it.</summary>
public sealed record DuePestGroup(string Heading, IReadOnlyList<PestCaseView> Cases);

/// <summary>The day of the next round and how many wait for it, for the "Next round" lines.</summary>
public sealed record NextRoundCount(DateOnly Day, int Count);

/// <summary>What the to-do column on Today shows for one day.</summary>
public sealed record TodaySections
{
    public DateOnly Day { get; init; }
    public AwaySpan? AwayNow { get; init; }
    public DateOnly? BackDay { get; init; }
    public IReadOnlyList<BackRow> BackRows { get; init; } = [];

    /// <summary>The list of what to look at first is up, so Water and Worth a look are held back.</summary>
    public bool Holding { get; init; }

    public DailyRoundSuggestion? RoundSuggestion { get; init; }
    public bool WateringOn { get; init; }
    public IReadOnlyList<PestCaseView> DueTreatments { get; init; } = [];
    public IReadOnlyList<PestCaseView> DueChecks { get; init; } = [];
    public IReadOnlyList<PestCaseView> ReadyNow { get; init; } = [];
    public IReadOnlyList<PestCaseView> PlanDoneNow { get; init; } = [];
    public IReadOnlyList<AttentionItem> FlaggedNow { get; init; } = [];
    public IReadOnlyList<LookAgain> LookAgainNow { get; init; } = [];
    public IReadOnlyList<Plant> QuarantineNow { get; init; } = [];
    public IReadOnlyList<Plant> TransitionNow { get; init; } = [];
    public IReadOnlyList<(Plant Plant, DateOnly WindowStart)> RestNow { get; init; } = [];
    public IReadOnlyList<Plant> WinterLightNow { get; init; } = [];
    public (DateOnly Start, DateOnly End)? WinterLightSeason { get; init; }

    /// <summary>Plants outdoors to bring in around the first frost date, when one is typed in Settings.</summary>
    public IReadOnlyList<Plant> BringInNow { get; init; } = [];
    public DateOnly? FirstFrost { get; init; }

    /// <summary>Plants that were outdoors last summer, to put out after the last frost date.</summary>
    public IReadOnlyList<Plant> PutOutNow { get; init; } = [];
    public DateOnly? LastFrost { get; init; }

    /// <summary>Today's daylight hours, only when a latitude is set in Settings.</summary>
    public DaylightToday? Daylight { get; init; }
    public OuterPotReminders OuterPot { get; init; } = OuterPotReminders.None;
    public IReadOnlyList<WateringDue> WateringDue { get; init; } = [];
    public IReadOnlyList<WateringDue> WaterNow { get; init; } = [];
    public IReadOnlyList<WateringDue> WaterComing { get; init; } = [];
    public NextRoundCount? NextRound { get; init; }
    public IReadOnlyList<IntervalItem> CareItems { get; init; } = [];
    public IReadOnlyList<IntervalGroup> CareNow { get; init; } = [];
    public IReadOnlyList<IntervalGroup> CareComing { get; init; } = [];
    public NextRoundCount? CareNextRound { get; init; }
    public IReadOnlyList<OrderArriving> OrdersArriving { get; init; } = [];
    public IReadOnlyList<PropagationCheck> Checks { get; init; } = [];
    public IReadOnlyList<PropagationCheck> ChecksNow { get; init; } = [];
    public NextRoundCount? NextRoundChecks { get; init; }

    /// <summary>Propagations whose water is due to be changed. Ticking one logs the change, and it drops off.</summary>
    public IReadOnlyList<WaterChangeDue> WaterChanges { get; init; } = [];

    public IReadOnlyList<PhotoDue> PhotosDue { get; init; } = [];
    public bool PhotoRoundShows { get; init; }

    /// <summary>The stocktake card in March and September, while plants are still unchecked.</summary>
    public bool StocktakeShows { get; init; }

    /// <summary>How many in-collection plants still need checking in the current stocktake.</summary>
    public int StocktakeRemaining { get; init; }

    /// <summary>How many in-collection plants there are in all.</summary>
    public int StocktakeTotal { get; init; }

    /// <summary>
    /// How many plants each kind of care suits this month, on the first of the month when the line is
    /// turned on in Settings. A hint only: never counted as due, and never on an easy day.
    /// </summary>
    public IReadOnlyList<GoodMonthCount> GoodMonthsNow { get; init; } = [];

    /// <summary>Everything listed as due, except care rows already ticked off, which the page knows about.</summary>
    public int DueCount { get; init; }

    public bool Away => AwayNow is not null;

    /// <summary>Easy day was turned on for this day, so Today shows <see cref="EasyDayOnly"/>.</summary>
    public bool IsEasyDay { get; init; }

    /// <summary>The sections as Today shows them: cut down to <see cref="EasyDayOnly"/> on an easy day.</summary>
    public TodaySections Shown() => IsEasyDay ? EasyDayOnly() : this;

    /// <summary>
    /// What Today shows on an easy day: only what is worse for waiting, which is pest treatments due,
    /// plants flagged Needs attention and water to change on a cutting. The away and quiet block and the
    /// list on the day back stay as they are. Everything else is left out and not counted.
    /// </summary>
    public TodaySections EasyDayOnly() => this with
    {
        IsEasyDay = true,
        RoundSuggestion = null,
        DueChecks = [],
        ReadyNow = [],
        PlanDoneNow = [],
        LookAgainNow = [],
        QuarantineNow = [],
        TransitionNow = [],
        RestNow = [],
        WinterLightNow = [],
        WinterLightSeason = null,
        BringInNow = [],
        PutOutNow = [],
        Daylight = null,
        OuterPot = OuterPotReminders.None,
        WateringDue = [],
        WaterNow = [],
        WaterComing = [],
        NextRound = null,
        CareItems = [],
        CareNow = [],
        CareComing = [],
        CareNextRound = null,
        OrdersArriving = [],
        Checks = [],
        ChecksNow = [],
        NextRoundChecks = null,
        PhotosDue = [],
        PhotoRoundShows = false,
        StocktakeShows = false,
        StocktakeRemaining = 0,
        StocktakeTotal = 0,
        GoodMonthsNow = [],
        DueCount = Away ? 0 : DueTreatments.Count + FlaggedNow.Count + (Holding ? BackRows.Count : WaterChanges.Count)
    };

    /// <summary>Treatments first, then the cases only being watched, each under its own heading when there are any.</summary>
    public IReadOnlyList<DuePestGroup> DuePests =>
        new[] { new DuePestGroup(Strings.Care.TreatmentDue, DueTreatments), new DuePestGroup(Strings.Care.CheckForPests, DueChecks) }
            .Where(g => g.Cases.Count > 0).ToList();

    /// <summary>The sections for the day, worked out from the records the way Today shows them.</summary>
    /// <param name="careItems">The care plan to use again, so a page that has changed nothing in it needn't plan twice.</param>
    /// <param name="seasonFactors">A cache for the watering season factor per month, shared across the days of a feed.</param>
    public static TodaySections For(TodayData data, DateOnly day, TimeProvider time, IReadOnlyList<IntervalItem>? careItems = null, IDictionary<int, double?>? seasonFactors = null)
    {
        var clock = DayClock.On(time, day);
        var settings = data.Settings;
        var putOffs = data.PutOffs;
        var plants = data.Plants;
        var propagations = data.Propagations;
        var places = data.Places;
        var index = data.Index;
        var roundDays = settings.RoundDays;
        var cleanWeeks = settings.CleanWeeks ?? PestService.DefaultCleanWeeks;
        var hemisphere = Seasons.HemisphereOf(clock);
        Pot? PotOf(Guid id) => data.PotsById.GetValueOrDefault(id);

        var activePlants = plants.Where(p => !p.IsDeleted && p.InCollection).ToList();
        var activePlantCount = activePlants.Count;

        var checks = TodayBoard.NeedsChecking(propagations, data.Latest, clock, careDays: data.PropagationCareDays, roundDays: roundDays, putOffs: putOffs);
        var flagged = TodayBoard.NeedsAttention(activePlants, propagations, day)
            .Where(i => !putOffs.IsPutOff(PutOffs.Flag(i.Subject.Id, i.Attention), day)).ToList();
        var lookAgain = ProblemService.LookAgainDue(data.Problems, data.ProblemUpdates, activePlants, day)
            .Where(i => !putOffs.IsPutOff(PutOffs.Problem(i.Problem.Id, i.Since), day)).ToList();

        careItems ??= data.CareIntervals.Count == 0
            ? []
            : CareIntervals.Plan(data.CareIntervals, activePlants, places, data.CareLogs, data.OwnCareKinds, data.Feeds, clock, roundDays, putOffs, index.CareLogsByPlant);
        var careNow = CareIntervals.Now(careItems, day, putOffs);
        var careComing = CareIntervals.Coming(careItems, day, putOffs);

        var photoRound = settings.PhotoReminder
            ? PhotoRound.Due(activePlants, propagations, data.NewestPhotos, places, clock)
            : [];
        var photoShows = photoRound.Count > 0 && !putOffs.IsPutOff(PutOffs.PhotoRound, day);

        // The stocktake card in March and September, while at least one plant is still unchecked
        var stocktakeRemaining = data.StocktakeEntries.Count == 0
            ? activePlantCount
            : StocktakeRules.RemainingForSeason(activePlants, data.StocktakeEntries, day);
        var stocktakeShows = settings.StocktakeReminder
            && StocktakeRules.IsSeasonMonth(day)
            && activePlantCount > 0
            && stocktakeRemaining > 0
            && !putOffs.IsPutOff(PutOffs.Stocktake(day), day);

        var awayNow = AwayTime.Current(data.Stretches, day);
        var backDay = AwayTime.BackDay(data.Stretches, day);

        var roundSuggestion = settings.DailyRound
            ? DailyRound.Suggest(places, activePlants, propagations, data.CareLogs, data.LastActivity, putOffs, clock, roundDays)
            : null;

        var restAsk = RestSeason.AskNow(activePlants, p => DormantPeriods.Of(p, index.PlantChangesBySubject[p.Id], clock), hemisphere, day)
            .Where(r => !putOffs.IsPutOff(PutOffs.Rest(r.Plant.Id, r.WindowStart), day)).ToList();

        var winterLight = WinterLight.Plants(activePlants, data.Lights, places, day, hemisphere, putOffs, settings.Latitude);

        var bringIn = FrostDates.BringIn(activePlants, places, settings.FirstFrost, day, putOffs);
        var putOut = FrostDates.PutOut(activePlants, data.PlantChanges, places, settings.LastFrost, day, putOffs, time.LocalDay, index.PlantChangesBySubject);

        var wateringDue = settings.WateringReminder
            ? WateringRound.Due(activePlants, data.CareLogs, data.PlantChanges, PotOf, data.Lights, places, data.Stretches, hemisphere, clock, putOffs, roundDays, index: index, seasonFactors: seasonFactors)
            : [];

        var described = PestService.Describe(data.PestCases, activePlants, data.PestTreatments, places, day, cleanWeeks, putOffs);
        var outerPot = OuterPotReminders.Find(activePlants, data.CareLogs, settings, clock, index.CareLogsByPlant);

        var quarantineNow = TodayBoard.QuarantineUp(activePlants, day)
            .Where(p => !putOffs.IsPutOff(PutOffs.Quarantine(p.Id, p.QuarantinedSince!.Value), day)).ToList();
        var transitionNow = TodayBoard.TransitionQuiet(activePlants, day)
            .Where(p => !putOffs.IsPutOff(PutOffs.Transition(p.Id, p.TransitionLastNews!.Value), day)).ToList();
        var waterChanges = WaterChangeReminders.Due(propagations, data.PropagationCareLogs, day);
        var ordersArriving = awayNow is not null ? [] : data.Orders
            .Where(o => o.IsOnTheWay && o.Order.ExpectedOn is { } expected && expected <= day)
            .OrderBy(o => o.Order.ExpectedOn).ThenBy(o => o.Order.CreatedAt)
            .Select(o => new OrderArriving(o.Order.Id, o.SellerName, o.Order.ExpectedOn!.Value, o.Order.ExpectedOn == day))
            .ToList();

        return Assemble(data, day, clock, activePlants, activePlantCount, checks, flagged, lookAgain,
            careItems, careNow, careComing, photoRound, photoShows, stocktakeRemaining, stocktakeShows,
            awayNow, backDay, roundSuggestion, restAsk, winterLight, bringIn, putOut, wateringDue,
            described, outerPot, quarantineNow, transitionNow, waterChanges, ordersArriving, hemisphere);
    }

    internal static TodaySections For(TodayData data, DateOnly day, TimeProvider time, TodayFeedContext context)
    {
        var clock = DayClock.On(time, day);
        var settings = data.Settings;
        var putOffs = data.PutOffs;
        var roundDays = settings.RoundDays;
        var hemisphere = Seasons.HemisphereOf(clock);
        var activePlants = context.ActivePlants;
        var activePlantCount = activePlants.Count;

        var checks = context.ActivePropagations.Count == 0
            ? []
            : TodayBoard.NeedsChecking(context.ActivePropagations, data.Latest, clock, careDays: data.PropagationCareDays, roundDays: roundDays, putOffs: putOffs);

        var flagged = context.FlaggedCandidates.Count == 0
            ? []
            : context.FlaggedCandidates
                .Where(i => (i.StartsOn is not { } start || start <= day)
                    && !putOffs.IsPutOff(PutOffs.Flag(i.Subject.Id, i.Attention), day))
                .ToList();

        var lookAgain = context.LookAgainCandidates.Count == 0
            ? []
            : context.LookAgainCandidates
                .Where(i => i.Since <= day && !putOffs.IsPutOff(PutOffs.Problem(i.Problem.Id, i.Since), day))
                .ToList();

        var careItems = context.CareItems;
        var careNow = careItems.Count == 0 ? [] : CareIntervals.NowPresorted(context.CareItemsByName, day, putOffs);
        var careComing = careItems.Count == 0 ? [] : CareIntervals.ComingPresorted(context.CareItemsByName, day, putOffs);

        var photoRound = context.PhotosDueFor(day, clock);
        var photoShows = photoRound.Count > 0 && !putOffs.IsPutOff(PutOffs.PhotoRound, day);

        var stocktakeRemaining = context.StocktakeRemainingOn(day);
        var stocktakeShows = settings.StocktakeReminder
            && StocktakeRules.IsSeasonMonth(day)
            && activePlantCount > 0
            && stocktakeRemaining > 0
            && !putOffs.IsPutOff(PutOffs.Stocktake(day), day);

        var awayNow = AwayTime.Current(data.Stretches, day);
        var backDay = AwayTime.BackDay(data.Stretches, day);

        var roundSuggestion = context.DailyRound?.Suggest(day, putOffs, roundDays);

        var restAsk = context.RestCandidates.Count == 0
            ? []
            : RestSeason.AskNow(context.RestCandidates, context.DormantPeriodsOf, hemisphere, day)
                .Where(r => !putOffs.IsPutOff(PutOffs.Rest(r.Plant.Id, r.WindowStart), day)).ToList();

        var winterLight = context.WinterLightOn(day, hemisphere);
        var bringIn = context.BringInOn(day);
        var putOut = context.PutOutOn(day);

        var wateringDue = context.Watering is not null
            ? context.Watering.DueOn(day, hemisphere, putOffs, roundDays, lookAheadDays: null)
            : [];

        var described = context.PestCases.DescribeOn(day);
        var outerPot = context.OuterPot.On(day, clock.GetUtcNow());

        var quarantineNow = context.QuarantineCandidates.Count == 0
            ? []
            : context.QuarantineCandidates
                .Where(p => p.QuarantineEnds <= day && !putOffs.IsPutOff(PutOffs.Quarantine(p.Id, p.QuarantinedSince!.Value), day))
                .ToList();

        var transitionNow = context.TransitionCandidates.Count == 0
            ? []
            : context.TransitionCandidates
                .Where(p => p.TransitionLastNews!.Value.AddDays((p.TransitionCheckWeeks ?? Plant.DefaultTransitionCheckWeeks) * 7) <= day
                    && !putOffs.IsPutOff(PutOffs.Transition(p.Id, p.TransitionLastNews!.Value), day))
                .ToList();

        var waterChanges = context.WaterChangesOn(day);

        List<OrderArriving> ordersArriving;
        if (awayNow is not null || context.OnTheWayOrders.Count == 0)
        {
            ordersArriving = [];
        }
        else
        {
            ordersArriving = [];
            for (var i = 0; i < context.OnTheWayOrders.Count; i++)
            {
                var o = context.OnTheWayOrders[i];
                var expected = o.Order.ExpectedOn!.Value;
                if (expected > day)
                    break;
                ordersArriving.Add(new OrderArriving(o.Order.Id, o.SellerName, expected, expected == day));
            }
        }

        return Assemble(data, day, clock, activePlants, activePlantCount, checks, flagged, lookAgain,
            careItems, careNow, careComing, photoRound, photoShows, stocktakeRemaining, stocktakeShows,
            awayNow, backDay, roundSuggestion, restAsk, winterLight, bringIn, putOut, wateringDue,
            described, outerPot, quarantineNow, transitionNow, waterChanges, ordersArriving, hemisphere);
    }

    private static TodaySections Assemble(
        TodayData data,
        DateOnly day,
        TimeProvider clock,
        IReadOnlyList<Plant> activePlants,
        int activePlantCount,
        IReadOnlyList<PropagationCheck> checks,
        IReadOnlyList<AttentionItem> flagged,
        IReadOnlyList<LookAgain> lookAgain,
        IReadOnlyList<IntervalItem> careItems,
        IReadOnlyList<IntervalGroup> careNow,
        IReadOnlyList<IntervalGroup> careComing,
        IReadOnlyList<PhotoDue> photoRound,
        bool photoShows,
        int stocktakeRemaining,
        bool stocktakeShows,
        AwaySpan? awayNow,
        DateOnly? backDay,
        DailyRoundSuggestion? roundSuggestion,
        IReadOnlyList<(Plant Plant, DateOnly WindowStart)> restAsk,
        IReadOnlyList<Plant> winterLight,
        IReadOnlyList<Plant> bringIn,
        IReadOnlyList<Plant> putOut,
        IReadOnlyList<WateringDue> wateringDue,
        IReadOnlyList<PestCaseView> described,
        OuterPotReminders outerPot,
        IReadOnlyList<Plant> quarantineNow,
        IReadOnlyList<Plant> transitionNow,
        IReadOnlyList<WaterChangeDue> waterChanges,
        IReadOnlyList<OrderArriving> ordersArriving,
        Hemisphere hemisphere)
    {
        var settings = data.Settings;
        var putOffs = data.PutOffs;
        var roundDays = settings.RoundDays;
        Pot? PotOf(Guid id) => data.PotsById.GetValueOrDefault(id);

        var dueTreatments = PestService.Due(described);
        var readyNow = PestService.ReadyToResolve(described)
            .Where(v => !putOffs.IsPutOff(PutOffs.Resolve(v.Case.Id), day)).ToList();
        var planDoneNow = described.Where(v => v.Case.IsOpen && v.PlanDone).OrderBy(v => v.PlanDoneOn)
            .Where(v => !putOffs.IsPutOff(PutOffs.PlanDone(v.Case.Id), day)).ToList();

        IReadOnlyList<BackRow> backRows = [];
        if (backDay is { } backOn && awayNow is null)
        {
            var timeline = data.BackTimelines.GetValueOrDefault(backOn) ?? [];
            backRows = BackList.Of(backOn, activePlants, data.Propagations, data.CareLogs, timeline, data.PestCases,
                PotOf, data.Lights, data.Places, data.Stretches, hemisphere, clock, settings.BackListLength);
        }

        var holding = BackList.IsHolding(backDay, backRows, putOffs, day);

        // A propagation already under Needs attention isn't listed a second time
        var checksNow = checks.Count == 0
            ? []
            : checks
                .Where(c => !putOffs.IsPutOff(PutOffs.Check(c.Propagation.Id), day) && flagged.All(i => i.Subject.Id != c.Propagation.Id))
                .ToList();

        // One quiet line on the first of the month, when it's turned on: what the month is good for
        var goodMonthsNow = settings.GoodMonthsLine && day.Day == 1
            ? GoodMonths.In(day.Month, activePlants)
            : [];

        // A case that is ready to resolve is asked about under Ready to resolve instead of a weekly check
        var dueChecks = dueTreatments
            .Where(v => v.IsCheck && !(v.ReadyToResolve && !putOffs.IsPutOff(PutOffs.Resolve(v.Case.Id), day))).ToList();
        var dueTreatmentList = dueTreatments.Where(v => !v.IsCheck).ToList();

        var waterNow = wateringDue.Where(d => d.DueNow).ToList();
        // Plants gathered onto a round day are counted in the line on the next round, not listed as coming up
        var waterComing = wateringDue.Where(d => !d.DueNow && !d.Gathered).ToList();

        // On a day that isn't a round day: how many wait for the next one
        NextRoundCount? nextRound = null, careNextRound = null, checksNextRound = null;
        if (roundDays is { Count: > 0 } && !RoundSchedule.IsRoundDay(roundDays, day) && RoundSchedule.Next(roundDays, day) is { } next)
        {
            var careWaiting = CareIntervals.WaitingForRound(careItems, next, day, putOffs).Select(i => i.Plant.Id).ToHashSet();
            if (settings.WateringReminder)
            {
                var waiting = wateringDue.Where(d => d.Gathered && !d.DueNow && d.ShowOn == next).Select(d => d.Plant.Id).ToHashSet();
                if (waiting.Count > 0)
                {
                    // The plants waiting for care from an interval are on the same round
                    waiting.UnionWith(careWaiting);
                    nextRound = new(next, waiting.Count);
                }
            }

            if (nextRound is null && careWaiting.Count > 0)
                careNextRound = new(next, careWaiting.Count);

            if (data.Propagations.Count > 0)
            {
                var nextRoundChecks = TodayBoard.NeedsCheckingNextRound(data.Propagations, data.Latest, clock, roundDays, putOffs, careDays: data.PropagationCareDays);
                var checkCount = nextRoundChecks.Count(c => !putOffs.IsPutOff(PutOffs.Check(c.Propagation.Id), day));
                if (checkCount > 0)
                    checksNextRound = new(next, checkCount);
            }
        }

        // While away nothing is asked for, and while the list on the day back is up it stands for Water and Worth a look
        var dueCount = awayNow is not null ? 0
            : dueTreatmentList.Count + dueChecks.Count + readyNow.Count + planDoneNow.Count + flagged.Count + lookAgain.Count
              + quarantineNow.Count + transitionNow.Count + restAsk.Count + (winterLight.Count > 0 ? 1 : 0)
              + (bringIn.Count > 0 ? 1 : 0) + (putOut.Count > 0 ? 1 : 0)
              + (holding ? backRows.Count : checksNow.Count + waterNow.Count)
              + (holding ? 0 : careNow.Sum(g => g.Items.Count) + waterChanges.Count)
              + (roundSuggestion is not null ? 1 : 0)
              + (photoShows ? 1 : 0)
              + (!holding && stocktakeShows ? 1 : 0);

        return new TodaySections
        {
            Day = day,
            AwayNow = awayNow,
            BackDay = backDay,
            BackRows = backRows,
            Holding = holding,
            RoundSuggestion = roundSuggestion,
            WateringOn = settings.WateringReminder,
            DueTreatments = dueTreatmentList,
            DueChecks = dueChecks,
            ReadyNow = readyNow,
            PlanDoneNow = planDoneNow,
            FlaggedNow = flagged,
            LookAgainNow = lookAgain,
            QuarantineNow = quarantineNow,
            TransitionNow = transitionNow,
            RestNow = restAsk,
            WinterLightNow = winterLight,
            WinterLightSeason = WinterLight.SeasonOf(day, hemisphere, settings.Latitude),
            BringInNow = bringIn,
            FirstFrost = FrostDates.FirstAround(settings.FirstFrost, day),
            PutOutNow = putOut,
            LastFrost = FrostDates.LastAround(settings.LastFrost, day),
            Daylight = settings.Latitude is { } latitude ? Lights.Daylight.Today(day, latitude) : null,
            OuterPot = outerPot,
            WateringDue = wateringDue,
            WaterNow = waterNow,
            WaterComing = waterComing,
            NextRound = nextRound,
            CareItems = careItems,
            CareNow = careNow,
            CareComing = careComing,
            CareNextRound = careNextRound,
            OrdersArriving = ordersArriving,
            Checks = checks,
            ChecksNow = checksNow,
            NextRoundChecks = checksNextRound,
            WaterChanges = waterChanges,
            PhotosDue = photoRound,
            PhotoRoundShows = photoShows,
            StocktakeShows = stocktakeShows,
            StocktakeRemaining = stocktakeRemaining,
            StocktakeTotal = activePlantCount,
            GoodMonthsNow = goodMonthsNow,
            DueCount = dueCount,
            IsEasyDay = settings.EasyDay == day
        };
    }
}
