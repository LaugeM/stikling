using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Today;

/// <summary>A plant on Today for watering, and what the app has worked out about it.</summary>
/// <param name="DueNow">True from the day it comes up on Today. False for one coming up in the next days.</param>
/// <param name="ShowOn">
/// The day it comes up on Today. The day it's due, or with round days the round day before it.
/// </param>
/// <param name="Gathered">
/// True when round days are set and the plant isn't one that dries out faster than the time
/// between them. A gathered plant that isn't due yet is returned so the page can count it for the
/// next round, but isn't listed under Coming up.
/// </param>
public sealed record WateringDue(Plant Plant, WateringGuess Guess, bool DueNow, DateOnly ShowOn, bool Gathered);

/// <summary>The plants Today suggests a look at for watering.</summary>
public static class WateringRound
{
    /// <summary>Plants due within this many days are shown ahead of time.</summary>
    public const int ComingUpDays = 2;

    /// <summary>
    /// The active plants with a reminder that are due, or due within two days, and haven't been
    /// put off. Those due now come first, the longest overdue at the top, then the ones coming
    /// up, and the plant's name decides between two on the same day. A plant still learning is
    /// left out. Whether the reminder is on at all is for the page to check.
    /// With round days set, a plant comes up on the round day before it's due, but never before
    /// the day after it was last watered, read with the meter, or answered "Still wet". Plants
    /// that dry out faster than the time between round days keep their own days. A plant that
    /// comes up on a round day (<see cref="WateringDue.Gathered"/>) and isn't due yet is returned
    /// only when it comes up on or before the next round day, and isn't a Coming up plant.
    /// </summary>
    /// <param name="timeline">Timeline entries for any subject, for telling when plants were dormant.</param>
    /// <param name="pot">Finds a pot by id, to see whether it waters itself.</param>
    /// <param name="lookAheadDays">
    /// For a look further ahead than Today's: every plant that comes up within this many days, also
    /// one that is put off, which then comes up on the day it comes back. Leave it out for Today.
    /// </param>
    public static IReadOnlyList<WateringDue> Due(
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> logs,
        IEnumerable<TimelineEntry> timeline,
        Func<Guid, Pot?>? pot,
        IEnumerable<GrowLight> lights,
        Places places,
        IReadOnlyList<AwayStretch> stretches,
        Hemisphere hemisphere,
        TimeProvider time,
        PutOffs putOffs,
        IReadOnlyList<Weekday>? roundDays = null,
        int? lookAheadDays = null,
        TodayIndex? index = null,
        IDictionary<int, double?>? seasonFactors = null)
    {
        var idx = index ?? new TodayIndex(logs, timeline);
        var prepared = Prepared.ForDue(plants, idx, pot, lights, places, stretches, time, putOffs, roundDays, seasonFactors);
        return prepared.DueOn(time.Today(), hemisphere, putOffs, roundDays, lookAheadDays);
    }

    private static DateOnly Earliest(Plant plant, DateOnly? lastWatered, DateOnly? maxMoistureDay, PutOffs putOffs)
    {
        var earliest = DateOnly.MinValue;
        if (lastWatered is { } watered)
            earliest = Later(earliest, watered.AddDays(1));
        if (maxMoistureDay is { } read)
            earliest = Later(earliest, read.AddDays(1));
        if (putOffs.HasAnyEnded && putOffs.EndedOn(PutOffs.Water(plant.Id, lastWatered)) is { } ended)
            earliest = Later(earliest, ended);
        return earliest;
    }

    private static DateOnly Later(DateOnly a, DateOnly b) => a > b ? a : b;

    /// <summary>
    /// The guess for one plant, worked out the way Today does it, so the plant's page and Today
    /// say the same. Pass every plant, since the others' pace in this month is part of it.
    /// </summary>
    public static WateringGuess GuessFor(
        Plant plant,
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> logs,
        IEnumerable<TimelineEntry> timeline,
        Func<Guid, Pot?>? pot,
        IEnumerable<GrowLight> lights,
        Places places,
        IReadOnlyList<AwayStretch> stretches,
        Hemisphere hemisphere,
        TimeProvider time)
    {
        var idx = new TodayIndex(logs, timeline);
        var prepared = Prepared.ForAll(plants, idx, pot, lights, places, stretches, time);
        var today = time.Today();
        var factor = prepared.FactorFor(today.Month);
        if (prepared.TryGet(plant.Id, out var state))
            return state.Evaluate(today, hemisphere, factor);

        var isLit = prepared.IsLit(plant.PlaceId);
        return WateringGuess.PreparedPlant.Build(
            plant, idx.CareLogsByPlant[plant.Id], idx.PlantChangesBySubject[plant.Id],
            WateringForms.Of(plant, pot), isLit, stretches, time).Evaluate(today, hemisphere, factor);
    }

    /// <summary>
    /// The guess for each active plant, whether or not it has a reminder, worked out the way
    /// Today does it. For the list on the day back, which looks at pace without reminding.
    /// </summary>
    internal static IReadOnlyDictionary<Guid, WateringGuess> GuessesForAll(
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> logs,
        IEnumerable<TimelineEntry> timeline,
        Func<Guid, Pot?>? pot,
        IEnumerable<GrowLight> lights,
        Places places,
        IReadOnlyList<AwayStretch> stretches,
        Hemisphere hemisphere,
        TimeProvider time)
    {
        var idx = new TodayIndex(logs, timeline);
        var prepared = Prepared.ForAll(plants, idx, pot, lights, places, stretches, time);
        var today = time.Today();
        var factor = prepared.FactorFor(today.Month);
        var result = new Dictionary<Guid, WateringGuess>(prepared.All.Count);
        for (var i = 0; i < prepared.All.Count; i++)
        {
            var state = prepared.All[i];
            result[state.Plant.Id] = state.Evaluate(today, hemisphere, factor);
        }
        return result;
    }

    /// <summary>
    /// The guess for each active plant with the reminder on, worked out the way Today does it.
    /// A plant still learning, or with nothing to check on, has none.
    /// </summary>
    internal static IReadOnlyDictionary<Guid, WateringGuess> GuessesFor(
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> logs,
        IEnumerable<TimelineEntry> timeline,
        Func<Guid, Pot?>? pot,
        IEnumerable<GrowLight> lights,
        Places places,
        IReadOnlyList<AwayStretch> stretches,
        Hemisphere hemisphere,
        TimeProvider time)
    {
        var idx = new TodayIndex(logs, timeline);
        var prepared = Prepared.ForDue(plants, idx, pot, lights, places, stretches, time, putOffs: null, roundDays: null, seasonFactors: null);
        var today = time.Today();
        var factor = prepared.FactorFor(today.Month);
        var guesses = new Dictionary<Guid, WateringGuess>();
        for (var i = 0; i < prepared.ActiveReminders.Count; i++)
        {
            var entry = prepared.ActiveReminders[i];
            var guess = entry.State.Evaluate(today, hemisphere, factor);
            if (guess.Mode != WateringMode.Learning && guess.CheckOn is not null)
                guesses[entry.State.Plant.Id] = guess;
        }
        return guesses;
    }

    /// <summary>
    /// Day-invariant watering data for a collection, built once and reused across every day of a
    /// 30-day feed or a single <see cref="Due"/> call.
    /// </summary>
    internal sealed class Prepared
    {
        internal readonly record struct ReminderEntry(WateringGuess.PreparedPlant State, string? WaterKey, DateOnly EarliestDay);

        private readonly Places places;
        private readonly HashSet<Guid> litPlaceIds;
        private readonly Dictionary<Guid, WateringGuess.PreparedPlant> byId;
        private readonly List<(int Usual, IReadOnlyList<(DateOnly Start, int Days)> Gaps)> unlitGaps;
        private readonly IDictionary<int, double?> seasonFactors;
        private readonly int longestGap;

        private Prepared(
            Places places,
            HashSet<Guid> litPlaceIds,
            List<WateringGuess.PreparedPlant> all,
            Dictionary<Guid, WateringGuess.PreparedPlant> byId,
            List<ReminderEntry> activeReminders,
            List<(int Usual, IReadOnlyList<(DateOnly Start, int Days)> Gaps)> unlitGaps,
            IDictionary<int, double?> seasonFactors,
            int longestGap)
        {
            this.places = places;
            this.litPlaceIds = litPlaceIds;
            All = all;
            this.byId = byId;
            ActiveReminders = activeReminders;
            this.unlitGaps = unlitGaps;
            this.seasonFactors = seasonFactors;
            this.longestGap = longestGap;
        }

        public List<WateringGuess.PreparedPlant> All { get; }
        public List<ReminderEntry> ActiveReminders { get; }

        public bool TryGet(Guid plantId, out WateringGuess.PreparedPlant state) => byId.TryGetValue(plantId, out state!);

        public bool IsLit(Guid? placeId) => IsPlaceLit(placeId, litPlaceIds, places);

        public double? FactorFor(int month) =>
            seasonFactors.TryGetValue(month, out var cached)
                ? cached
                : seasonFactors[month] = WateringSeasonFactor.ForPrepared(unlitGaps, month);

        public static Prepared ForDue(
            IEnumerable<Plant> plants,
            TodayIndex index,
            Func<Guid, Pot?>? pot,
            IEnumerable<GrowLight> lights,
            Places places,
            IReadOnlyList<AwayStretch> stretches,
            TimeProvider time,
            PutOffs? putOffs,
            IReadOnlyList<Weekday>? roundDays,
            IDictionary<int, double?>? seasonFactors) =>
            Build(plants, index, pot, lights, places, stretches, time, putOffs, roundDays, seasonFactors, includeLitWithoutReminder: false);

        public static Prepared ForAll(
            IEnumerable<Plant> plants,
            TodayIndex index,
            Func<Guid, Pot?>? pot,
            IEnumerable<GrowLight> lights,
            Places places,
            IReadOnlyList<AwayStretch> stretches,
            TimeProvider time) =>
            Build(plants, index, pot, lights, places, stretches, time, putOffs: null, roundDays: null, seasonFactors: null, includeLitWithoutReminder: true);

        private static Prepared Build(
            IEnumerable<Plant> plants,
            TodayIndex index,
            Func<Guid, Pot?>? pot,
            IEnumerable<GrowLight> lights,
            Places places,
            IReadOnlyList<AwayStretch> stretches,
            TimeProvider time,
            PutOffs? putOffs,
            IReadOnlyList<Weekday>? roundDays,
            IDictionary<int, double?>? seasonFactors,
            bool includeLitWithoutReminder)
        {
            var litPlaceIds = BuildLitPlaceIds(lights, places);
            var hasRoundDays = roundDays is { Count: > 0 };
            var longestGap = hasRoundDays ? RoundSchedule.LongestGap(roundDays) : 0;

            var all = new List<WateringGuess.PreparedPlant>();
            var byId = new Dictionary<Guid, WateringGuess.PreparedPlant>();
            var activeReminders = new List<ReminderEntry>();
            var unlitGaps = new List<(int Usual, IReadOnlyList<(DateOnly Start, int Days)> Gaps)>();

            foreach (var plant in plants)
            {
                if (plant.IsDeleted || !plant.InCollection)
                    continue;

                var isLit = IsPlaceLit(plant.PlaceId, litPlaceIds, places);
                if (!includeLitWithoutReminder && !plant.WateringReminder && isLit)
                    continue;

                var state = WateringGuess.PreparedPlant.Build(
                    plant,
                    index.CareLogsByPlant[plant.Id],
                    index.PlantChangesBySubject[plant.Id],
                    WateringForms.Of(plant, pot),
                    isLit,
                    stretches,
                    time);

                all.Add(state);
                byId[plant.Id] = state;

                if (!isLit && state.AwakeGaps.Count >= 6)
                    unlitGaps.Add((state.AwakeUsualDays, state.AwakeGaps));

                if (plant.WateringReminder && state.Mode != WateringMode.Learning)
                {
                    var waterKey = putOffs is { HasAny: true } ? PutOffs.Water(plant.Id, state.LastWatered) : null;
                    var earliest = hasRoundDays && putOffs is not null
                        ? Earliest(plant, state.LastWatered, state.MaxMoistureReadingDay, putOffs)
                        : DateOnly.MinValue;
                    activeReminders.Add(new ReminderEntry(state, waterKey, earliest));
                }
            }

            if (activeReminders.Count > 1)
                activeReminders = activeReminders
                    .OrderBy(e => e.State.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase)
                    .ToList();

            return new Prepared(places, litPlaceIds, all, byId, activeReminders, unlitGaps, seasonFactors ?? new Dictionary<int, double?>(), longestGap);
        }

        public IReadOnlyList<WateringDue> DueOn(
            DateOnly today,
            Hemisphere hemisphere,
            PutOffs putOffs,
            IReadOnlyList<Weekday>? roundDays,
            int? lookAheadDays)
        {
            if (ActiveReminders.Count == 0)
                return [];

            var hasRoundDays = roundDays is { Count: > 0 };
            var nextRound = hasRoundDays ? RoundSchedule.Next(roundDays, today) : null;
            var factor = FactorFor(today.Month);
            var comingCutoff = today.AddDays(ComingUpDays);
            var aheadCutoff = lookAheadDays is { } ahead ? today.AddDays(ahead) : DateOnly.MaxValue;

            var due = new List<WateringDue>();
            for (var i = 0; i < ActiveReminders.Count; i++)
            {
                var entry = ActiveReminders[i];
                var waterKey = putOffs.HasAny ? (entry.WaterKey ?? PutOffs.Water(entry.State.Plant.Id, entry.State.LastWatered)) : null;
                if (lookAheadDays is null && waterKey is not null && putOffs.IsPutOff(waterKey, today))
                    continue;

                var guess = entry.State.Evaluate(today, hemisphere, factor);
                if (guess.Mode == WateringMode.Learning || guess.CheckOn is not { } checkOn)
                    continue;

                var showOn = checkOn;
                var gathered = false;
                if (hasRoundDays)
                {
                    gathered = !(guess.UsualDays is { } usual && usual < longestGap);
                    showOn = RoundSchedule.ShowOn(roundDays, checkOn, entry.EarliestDay, guess.UsualDays, longestGap);
                }

                if (lookAheadDays is not null)
                {
                    if (waterKey is not null && putOffs.IsPutOff(waterKey, today))
                        showOn = Later(showOn, putOffs.EndedOn(waterKey)!.Value);
                    if (showOn > aheadCutoff)
                        continue;
                }

                var dueNow = showOn <= today;
                if (lookAheadDays is null && !dueNow && (gathered ? showOn > nextRound : checkOn > comingCutoff))
                    continue;

                due.Add(new WateringDue(entry.State.Plant, guess, dueNow, showOn, gathered));
            }

            if (due.Count <= 1)
                return due;

            // ActiveReminders is already ordered by DisplayName (CurrentCultureIgnoreCase), and LINQ
            // OrderBy/ThenBy is stable, so ties preserve DisplayName order without repeating culture comparisons.
            return [.. due
                .OrderByDescending(d => d.DueNow)
                .ThenBy(d => d.ShowOn)
                .ThenBy(d => d.Guess.CheckOn)];
        }

        internal static HashSet<Guid> BuildLitPlaceIds(IEnumerable<GrowLight> lights, Places places)
        {
            var ids = new HashSet<Guid>();
            foreach (var l in lights)
            {
                if (!l.IsDeleted && places.Find(l.PlaceId) is { } lit)
                    ids.Add(lit.Id);
            }
            return ids;
        }

        internal static bool IsPlaceLit(Guid? placeId, HashSet<Guid> litPlaceIds, Places places)
        {
            if (litPlaceIds.Count == 0 || places.Find(placeId) is not { } place)
                return false;
            if (litPlaceIds.Contains(place.Id))
                return true;
            return places.RoomOf(place.Id)?.Id is { } roomId && litPlaceIds.Contains(roomId);
        }
    }
}
