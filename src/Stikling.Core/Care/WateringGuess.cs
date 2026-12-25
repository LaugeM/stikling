using Stikling.Core.Away;
using Stikling.Core.Models;

namespace Stikling.Core.Care;

/// <summary>How the app has come to its guess for a plant.</summary>
public enum WateringMode
{
    /// <summary>Not enough in the log yet to say anything.</summary>
    Learning,

    /// <summary>From the days between waterings.</summary>
    Interval,

    /// <summary>From how long the moisture meter took to fall to the watering level after a watering.</summary>
    Meter
}

/// <summary>
/// When a plant is next worth a look for watering, learned only from its own care log. It never
/// uses a care guide or a fixed interval, says nothing until there is enough to go on, and when
/// in doubt it guesses later. A reminder to water too early does more harm than a late one, so
/// the day is the day to check the plant, not the day to water it.
/// </summary>
/// <param name="LastWatered">The last day it got water, or null if the log has none.</param>
/// <param name="DaysSince">Days since then, never below 0.</param>
/// <param name="UsualDays">The usual days between waterings, or the usual days to dry down to the watering level in meter mode.</param>
/// <param name="LearnedFrom">How many waterings the estimate rests on.</param>
/// <param name="WateringsNeeded">While learning, how many more waterings it takes before it says anything.</param>
/// <param name="CheckOn">The day it's due. Null while learning.</param>
/// <param name="LatestReading">The newest meter reading since the last watering.</param>
/// <param name="SeasonAdjusted">True when the time of year changed the estimate.</param>
/// <param name="DaysShortening">True when the days are getting shorter and the plant isn't under a light.</param>
public sealed record WateringGuess(
    WateringForm Form,
    WateringMode Mode,
    DateOnly? LastWatered,
    int? DaysSince,
    int? UsualDays,
    int LearnedFrom,
    int WateringsNeeded,
    DateOnly? CheckOn,
    MoistureReading? LatestReading,
    bool SeasonAdjusted,
    bool DaysShortening)
{
    /// <summary>Gaps between waterings needed before the interval is trusted.</summary>
    public const int GapsNeeded = 3;

    // Every older sample counts this much less than the one after it
    private const double RecencyDecay = 0.8;

    private static readonly double[] RecencyPowers = BuildRecencyPowers();

    private static double[] BuildRecencyPowers()
    {
        var powers = new double[64];
        for (var i = 0; i < powers.Length; i++)
            powers[i] = Math.Pow(RecencyDecay, i);
        return powers;
    }

    // Samples from an earlier year count extra when it's the same time of year now
    private const double LastYearWeight = 1.5;

    /// <summary>
    /// How many days to wait before asking again when the meter still reads wet, a fraction of
    /// the usual time it takes to dry down. For the "Still wet" answer on Today.
    /// </summary>
    public static int StillWetWait(int usualDays) =>
        Math.Max(1, (int)Math.Round(usualDays / 4.0, MidpointRounding.AwayFromZero));

    // Anything that puts water in counts, the way topping up and flushing a reservoir does
    private static bool PutsWaterIn(CareKind kind) =>
        kind is CareKind.Watered or CareKind.Fertilised or CareKind.Flushed or CareKind.ToppedUp;

    private static IEnumerable<CareLog> OwnLogs(Plant plant, IEnumerable<CareLog> logs) =>
        logs.Where(l => !l.IsDeleted && l.PlantId == plant.Id
            && (plant.WateringSince is not { } since || l.OccurredOn >= since));

    /// <summary>The days the plant got water, oldest first, once each however many entries a day has.</summary>
    public static IReadOnlyList<DateOnly> Waterings(Plant plant, IEnumerable<CareLog> logs) =>
        OwnLogs(plant, logs).Where(l => PutsWaterIn(l.Kind)).Select(l => l.OccurredOn).Distinct().Order().ToList();

    /// <summary>
    /// The days between each watering and the next, with the day each started on, oldest first.
    /// Nothing is left out but the gaps across a stretch away or a stretch not logged, so it holds the
    /// dormant stretches too.
    /// </summary>
    public static IReadOnlyList<(DateOnly Start, int Days)> Gaps(
        Plant plant, IEnumerable<CareLog> logs, IReadOnlyList<AwayStretch> stretches) =>
        GapsBetween(plant, Waterings(plant, logs), stretches);

    /// <summary>The gaps that started while the plant was dormant, or the ones that didn't.</summary>
    public static IReadOnlyList<(DateOnly Start, int Days)> Gaps(
        Plant plant, IEnumerable<CareLog> logs, DormantPeriods periods, bool dormant, IReadOnlyList<AwayStretch> stretches) =>
        Gaps(plant, logs, stretches).Where(g => periods.Contains(g.Start) == dormant).ToList();

    // A gap across a stretch the plant wasn't watered in says nothing about its pace, see AwayTime.LeavesOut.
    // Nor does one across a stretch that wasn't logged, even with a watering logged inside it.
    private static List<(DateOnly Start, int Days)> GapsBetween(
        Plant plant, IReadOnlyList<DateOnly> days, IReadOnlyList<AwayStretch> stretches)
    {
        var gaps = new List<(DateOnly, int)>();
        for (var i = 0; i + 1 < days.Count; i++)
        {
            if (!AwayTime.LeavesOut(stretches, days, days[i], days[i + 1])
                && !NotLoggedStretch.AnyCrosses(plant, days[i], days[i + 1]))
                gaps.Add((days[i], days[i + 1].DayNumber - days[i].DayNumber));
        }
        return gaps;
    }

    /// <summary>Works out the guess for one plant.</summary>
    /// <param name="logs">Care entries for any plants. Only this plant's count.</param>
    /// <param name="timeline">Timeline entries for any subject. Only this plant's changes count, for telling when it was dormant.</param>
    /// <param name="lit">The plant is under a grow light, so the time of year says nothing about it.</param>
    /// <param name="seasonFactor">How much the collection's plants shift their pace this month, from <see cref="WateringSeasonFactor"/>.</param>
    /// <param name="stretches">The stretches set aside. A gap or a dry-down across one the plant wasn't watered in is left out.</param>
    public static WateringGuess Of(
        Plant plant,
        IEnumerable<CareLog> logs,
        IEnumerable<TimelineEntry> timeline,
        WateringForm form,
        bool lit,
        Hemisphere hemisphere,
        DateOnly today,
        double? seasonFactor,
        IReadOnlyList<AwayStretch> stretches,
        TimeProvider time)
    {
        var own = OwnLogs(plant, logs).ToList();
        var waterings = own.Where(l => PutsWaterIn(l.Kind)).Select(l => l.OccurredOn).Distinct().Order().ToList();
        var periods = DormantPeriods.Of(plant, timeline, time);
        var dormant = plant.IsDormant;
        var shortening = !lit && Seasons.DaysShortening(today, hemisphere);

        DateOnly? last = waterings.Count > 0 ? waterings[^1] : null;
        int? daysSince = last is { } l ? Math.Max(0, today.DayNumber - l.DayNumber) : null;

        // One reading a day, the one written last
        var readings = own
            .Where(r => r.Kind == CareKind.MoistureReading && r.Moisture is not null)
            .GroupBy(r => r.OccurredOn)
            .Select(g => (On: g.Key, Value: g.OrderBy(r => r.CreatedAt).Last().Moisture!.Value))
            .OrderBy(r => r.On)
            .ToList();

        MoistureReading? latest = null;
        if (last is { } lastDay && readings.Any(r => r.On > lastDay))
        {
            var newest = readings[^1];
            latest = new MoistureReading(newest.Value, newest.On, Math.Max(0, today.DayNumber - newest.On.DayNumber));
        }

        WateringGuess Make(WateringMode mode, int? usual, int learnedFrom, int needed, DateOnly? checkOn, bool adjusted) =>
            new(form, mode, last, daysSince, usual, learnedFrom, needed, checkOn, latest, adjusted, shortening);

        // Only what happened in the same state counts: a plant resting waters on another pace
        var inBucket = waterings.Where(d => periods.Contains(d) == dormant).ToList();

        // The meter, for a plant that dries out between waterings
        if (form == WateringForm.TopWatered && waterings.Count >= 2)
        {
            var waterAt = plant.WaterAt ?? Plant.DefaultWaterAt;
            var dry = DryDowns(plant, waterings, readings, periods, dormant, waterAt, stretches);
            if (dry.Count > 0)
            {
                var (dryDays, adjusted) = Estimate(dry, today, lit, hemisphere, seasonFactor);
                var checkOn = MeterCheckOn(last!.Value, readings.Where(r => r.On > last.Value).ToList(), dryDays, waterAt);
                return Make(WateringMode.Meter, dryDays, dry.Count, 0, checkOn, adjusted);
            }
        }

        var gaps = GapsBetween(plant, waterings, stretches).Where(g => periods.Contains(g.Start) == dormant).ToList();
        if (gaps.Count >= GapsNeeded && last is { } lastWatered)
        {
            var (days, adjusted) = Estimate(gaps, today, lit, hemisphere, seasonFactor);
            return Make(WateringMode.Interval, days, gaps.Count + 1, 0, lastWatered.AddDays(days), adjusted);
        }

        return Make(WateringMode.Learning, null, inBucket.Count, Math.Max(1, GapsNeeded + 1 - inBucket.Count), null, false);
    }

    // For each cycle that began in the right state: the days from the watering until the meter
    // first read the watering level or lower. A reading on the day of the next watering belongs to
    // the cycle that ends then, since it was most likely taken to decide on the watering. A cycle that
    // crosses a stretch not logged is left out whole, since a watering in it may be missing from the log.
    private static List<(DateOnly Start, int Days)> DryDowns(
        Plant plant,
        IReadOnlyList<DateOnly> waterings,
        IReadOnlyList<(DateOnly On, int Value)> readings,
        DormantPeriods periods,
        bool dormant,
        int waterAt,
        IReadOnlyList<AwayStretch> stretches)
    {
        var samples = new List<(DateOnly, int)>();
        for (var i = 0; i + 1 < waterings.Count; i++)
        {
            var (start, next) = (waterings[i], waterings[i + 1]);
            if (periods.Contains(start) != dormant || NotLoggedStretch.AnyCrosses(plant, start, next))
                continue;

            var dry = readings.FirstOrDefault(r => r.On > start && r.On <= next && r.Value <= waterAt);
            if (dry != default && !AwayTime.LeavesOut(stretches, waterings, start, dry.On))
                samples.Add((start, dry.On.DayNumber - start.DayNumber));
        }
        return samples;
    }

    private static DateOnly MeterCheckOn(
        DateOnly last, IReadOnlyList<(DateOnly On, int Value)> cycle, int dryDays, int waterAt)
    {
        if (cycle.Count == 0)
            return last.AddDays(dryDays);

        var (on, value) = cycle[^1];

        // The meter already says dry
        if (value <= waterAt)
            return on;

        // Falling over several readings: when the line through them reaches the watering level
        if (cycle.Count >= 2 && Slope(cycle) is { } slope && ByTrend(on, value, waterAt, slope) is { } byTrend)
            return byTrend;

        // Still wet and no trend to go by: the usual time to dry, and not before a while from now
        var usual = last.AddDays(dryDays);
        var later = on.AddDays(StillWetWait(dryDays));
        return usual > later ? usual : later;
    }

    /// <summary>The most days ahead a falling trend is trusted to say when the meter reaches the watering level.</summary>
    public const int MaxTrendDays = 365;

    /// <summary>
    /// The day a line falling by <paramref name="slope"/> points a day from <paramref name="value"/> on
    /// <paramref name="on"/> reaches the watering level, and never before the day after. Null when it
    /// isn't falling, or so slowly it would take more than <see cref="MaxTrendDays"/>: a slope that is
    /// almost flat, or only off zero by rounding, says nothing about when it will be dry.
    /// </summary>
    public static DateOnly? ByTrend(DateOnly on, int value, int waterAt, double slope)
    {
        if (!(slope < 0) || double.IsNaN(slope))
            return null;
        var daysToGo = Math.Ceiling((value - waterAt) / -slope);
        if (double.IsNaN(daysToGo) || daysToGo > MaxTrendDays)
            return null;
        return on.AddDays(Math.Max(1, (int)daysToGo));
    }

    // Reading points per day, by least squares. Null with only one day to go by.
    private static double? Slope(IReadOnlyList<(DateOnly On, int Value)> points)
    {
        var meanX = points.Average(p => (double)p.On.DayNumber);
        var meanY = points.Average(p => (double)p.Value);
        var spread = points.Sum(p => Math.Pow(p.On.DayNumber - meanX, 2));
        if (spread == 0)
            return null;
        return points.Sum(p => (p.On.DayNumber - meanX) * (p.Value - meanY)) / spread;
    }

    /// <summary>
    /// Day-invariant per-plant watering data, precomputed once from the plant's care logs and
    /// history so a single day avoids double work between the season factor and the guess, and a
    /// multi-day feed evaluates every day without rescanning logs.
    /// </summary>
    internal sealed class PreparedPlant
    {
        private readonly IReadOnlyList<(DateOnly On, int Value)> cycleReadings;
        private readonly int waterAt;
        private readonly int ownMedianDays;
        private readonly bool lit;

        // Cached Estimate values keyed by recentStart so multi-day feeds don't re-sort recent samples
        private int cachedRecentStart = -1;
        private int cachedMedian;
        private int cachedP75 = -1;
        private bool hasEstimateCache;
        private bool cachedShortening;
        private double? cachedSeasonFactor;
        private int cachedUsualDays;
        private bool cachedAdjusted;
        private DateOnly cachedCheckOn;

        private PreparedPlant(
            Plant plant,
            WateringForm form,
            bool lit,
            DormantPeriods periods,
            DateOnly? lastWatered,
            DateOnly? maxMoistureReadingDay,
            (DateOnly On, int Value)? latestReading,
            IReadOnlyList<(DateOnly On, int Value)> cycleReadings,
            IReadOnlyList<(DateOnly Start, int Days)> awakeGaps,
            int awakeUsualDays,
            WateringMode mode,
            IReadOnlyList<(DateOnly Start, int Days)> samples,
            int ownMedianDays,
            int learnedFrom,
            int wateringsNeeded,
            int waterAt)
        {
            Plant = plant;
            Form = form;
            this.lit = lit;
            Periods = periods;
            LastWatered = lastWatered;
            MaxMoistureReadingDay = maxMoistureReadingDay;
            LatestReading = latestReading;
            this.cycleReadings = cycleReadings;
            AwakeGaps = awakeGaps;
            AwakeUsualDays = awakeUsualDays;
            Mode = mode;
            Samples = samples;
            this.ownMedianDays = ownMedianDays;
            LearnedFrom = learnedFrom;
            WateringsNeeded = wateringsNeeded;
            this.waterAt = waterAt;
        }

        public Plant Plant { get; }
        public WateringForm Form { get; }
        public bool Lit => lit;
        public DormantPeriods Periods { get; }
        public DateOnly? LastWatered { get; }
        public DateOnly? MaxMoistureReadingDay { get; }
        public (DateOnly On, int Value)? LatestReading { get; }
        public IReadOnlyList<(DateOnly Start, int Days)> AwakeGaps { get; }
        public int AwakeUsualDays { get; }
        public WateringMode Mode { get; }
        public IReadOnlyList<(DateOnly Start, int Days)> Samples { get; }
        public int LearnedFrom { get; }
        public int WateringsNeeded { get; }

        public static PreparedPlant Build(
            Plant plant,
            IEnumerable<CareLog> plantLogs,
            IEnumerable<TimelineEntry> plantChanges,
            WateringForm form,
            bool lit,
            IReadOnlyList<AwayStretch> stretches,
            TimeProvider time)
        {
            var wateringSince = plant.WateringSince;
            var wateringDays = new List<DateOnly>();
            List<(DateOnly On, DateTimeOffset CreatedAt, int Value)>? rawReadings = null;
            DateOnly? maxMoistureDay = null;

            foreach (var l in plantLogs)
            {
                if (l.IsDeleted || l.PlantId != plant.Id)
                    continue;
                if (l.Kind == CareKind.MoistureReading && (maxMoistureDay is null || l.OccurredOn > maxMoistureDay.Value))
                    maxMoistureDay = l.OccurredOn;
                if (wateringSince is { } since && l.OccurredOn < since)
                    continue;

                if (PutsWaterIn(l.Kind))
                    wateringDays.Add(l.OccurredOn);
                else if (l.Kind == CareKind.MoistureReading && l.Moisture is { } m)
                {
                    rawReadings ??= [];
                    rawReadings.Add((l.OccurredOn, l.CreatedAt, m));
                }
            }

            // Sort and deduplicate watering days oldest-first
            if (wateringDays.Count > 1)
            {
                wateringDays.Sort();
                var write = 1;
                for (var read = 1; read < wateringDays.Count; read++)
                {
                    if (wateringDays[read] != wateringDays[write - 1])
                        wateringDays[write++] = wateringDays[read];
                }
                if (write < wateringDays.Count)
                    wateringDays.RemoveRange(write, wateringDays.Count - write);
            }

            var periods = DormantPeriods.Of(plant, plantChanges, time);
            var dormant = plant.IsDormant;
            DateOnly? last = wateringDays.Count > 0 ? wateringDays[^1] : null;

            List<(DateOnly On, int Value)>? readings = null;
            (DateOnly On, int Value)? latestReading = null;
            if (rawReadings is not null)
            {
                var byDay = new Dictionary<DateOnly, (DateTimeOffset CreatedAt, int Value)>();
                for (var i = 0; i < rawReadings.Count; i++)
                {
                    var (on, createdAt, val) = rawReadings[i];
                    if (!byDay.TryGetValue(on, out var seen) || createdAt >= seen.CreatedAt)
                        byDay[on] = (createdAt, val);
                }
                readings = new List<(DateOnly On, int Value)>(byDay.Count);
                foreach (var kv in byDay)
                    readings.Add((kv.Key, kv.Value.Value));
                readings.Sort((a, b) => a.On.CompareTo(b.On));

                if (last is { } lastDay && readings[^1].On > lastDay)
                    latestReading = readings[^1];
            }

            var allGaps = wateringDays.Count >= 2 ? GapsBetween(plant, wateringDays, stretches) : [];
            var hasPeriods = periods.Starts.Count > 0;

            IReadOnlyList<(DateOnly Start, int Days)> awakeGaps = [];
            var awakeUsual = 0;
            if (!lit && allGaps.Count > 0)
            {
                if (!hasPeriods)
                {
                    awakeGaps = allGaps;
                }
                else
                {
                    var filtered = new List<(DateOnly Start, int Days)>(allGaps.Count);
                    for (var i = 0; i < allGaps.Count; i++)
                        if (!periods.Contains(allGaps[i].Start))
                            filtered.Add(allGaps[i]);
                    awakeGaps = filtered;
                }
                if (awakeGaps.Count >= 6)
                    awakeUsual = WateringSeasonFactor.MedianDays(awakeGaps);
            }

            var waterAt = plant.WaterAt ?? Plant.DefaultWaterAt;
            if (form == WateringForm.TopWatered && wateringDays.Count >= 2 && readings is not null)
            {
                var dry = DryDowns(plant, wateringDays, readings, periods, dormant, waterAt, stretches);
                if (dry.Count > 0)
                {
                    var cycle = new List<(DateOnly On, int Value)>();
                    var lastDay = last!.Value;
                    for (var i = 0; i < readings.Count; i++)
                        if (readings[i].On > lastDay)
                            cycle.Add(readings[i]);

                    return new PreparedPlant(
                        plant, form, lit, periods, last, maxMoistureDay, latestReading, cycle,
                        awakeGaps, awakeUsual, WateringMode.Meter, dry, MedianOf(dry), dry.Count, 0, waterAt);
                }
            }

            IReadOnlyList<(DateOnly Start, int Days)> bucketGaps;
            if (!hasPeriods)
            {
                bucketGaps = dormant ? [] : allGaps;
            }
            else if (!lit && !dormant)
            {
                bucketGaps = awakeGaps;
            }
            else
            {
                var filtered = new List<(DateOnly Start, int Days)>(allGaps.Count);
                for (var i = 0; i < allGaps.Count; i++)
                    if (periods.Contains(allGaps[i].Start) == dormant)
                        filtered.Add(allGaps[i]);
                bucketGaps = filtered;
            }

            if (bucketGaps.Count >= GapsNeeded && last is not null)
            {
                return new PreparedPlant(
                    plant, form, lit, periods, last, maxMoistureDay, latestReading, [],
                    awakeGaps, awakeUsual, WateringMode.Interval, bucketGaps, MedianOf(bucketGaps), bucketGaps.Count + 1, 0, waterAt);
            }

            var inBucketCount = 0;
            if (!hasPeriods)
            {
                inBucketCount = dormant ? 0 : wateringDays.Count;
            }
            else
            {
                for (var i = 0; i < wateringDays.Count; i++)
                    if (periods.Contains(wateringDays[i]) == dormant)
                        inBucketCount++;
            }

            return new PreparedPlant(
                plant, form, lit, periods, last, maxMoistureDay, latestReading, [],
                awakeGaps, awakeUsual, WateringMode.Learning, [], 0, inBucketCount, Math.Max(1, GapsNeeded + 1 - inBucketCount), waterAt);
        }

        public WateringGuess Evaluate(DateOnly today, Hemisphere hemisphere, double? seasonFactor)
        {
            var shortening = !lit && Seasons.DaysShortening(today, hemisphere);
            int? daysSince = LastWatered is { } l ? Math.Max(0, today.DayNumber - l.DayNumber) : null;
            MoistureReading? latest = LatestReading is { } r
                ? new MoistureReading(r.Value, r.On, Math.Max(0, today.DayNumber - r.On.DayNumber))
                : null;

            if (Mode == WateringMode.Learning)
                return new(Form, WateringMode.Learning, LastWatered, daysSince, null, LearnedFrom, WateringsNeeded, null, latest, false, shortening);

            var recentStart = 0;
            var cutoff = today.DayNumber - 365;
            while (recentStart < Samples.Count && Samples[recentStart].Start.DayNumber < cutoff)
                recentStart++;
            if (recentStart == Samples.Count)
                recentStart = 0;

            var hasOldSamples = !lit && today.DayNumber - Samples[0].Start.DayNumber > 300;
            int usualDays;
            bool adjusted;
            DateOnly checkOn;

            if (!hasOldSamples && hasEstimateCache
                && cachedRecentStart == recentStart
                && cachedShortening == shortening
                && cachedSeasonFactor == seasonFactor)
            {
                usualDays = cachedUsualDays;
                adjusted = cachedAdjusted;
                checkOn = cachedCheckOn;
            }
            else
            {
                if (cachedRecentStart != recentStart)
                {
                    cachedRecentStart = recentStart;
                    cachedMedian = Whole(PercentileSlice(Samples, recentStart, Samples.Count - recentStart, 1.0, 0.5));
                    cachedP75 = -1;
                }

                if (lit)
                {
                    usualDays = cachedMedian;
                    adjusted = false;
                }
                else
                {
                    List<(DateOnly Start, int Days)>? lastYears = null;
                    if (hasOldSamples)
                    {
                        var oldCutoff = today.DayNumber - 300;
                        for (var i = 0; i < Samples.Count; i++)
                        {
                            var s = Samples[i];
                            if (s.Start.DayNumber >= oldCutoff)
                                break;
                            if (Seasons.SameTimeOfYear(s.Start, today))
                            {
                                lastYears ??= [];
                                lastYears.Add(s);
                            }
                        }
                    }

                    double value;
                    if (lastYears is { Count: >= 2 })
                        value = Math.Max(PercentileSlice(lastYears, 0, lastYears.Count, LastYearWeight, 0.5), cachedMedian);
                    else if (seasonFactor is { } factor)
                        value = Math.Max(ownMedianDays * factor, cachedMedian);
                    else if (shortening)
                    {
                        if (cachedP75 < 0)
                            cachedP75 = (int)PercentileSlice(Samples, recentStart, Samples.Count - recentStart, 1.0, 0.75);
                        value = cachedP75;
                    }
                    else
                        value = cachedMedian;

                    usualDays = Whole(value);
                    adjusted = usualDays != cachedMedian;
                }

                checkOn = Mode == WateringMode.Meter
                    ? MeterCheckOn(LastWatered!.Value, cycleReadings, usualDays, waterAt)
                    : LastWatered!.Value.AddDays(usualDays);

                if (!hasOldSamples)
                {
                    hasEstimateCache = true;
                    cachedShortening = shortening;
                    cachedSeasonFactor = seasonFactor;
                    cachedUsualDays = usualDays;
                    cachedAdjusted = adjusted;
                    cachedCheckOn = checkOn;
                }
            }

            return new(Form, Mode, LastWatered, daysSince, usualDays, LearnedFrom, 0, checkOn, latest, adjusted, shortening);
        }

        private static int MedianOf(IReadOnlyList<(DateOnly Start, int Days)> samples)
        {
            var days = new int[samples.Count];
            for (var i = 0; i < samples.Count; i++)
                days[i] = samples[i].Days;
            Array.Sort(days);
            return days[days.Length / 2];
        }
    }

    private static double PercentileSlice(
        IReadOnlyList<(DateOnly Start, int Days)> items,
        int start,
        int count,
        double extra,
        double share)
    {
        Span<(int Days, double Weight, int Index)> entries = count <= 64
            ? stackalloc (int Days, double Weight, int Index)[count]
            : new (int Days, double Weight, int Index)[count];
        var totalWeight = 0.0;
        for (var i = 0; i < count; i++)
        {
            var exp = count - 1 - i;
            var pow = exp < RecencyPowers.Length ? RecencyPowers[exp] : Math.Pow(RecencyDecay, exp);
            var w = extra * pow;
            entries[i] = (items[start + i].Days, w, i);
            totalWeight += w;
        }
        entries.Sort(static (a, b) =>
        {
            var c = a.Days.CompareTo(b.Days);
            return c != 0 ? c : a.Index.CompareTo(b.Index);
        });

        var goal = totalWeight * share + 1e-9;
        var sum = 0.0;
        for (var i = 0; i < count; i++)
        {
            sum += entries[i].Weight;
            if (sum > goal)
                return entries[i].Days;
        }
        return entries[count - 1].Days;
    }

    /// <summary>
    /// The usual number of days from samples of (the day it started, how many days it took).
    /// Recent samples count most. When it isn't under a light, the time of year matters too:
    /// the same weeks of earlier years lead when there are enough, otherwise other plants' shift
    /// this month moves the plant's own median, and while the days shorten the guess leans
    /// to the slower end. The result is at least a day.
    /// </summary>
    internal static (int Days, bool Adjusted) Estimate(
        IReadOnlyList<(DateOnly Start, int Days)> samples,
        DateOnly today,
        bool lit,
        Hemisphere hemisphere,
        double? seasonFactor)
    {
        var ordered = samples.OrderBy(s => s.Start).ToList();
        var recent = ordered.Where(s => today.DayNumber - s.Start.DayNumber <= 365).ToList();
        if (recent.Count == 0)
            recent = ordered;

        var median = Whole(Percentile(Weigh(recent), 0.5));
        if (lit)
            return (median, false);

        var shortening = Seasons.DaysShortening(today, hemisphere);
        var lastYears = ordered
            .Where(s => today.DayNumber - s.Start.DayNumber > 300 && Seasons.SameTimeOfYear(s.Start, today))
            .ToList();

        double value;
        if (lastYears.Count >= 2)
            // Last year can make it later than the recent pace but never earlier, so a quick
            // spring last year doesn't bring a check forward before this plant has sped up
            value = Math.Max(Percentile(Weigh(lastYears, LastYearWeight), 0.5), median);
        else if (seasonFactor is { } factor)
        {
            // Other plants can only make it later than this plant's own recent pace, never earlier.
            // In spring its own gaps get shorter by themselves as it is watered more often.
            var own = ordered.Select(s => s.Days).Order().ToList()[ordered.Count / 2] * factor;
            value = Math.Max(own, median);
        }
        else if (shortening)
            value = Percentile(Weigh(recent), 0.75);
        else
            value = median;

        var days = Whole(value);
        return (days, days != median);
    }

    private static int Whole(double days) => Math.Max(1, (int)Math.Round(days, MidpointRounding.AwayFromZero));

    // Newest first gets 1, and each one before it a bit less
    private static List<(int Days, double Weight)> Weigh(IReadOnlyList<(DateOnly Start, int Days)> byStart, double extra = 1)
    {
        var weighted = new List<(int, double)>();
        for (var i = 0; i < byStart.Count; i++)
            weighted.Add((byStart[i].Days, extra * Math.Pow(RecencyDecay, byStart.Count - 1 - i)));
        return weighted;
    }

    // Where the weights add up to the share. On a tie it takes the later one, which leans late.
    internal static double Percentile(List<(int Days, double Weight)> weighted, double share)
    {
        var sorted = weighted.OrderBy(w => w.Days).ToList();
        var goal = sorted.Sum(w => w.Weight) * share + 1e-9;
        var sum = 0.0;
        foreach (var (days, weight) in sorted)
        {
            sum += weight;
            if (sum > goal)
                return days;
        }
        return sorted[^1].Days;
    }
}
