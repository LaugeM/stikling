using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Today;

/// <summary>The room the daily round suggests, and how many plants and propagations are in it.</summary>
public sealed record DailyRoundSuggestion(Place Room, int Plants, int Propagations);

/// <summary>
/// The daily round: one room a day on Today, the one whose plants and propagations have gone
/// longest without anything logged on them.
/// </summary>
public static class DailyRound
{
    /// <summary>
    /// The room to suggest today, or null when the round is put off for the day, or no room has
    /// anything in it, or when round days are set and today isn't one. Only days before today count as activity, so the suggestion stays the same
    /// all day, also while the plants in the room are being gone over. A room nobody has logged
    /// anything in counts as the longest waiting, and the room's name decides between two equals.
    /// </summary>
    /// <param name="lastTimelineActivity">
    /// The newest moment per plant or propagation of a note, photos, or a look over, from before
    /// today (<see cref="Timeline.ITimelineRepository.GetLastActivityBeforeAsync"/>).
    /// </param>
    public static DailyRoundSuggestion? Suggest(
        Places places,
        IEnumerable<Plant> plants,
        IEnumerable<Propagation> propagations,
        IEnumerable<CareLog> logs,
        IReadOnlyDictionary<Guid, DateTimeOffset> lastTimelineActivity,
        PutOffs putOffs,
        TimeProvider time,
        IReadOnlyList<Weekday>? roundDays = null)
    {
        var today = time.Today();
        if (putOffs.IsPutOff(PutOffs.DailyRound, today))
            return null;
        // With round days set, the round is only on those days
        if (roundDays is { Count: > 0 } && !RoundSchedule.IsRoundDay(roundDays, today))
            return null;

        var activePlants = new List<Plant>();
        var roomOfPlant = new Dictionary<Guid, Guid>();
        var plantCount = new Dictionary<Guid, int>();
        foreach (var p in plants)
        {
            if (p.IsDeleted || !p.InCollection)
                continue;
            activePlants.Add(p);
            if (places.RoomOf(p.PlaceId)?.Id is { } roomId)
            {
                roomOfPlant[p.Id] = roomId;
                plantCount[roomId] = plantCount.GetValueOrDefault(roomId) + 1;
            }
        }

        var propagationCount = new Dictionary<Guid, int>();
        var roomOfPropagation = new List<(Guid Id, Guid RoomId)>();
        foreach (var p in propagations)
        {
            if (p.IsDeleted || !p.IsActive)
                continue;
            if (places.RoomOf(p.PlaceId)?.Id is { } roomId)
            {
                propagationCount[roomId] = propagationCount.GetValueOrDefault(roomId) + 1;
                roomOfPropagation.Add((p.Id, roomId));
            }
        }

        // The latest day before today anything was logged, by room
        var last = new Dictionary<Guid, DateOnly>();
        void Seen(Guid roomId, DateOnly day)
        {
            if (day >= today)
                return;
            if (!last.TryGetValue(roomId, out var seen) || day > seen)
                last[roomId] = day;
        }

        foreach (var log in logs)
        {
            if (!log.IsDeleted && roomOfPlant.TryGetValue(log.PlantId, out var room))
                Seen(room, log.OccurredOn);
        }
        foreach (var (plantId, roomId) in roomOfPlant)
        {
            if (lastTimelineActivity.TryGetValue(plantId, out var moment))
                Seen(roomId, time.LocalDay(moment));
        }
        for (var i = 0; i < roomOfPropagation.Count; i++)
        {
            var (propId, roomId) = roomOfPropagation[i];
            if (lastTimelineActivity.TryGetValue(propId, out var moment))
                Seen(roomId, time.LocalDay(moment));
        }

        Place? best = null;
        var bestDay = DateOnly.MaxValue;
        foreach (var r in places.CurrentRooms)
        {
            if ((plantCount.GetValueOrDefault(r.Id) + propagationCount.GetValueOrDefault(r.Id)) == 0
                || putOffs.IsPutOff(PutOffs.Round(r.Id), today))
                continue;

            var day = last.TryGetValue(r.Id, out var seen) ? seen : DateOnly.MinValue;
            if (best is null
                || day < bestDay
                || (day == bestDay && StringComparer.CurrentCultureIgnoreCase.Compare(r.Name, best.Name) < 0))
            {
                best = r;
                bestDay = day;
            }
        }

        return best is not null
            ? new DailyRoundSuggestion(best, plantCount.GetValueOrDefault(best.Id), propagationCount.GetValueOrDefault(best.Id))
            : null;
    }

    /// <summary>How many of the plants due for a check on watering now are in the room, for the line on Today.</summary>
    public static int DueIn(Guid roomId, IEnumerable<WateringDue> due, Places places) =>
        due.Count(d => d.DueNow && places.RoomOf(d.Plant.PlaceId)?.Id == roomId);

    internal sealed class Prepared
    {
        private readonly DateOnly feedStart;
        private readonly List<(Place Room, int Plants, int Propagations, DateOnly MaxBeforeStart, DateOnly[]? FromStart)> rooms;

        private Prepared(DateOnly feedStart, List<(Place Room, int Plants, int Propagations, DateOnly MaxBeforeStart, DateOnly[]? FromStart)> rooms)
        {
            this.feedStart = feedStart;
            this.rooms = rooms;
        }

        public static Prepared Build(
            Places places,
            IReadOnlyList<Plant> activePlants,
            IReadOnlyList<Propagation> activePropagations,
            IEnumerable<CareLog> logs,
            IReadOnlyDictionary<Guid, DateTimeOffset> lastTimelineActivity,
            TimeProvider time,
            DateOnly feedStart)
        {
            var roomOfPlant = new Dictionary<Guid, Guid>(activePlants.Count);
            var plantCount = new Dictionary<Guid, int>();
            for (var i = 0; i < activePlants.Count; i++)
            {
                var p = activePlants[i];
                if (places.RoomOf(p.PlaceId)?.Id is { } roomId)
                {
                    roomOfPlant[p.Id] = roomId;
                    plantCount[roomId] = plantCount.GetValueOrDefault(roomId) + 1;
                }
            }

            var propagationCount = new Dictionary<Guid, int>();
            var roomOfPropagation = new List<(Guid Id, Guid RoomId)>();
            for (var i = 0; i < activePropagations.Count; i++)
            {
                var p = activePropagations[i];
                if (places.RoomOf(p.PlaceId)?.Id is { } roomId)
                {
                    propagationCount[roomId] = propagationCount.GetValueOrDefault(roomId) + 1;
                    roomOfPropagation.Add((p.Id, roomId));
                }
            }

            var maxBefore = new Dictionary<Guid, DateOnly>();
            Dictionary<Guid, HashSet<DateOnly>>? fromStart = null;

            void Seen(Guid roomId, DateOnly day)
            {
                if (day < feedStart)
                {
                    if (!maxBefore.TryGetValue(roomId, out var seen) || day > seen)
                        maxBefore[roomId] = day;
                }
                else
                {
                    fromStart ??= [];
                    if (!fromStart.TryGetValue(roomId, out var set))
                        fromStart[roomId] = set = [];
                    set.Add(day);
                }
            }

            foreach (var log in logs)
            {
                if (!log.IsDeleted && roomOfPlant.TryGetValue(log.PlantId, out var roomId))
                    Seen(roomId, log.OccurredOn);
            }

            foreach (var (plantId, roomId) in roomOfPlant)
            {
                if (lastTimelineActivity.TryGetValue(plantId, out var moment))
                    Seen(roomId, time.LocalDay(moment));
            }
            for (var i = 0; i < roomOfPropagation.Count; i++)
            {
                var (propId, roomId) = roomOfPropagation[i];
                if (lastTimelineActivity.TryGetValue(propId, out var moment))
                    Seen(roomId, time.LocalDay(moment));
            }

            var rooms = new List<(Place, int, int, DateOnly, DateOnly[]?)>();
            foreach (var r in places.CurrentRooms)
            {
                var pc = plantCount.GetValueOrDefault(r.Id);
                var prc = propagationCount.GetValueOrDefault(r.Id);
                if (pc + prc == 0)
                    continue;
                var before = maxBefore.GetValueOrDefault(r.Id, DateOnly.MinValue);
                DateOnly[]? extra = null;
                if (fromStart is not null && fromStart.TryGetValue(r.Id, out var set))
                    extra = [.. set];
                rooms.Add((r, pc, prc, before, extra));
            }
            return new(feedStart, rooms);
        }

        public DailyRoundSuggestion? Suggest(DateOnly today, PutOffs putOffs, IReadOnlyList<Weekday>? roundDays)
        {
            if (putOffs.IsPutOff(PutOffs.DailyRound, today))
                return null;
            if (roundDays is { Count: > 0 } && !RoundSchedule.IsRoundDay(roundDays, today))
                return null;
            if (rooms.Count == 0)
                return null;

            Place? bestRoom = null;
            int bestPlants = 0, bestPropagations = 0;
            var bestDay = DateOnly.MaxValue;

            for (var i = 0; i < rooms.Count; i++)
            {
                var (room, pc, prc, maxBefore, extra) = rooms[i];
                if (putOffs.IsPutOff(PutOffs.Round(room.Id), today))
                    continue;

                var lastDay = maxBefore;
                if (extra is not null)
                {
                    for (var j = 0; j < extra.Length; j++)
                    {
                        var d = extra[j];
                        if (d < today && d > lastDay)
                            lastDay = d;
                    }
                }

                if (bestRoom is null
                    || lastDay < bestDay
                    || (lastDay == bestDay && StringComparer.CurrentCultureIgnoreCase.Compare(room.Name, bestRoom.Name) < 0))
                {
                    bestRoom = room;
                    bestPlants = pc;
                    bestPropagations = prc;
                    bestDay = lastDay;
                }
            }

            return bestRoom is null ? null : new DailyRoundSuggestion(bestRoom, bestPlants, bestPropagations);
        }
    }
}
