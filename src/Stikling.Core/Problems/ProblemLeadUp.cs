using Stikling.Core.Models;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Problems;

public enum LeadUpKind { History, Fed, PestNearby, Reading }

/// <summary>
/// One thing that happened to a plant in the days before a problem started. Exactly one of the
/// properties is set, the one for <see cref="Kind"/>.
/// </summary>
public sealed record LeadUpItem(DateOnly Day, LeadUpKind Kind)
{
    public TimelineEntry? Entry { get; init; }     // History
    public CareLog? Care { get; init; }            // Fed
    public PestCase? PestCase { get; init; }       // PestNearby

    /// <summary>PestNearby: the first other plant in the case that stands in the same room.</summary>
    public Plant? NearbyPlant { get; init; }

    public PlaceReading? Reading { get; init; }    // Reading
}

/// <summary>
/// What happened to a plant in the days before a problem started, worked out when the problem's
/// page opens. Nothing is stored for this: the items are the history lines, care log entries, pest
/// cases and readings the app already has. The list states facts only, never what caused the problem.
/// </summary>
public static class ProblemLeadUp
{
    /// <summary>How far back the list goes: the 30 days up to and including the day the problem started.</summary>
    public const int Days = 30;

    /// <summary>
    /// What happened to the plant from <see cref="Days"/> days before the problem started up to and
    /// including its start day, oldest first. Deleted records are left out, and so are notes, photos
    /// and the history events that are not plain changes. The plant's current place is used for
    /// nearby plants and readings; where it stood earlier is not worked out.
    /// </summary>
    public static IReadOnlyList<LeadUpItem> Of(
        Problem problem, Plant plant,
        IEnumerable<TimelineEntry> timeline, IEnumerable<CareLog> care,
        IEnumerable<PestCase> pestCases, IEnumerable<Plant> plants,
        Places places, IEnumerable<PlaceReading> readings,
        Func<DateTimeOffset, DateOnly> localDay)
    {
        var start = problem.StartedOn;
        var windowStart = start.AddDays(-Days);
        bool InWindow(DateOnly day) => day >= windowStart && day <= start;

        var items = new List<(LeadUpItem Item, DateTimeOffset At)>();

        // The plant's history: what it was created with, and the plain changes (moves, repots, a new
        // medium or light, a household move, a pest found). Notes, photos and the other events stay out.
        foreach (var entry in timeline)
        {
            if (entry.IsDeleted || entry.SubjectType != SubjectType.Plant || entry.SubjectId != plant.Id)
                continue;
            var day = localDay(entry.OccurredAt);
            if (!InWindow(day))
                continue;
            var counts = entry.Kind == TimelineKind.Created
                || entry.Kind == TimelineKind.Change
                    && TimelineEvents.Of(entry) is null or TimelineEvent.MovedHouse or TimelineEvent.Pest;
            // A pest treatment or check with photos is a Pest line too, but it isn't a change to the plant
            if (!counts || entry.PestTreatmentId is not null)
                continue;
            items.Add((new LeadUpItem(day, LeadUpKind.History) { Entry = entry }, entry.OccurredAt));
        }

        // Feeds. Watering and the rest stay in the care log only, and repots, flushes and prunes
        // already wrote a change line above, so they are not counted twice.
        foreach (var log in care)
        {
            if (log.IsDeleted || log.PlantId != plant.Id || !InWindow(log.OccurredOn))
                continue;
            if (log.Kind == CareKind.Fertilised || log.Kind == CareKind.ToppedUp && log.Products.Count > 0)
                items.Add((new LeadUpItem(log.OccurredOn, LeadUpKind.Fed) { Care = log }, log.CreatedAt));
        }

        // Pest cases on another plant in the same room, while the case overlaps the window
        if (places.RoomOf(plant.PlaceId) is { } myRoom)
        {
            foreach (var pestCase in pestCases)
            {
                if (pestCase.IsDeleted || pestCase.StartedOn > start
                    || pestCase.ResolvedOn is { } resolved && resolved < windowStart)
                    continue;
                var nearby = NearbyPlantOf(pestCase, plant, plants, places, myRoom.Id);
                if (nearby is null)
                    continue;
                // The day it really started, also when that was before the window
                items.Add((new LeadUpItem(pestCase.StartedOn, LeadUpKind.PestNearby) { PestCase = pestCase, NearbyPlant = nearby }, pestCase.CreatedAt));
            }
        }

        // The readings of the plant's place, or of its room when the place is a spot without any
        if (plant.PlaceId is { } placeId)
        {
            // A spot falls back to its room only when it has no readings of its own at all, as elsewhere
            var own = PlaceReadingService.OwnReadings(places, readings, placeId).ToList();
            if (own.Count == 0 && places.Find(placeId) is { IsSpot: true } && places.RoomOf(placeId) is { } room)
                own = [.. PlaceReadingService.OwnReadings(places, readings, room.Id)];
            own = [.. own.Where(r => InWindow(r.Day))];
            foreach (var reading in own)
                items.Add((new LeadUpItem(reading.Day, LeadUpKind.Reading) { Reading = reading }, reading.CreatedAt));
        }

        return items
            .OrderBy(i => i.Item.Day)
            .ThenBy(i => (int)i.Item.Kind)
            .ThenBy(i => i.At)
            .Select(i => i.Item)
            .ToList();
    }

    // The first plant of the case, in the order it was found on the plants and then the ones it covers,
    // that stands in the same room as this plant
    private static Plant? NearbyPlantOf(PestCase pestCase, Plant plant, IEnumerable<Plant> plants, Places places, Guid roomId)
    {
        foreach (var id in pestCase.FoundOnPlantIds.Concat(pestCase.PlantIds))
        {
            if (id == plant.Id)
                continue;
            var other = plants.FirstOrDefault(p => p.Id == id && !p.IsDeleted);
            if (other is not null && places.RoomOf(other.PlaceId)?.Id == roomId)
                return other;
        }
        return null;
    }
}
