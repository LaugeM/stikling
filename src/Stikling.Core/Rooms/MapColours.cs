using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Readings;

namespace Stikling.Core.Rooms;

/// <summary>When it was last watered, in groups: under a week, under two, longer, or not logged.</summary>
public enum WaterGroup { Week, TwoWeeks, Longer, NotLogged }

/// <summary>
/// When a plant or cutting was last watered, the same days for every plant. Nothing about the
/// plant's own pace is read, so two plants watered the same day always land in the same group.
/// </summary>
/// <param name="Days">Days since it was last watered. Null when it counts as not logged.</param>
/// <param name="Group">The group of those days.</param>
/// <param name="ChangedWater">For a cutting, the newest was a water change rather than a watering.</param>
public sealed record LastWatered(int? Days, WaterGroup Group, bool ChangedWater);

/// <summary>Last watered, from what is logged only.</summary>
public static class MapWater
{
    private static readonly LastWatered NotLogged = new(null, WaterGroup.NotLogged, false);

    /// <summary>
    /// Each item's last watering, by its id. A plant's is its newest watered or topped up care log,
    /// the same rule as <see cref="Care.CareSummary.LastWater"/>, unless the plant counts as not logged:
    /// nothing logged, the newest before it started counting, or a not logged stretch since then.
    /// A cutting's is its newest watering or water change.
    /// </summary>
    public static IReadOnlyDictionary<Guid, LastWatered> For(
        IEnumerable<MapItem> items,
        IEnumerable<CareLog> logs,
        IEnumerable<PropagationCareLog> cuttingLogs,
        DateOnly today)
    {
        // The logs are read in one pass into a lookup by plant, so LastWater isn't called once per plant
        var lastWater = new Dictionary<Guid, CareLog>();
        foreach (var log in logs)
        {
            if (log.IsDeleted || log.Kind is not (CareKind.Watered or CareKind.ToppedUp))
                continue;
            if (!lastWater.TryGetValue(log.PlantId, out var seen)
                || log.OccurredOn > seen.OccurredOn
                || (log.OccurredOn == seen.OccurredOn && log.CreatedAt > seen.CreatedAt))
                lastWater[log.PlantId] = log;
        }

        var lastCutting = new Dictionary<Guid, PropagationCareLog>();
        foreach (var log in cuttingLogs)
        {
            if (log.IsDeleted || log.Kind is not (PropagationCareKind.Watered or PropagationCareKind.ChangedWater))
                continue;
            if (!lastCutting.TryGetValue(log.PropagationId, out var seen)
                || log.OccurredOn > seen.OccurredOn
                || (log.OccurredOn == seen.OccurredOn && log.CreatedAt > seen.CreatedAt))
                lastCutting[log.PropagationId] = log;
        }

        var result = new Dictionary<Guid, LastWatered>();
        foreach (var item in items)
        {
            if (item.Plant is { } plant)
            {
                result[item.Id] =
                    !lastWater.TryGetValue(plant.Id, out var log)
                        || (plant.WateringSince is { } since && log.OccurredOn < since)
                        || NotLoggedStretch.AnyCrosses(plant, log.OccurredOn, today)
                    ? NotLogged
                    : Of(DaysSince(log.OccurredOn, today), changedWater: false);
            }
            else if (item.Propagation is { } cutting)
            {
                result[item.Id] = !lastCutting.TryGetValue(cutting.Id, out var log)
                    ? NotLogged
                    : Of(DaysSince(log.OccurredOn, today), log.Kind == PropagationCareKind.ChangedWater);
            }
        }
        return result;
    }

    // A log dated after today counts as 0 days
    private static int DaysSince(DateOnly then, DateOnly today) => Math.Max(0, today.DayNumber - then.DayNumber);

    private static LastWatered Of(int days, bool changedWater) => new(
        days,
        days <= 6 ? WaterGroup.Week : days <= 13 ? WaterGroup.TwoWeeks : WaterGroup.Longer,
        changedWater);
}

/// <summary>What a place's light is, from the newest reading typed in for exactly that place.</summary>
/// <param name="PlaceId">The room or spot.</param>
/// <param name="Lux">The newest light reading typed in for exactly this place.</param>
/// <param name="Level">Its group, from <see cref="LightGuess.For"/>.</param>
/// <param name="On">The day that reading was taken.</param>
/// <param name="Lamps">The grow lights over this place.</param>
public sealed record PlaceLight(Guid PlaceId, int? Lux, LightLevel? Level, DateOnly? On, IReadOnlyList<GrowLight> Lamps);

/// <summary>Light at each place, from readings and grow lights only.</summary>
public static class MapLight
{
    /// <summary>
    /// Each place's light, by its id. The reading is the place's own newest one with a lux value,
    /// never the room's for a spot. The level is what that lux guesses. The lamps are the ones over
    /// the place or its room.
    /// </summary>
    /// <param name="placeIds">The room's id and its spots' ids.</param>
    public static IReadOnlyDictionary<Guid, PlaceLight> For(
        IEnumerable<Guid> placeIds,
        IEnumerable<PlaceReading> readings,
        IEnumerable<GrowLight> lights,
        Places places)
    {
        var all = readings.ToList();
        var result = new Dictionary<Guid, PlaceLight>();
        foreach (var id in placeIds)
        {
            var newest = PlaceReadingService.Newest(
                PlaceReadingService.OwnReadings(places, all, id).Where(r => r.Lux is not null)).FirstOrDefault();
            result[id] = new PlaceLight(
                id,
                newest?.Lux,
                newest?.Lux is { } lux ? LightGuess.For(lux) : null,
                newest?.Day,
                GrowLights.Lighting(id, lights, places));
        }
        return result;
    }
}

/// <summary>What the pests colour marks on one thing.</summary>
public enum PestMark { None, InCase, Checked, ToCheck, Seen }

/// <summary>What the pests colour marks on one plant or cutting.</summary>
/// <param name="Mark">The first mark that fits.</param>
/// <param name="LastChecked">When a plant was last looked over, when it counts as checked.</param>
/// <param name="Cases">The open cases behind the mark: the ones seen on it, or for ToCheck and Checked the ones seen on a neighbour.</param>
public sealed record ItemPests(PestMark Mark, DateOnly? LastChecked, IReadOnlyList<PestCase> Cases);

/// <summary>What the pests colour marks in a room.</summary>
/// <param name="Items">Each plant and cutting, by id.</param>
/// <param name="OpenCases">The open cases that give any item a mark, or that cover the room.</param>
/// <param name="Unmarked">Open cases for the room or for everywhere with nothing seen in the room. They draw nothing; the page names them.</param>
public sealed record PestsInRoom(
    IReadOnlyDictionary<Guid, ItemPests> Items, IReadOnlyList<PestCase> OpenCases, IReadOnlyList<PestCase> Unmarked);

/// <summary>Pest marks, from the open cases and what is logged on them.</summary>
public static class MapPests
{
    /// <summary>
    /// Each item's mark, by its id, the first that fits: seen on it, to check because the pest was seen
    /// on the same spot, checked recently, in a case on picked plants, or nothing. Only open cases count.
    /// </summary>
    public static PestsInRoom For(
        IEnumerable<MapItem> items,
        IEnumerable<PestCase> cases,
        IEnumerable<PestTreatment> treatments,
        Places places,
        DateOnly today)
    {
        var open = cases.Where(c => !c.IsDeleted && c.IsOpen).ToList();
        var list = items.Where(Here).ToList();
        var result = new Dictionary<Guid, ItemPests>();
        var lit = new List<PestCase>();

        void Lit(PestCase item)
        {
            if (!lit.Contains(item))
                lit.Add(item);
        }

        // Seen: the plant is one the case has found the pest on. On a case of picked plants where
        // that isn't known, every plant of the case counts as seen
        var seenCases = new Dictionary<Guid, IReadOnlyList<PestCase>>();
        foreach (var item in list)
        {
            if (item.Plant is not { } plant)
                continue;
            var found = open
                .Where(c => c.FoundOnPlantIds.Contains(plant.Id)
                    || (c.Scope == PestScope.PickedPlants && c.FoundOnPlantIds.Count == 0 && c.PlantIds.Contains(plant.Id)))
                .ToList();
            if (found.Count > 0)
            {
                result[item.Id] = new ItemPests(PestMark.Seen, null, found);
                seenCases[plant.Id] = found;
                foreach (var c in found)
                    Lit(c);
            }
        }

        // The spots a seen plant stands on, so the others there are to check. Only a spot counts,
        // not the room itself and not no place
        Guid? SpotOf(MapItem item) => places.Find(item.PlaceId) is { IsSpot: true } at ? at.Id : null;
        var seenSpots = list
            .Where(i => seenCases.ContainsKey(i.Id))
            .Select(i => SpotOf(i))
            .OfType<Guid>()
            .ToHashSet();

        foreach (var item in list)
        {
            if (result.ContainsKey(item.Id))
                continue;

            // Only plants are to check: a cutting can't be looked over for pests, so it would stay to check
            if (item.Plant is not null && SpotOf(item) is { } spot && seenSpots.Contains(spot))
            {
                // To check because the pest was seen on a neighbour on the same spot, unless the
                // plant was looked over since the case started and within the check week
                IReadOnlyList<PestCase> neighbours = [.. list
                    .Where(i => i.Id != item.Id && seenCases.TryGetValue(i.Id, out var found) && SpotOf(i) == spot)
                    .SelectMany(i => seenCases[i.Id])
                    .Distinct()];
                var mark = PestMark.ToCheck;
                DateOnly? lastChecked = null;
                if (item.Plant is { } plant
                    && PestService.LastChecked(plant, cases, treatments, places) is { } day
                    && day <= today
                    && day >= today.AddDays(-(PestService.CheckEveryDays - 1))
                    && neighbours.All(c => day >= Started(c)))
                {
                    mark = PestMark.Checked;
                    lastChecked = day;
                }
                result[item.Id] = new ItemPests(mark, lastChecked, neighbours);
                foreach (var c in neighbours)
                    Lit(c);
            }
            else if (item.Plant is { } plant)
            {
                // In a case on picked plants that has the pest on another plant, so this one is
                // covered by it. A case for a room or for everywhere never gives this
                var inCase = open
                    .Where(c => c.Scope == PestScope.PickedPlants && c.FoundOnPlantIds.Count > 0
                        && PestService.Covers(c, plant, places))
                    .ToList();
                result[item.Id] = new ItemPests(
                    inCase.Count > 0 ? PestMark.InCase : PestMark.None, null, inCase);
                foreach (var c in inCase)
                    Lit(c);
            }
            else
            {
                result[item.Id] = new ItemPests(PestMark.None, null, []);
            }
        }

        // The open cases that lit anything, or that cover the room the items stand in
        var rooms = list.Select(i => places.RoomOf(i.PlaceId)?.Id).OfType<Guid>().ToHashSet();
        var inRoom = list.Where(i => i.Plant is not null).Select(i => i.Id).ToHashSet();
        bool CoversRoom(PestCase c) =>
            c.Scope == PestScope.Everywhere
            || (c.Scope == PestScope.Room && places.Find(c.PlaceId) is { } at && rooms.Contains(at.Id));

        var openCases = open.Where(c => lit.Contains(c) || CoversRoom(c)).ToList();
        var unmarked = open
            .Where(c => CoversRoom(c) && c.Scope != PestScope.PickedPlants
                && !c.FoundOnPlantIds.Any(id => inRoom.Contains(id)))
            .ToList();

        return new PestsInRoom(result, openCases, unmarked);

        // The day a case counts from: when it started, or when it last went back to treating
        static DateOnly Started(PestCase c) =>
            c.TreatingAgainOn is { } again && again > c.StartedOn ? again : c.StartedOn;
    }

    private static bool Here(MapItem item) => item.Subject switch
    {
        Plant plant => !plant.IsDeleted && plant.InCollection,
        Propagation cutting => !cutting.IsDeleted && cutting.IsActive,
        _ => false
    };
}
