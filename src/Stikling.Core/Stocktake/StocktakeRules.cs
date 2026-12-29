using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Stocktake;

/// <summary>The place and the answer a person actually saw, not their names or a mutable record.</summary>
public readonly record struct StocktakeCard(Guid? Place, Guid? Room, Guid? AnswerId, DateOnly? Day, StocktakeAnswer? Answer)
{
    public static StocktakeCard For(Plant plant, Places places, StocktakeEntry? entry) =>
        new(places.Find(plant.PlaceId)?.Id ?? plant.PlaceId, places.RoomOf(plant.PlaceId)?.Id, entry?.Id, entry?.On, entry?.Answer);
}

/// <summary>One plant in a room walk: the plant, its spot when it has one, and today's answer if it has one.</summary>
public sealed record StocktakePlantRow(Plant Plant, string? SpotName, StocktakeEntry? CurrentAnswer, StocktakeCard Card);

/// <summary>One room in a stocktake, with its plants and how far the room is checked.</summary>
public sealed class StocktakeRoom
{
    public StocktakeRoom(Guid? roomId, string? roomName, IReadOnlyList<StocktakePlantRow> plants)
    {
        RoomId = roomId;
        RoomName = roomName;
        Plants = plants;
    }

    /// <summary>The room's id, or null for the plants with no room.</summary>
    public Guid? RoomId { get; }

    /// <summary>The room's name, or null for the plants with no room.</summary>
    public string? RoomName { get; }

    public IReadOnlyList<StocktakePlantRow> Plants { get; }

    public int CheckedCount => Plants.Count(p => p.CurrentAnswer is { Answer: not null });

    public int HereCount => Plants.Count(p => p.CurrentAnswer?.Answer is StocktakeAnswer.Here);

    public int NotFoundCount => Plants.Count(p => p.CurrentAnswer?.Answer is StocktakeAnswer.NotFound);

    public int LabelLostCount => Plants.Count(p => p.CurrentAnswer?.Answer is StocktakeAnswer.LabelLost);

    public bool IsDone => Plants.Count > 0 && CheckedCount == Plants.Count;
}

/// <summary>One row in the results: the plant, where it is, and the day it was marked when there is one.</summary>
public sealed record StocktakeSummaryRow(Plant Plant, string? Location, DateOnly? MarkedOn, StocktakeCard Card);

/// <summary>The stocktake's results: the counts, and the plants to look at afterwards.</summary>
public sealed class StocktakeSummary
{
    public int TotalPlants { get; init; }

    public int HereCount { get; init; }

    public int NotFoundCount { get; init; }

    public int LabelLostCount { get; init; }

    public int UncheckedCount { get; init; }

    public IReadOnlyList<StocktakeSummaryRow> NotFound { get; init; } = [];

    public IReadOnlyList<StocktakeSummaryRow> LabelLost { get; init; } = [];

    public IReadOnlyList<StocktakeSummaryRow> NoPhoto { get; init; } = [];
}

/// <summary>
/// The stocktake's rules, kept apart from the records so they can be tested on their own: what
/// counts as the current answer, how the rooms are walked, what the results gather and when
/// the stocktake season is.
/// </summary>
public static class StocktakeRules
{
    /// <summary>How far back an answer still counts as this stocktake's.</summary>
    public const int RecentDays = 30;

    /// <summary>
    /// Each plant's latest answer in the current stocktake: the newest non-deleted entry with an
    /// answer within the last <see cref="RecentDays"/> days, latest day first, then the one saved
    /// last, then the id, so two devices marking the same plant on the same day agree.
    /// </summary>
    public static Dictionary<Guid, StocktakeEntry> LatestAnswers(IEnumerable<StocktakeEntry> entries, DateOnly today)
    {
        var from = today.AddDays(-RecentDays);
        var latest = new Dictionary<Guid, StocktakeEntry>();
        foreach (var entry in entries)
        {
            if (entry.IsDeleted || entry.Answer is null || entry.On < from || entry.On > today)
                continue;
            if (!latest.TryGetValue(entry.PlantId, out var seen)
                || entry.On > seen.On
                || (entry.On == seen.On && entry.UpdatedAt > seen.UpdatedAt)
                || (entry.On == seen.On && entry.UpdatedAt == seen.UpdatedAt && entry.Id.CompareTo(seen.Id) > 0))
                latest[entry.PlantId] = entry;
        }
        return latest;
    }

    /// <summary>
    /// The last day the plant was seen: the latest answer of Here or Label lost over all time.
    /// Can't find it doesn't count, since the plant wasn't seen. Null when it was never seen.
    /// </summary>
    public static DateOnly? LastSeen(IEnumerable<StocktakeEntry> entries, Guid plantId) =>
        entries
            .Where(e => !e.IsDeleted && e.PlantId == plantId && e.Answer is StocktakeAnswer.Here or StocktakeAnswer.LabelLost)
            .Select(e => (DateOnly?)e.On)
            .Max();

    /// <summary>
    /// The rooms to walk, with every in-collection plant in one of them: the rooms still in use
    /// first, then the rooms left behind in a move house that still hold plants, then the plants
    /// with no room. Inside a room, the plants on the room itself come first, then by spot name,
    /// then by plant name.
    /// </summary>
    public static IReadOnlyList<StocktakeRoom> BuildRooms(
        IEnumerable<Plant> plants, Places places, IReadOnlyDictionary<Guid, StocktakeEntry> currentAnswers)
    {
        var byRoom = new Dictionary<Guid, List<Plant>>();
        List<Plant>? noRoom = null;
        foreach (var plant in plants.Where(p => !p.IsDeleted && p.InCollection))
        {
            if (places.RoomOf(plant.PlaceId)?.Id is { } roomId)
            {
                if (!byRoom.TryGetValue(roomId, out var inRoom))
                    byRoom[roomId] = inRoom = [];
                inRoom.Add(plant);
            }
            else
            {
                noRoom ??= [];
                noRoom.Add(plant);
            }
        }

        var rooms = new List<StocktakeRoom>();
        foreach (var room in places.CurrentRooms.Concat(places.RoomsFromBeforeMove))
        {
            if (byRoom.GetValueOrDefault(room.Id) is { } inRoom)
                rooms.Add(new StocktakeRoom(room.Id, room.Name, Rows(inRoom, places, currentAnswers)));
        }
        if (noRoom is not null)
            rooms.Add(new StocktakeRoom(null, null, Rows(noRoom, places, currentAnswers)));
        return rooms;
    }

    private static IReadOnlyList<StocktakePlantRow> Rows(
        IEnumerable<Plant> plants, Places places, IReadOnlyDictionary<Guid, StocktakeEntry> currentAnswers) =>
        [.. plants
            .Select(p => new StocktakePlantRow(
                p,
                places.Find(p.PlaceId) is { IsSpot: true } spot ? spot.Name : null,
                currentAnswers.GetValueOrDefault(p.Id), StocktakeCard.For(p, places, currentAnswers.GetValueOrDefault(p.Id))))
            .OrderBy(r => r.SpotName is null ? 0 : 1)
            .ThenBy(r => r.SpotName, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(r => r.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase)];

    /// <summary>
    /// The results after a walk: the counts, the plants marked Can't find it or Label lost in the
    /// current stocktake, and the in-collection plants with no photo of their own.
    /// </summary>
    public static StocktakeSummary BuildSummary(
        IEnumerable<Plant> plants,
        Places places,
        IEnumerable<Photo> plantPhotos,
        IReadOnlyDictionary<Guid, StocktakeEntry> currentAnswers)
    {
        var live = plants.Where(p => !p.IsDeleted && p.InCollection).ToList();
        var withAnswer = live.Where(p => currentAnswers.GetValueOrDefault(p.Id) is { Answer: not null }).ToList();

        var photosOf = plantPhotos
            .Where(p => !p.IsDeleted && !p.IsReference && p.SubjectType == SubjectType.Plant)
            .GroupBy(p => p.SubjectId)
            .ToDictionary(g => g.Key, g => g.First());

        List<StocktakeSummaryRow> Marked(StocktakeAnswer answer) =>
            [.. withAnswer
                .Where(p => currentAnswers[p.Id].Answer == answer)
                .Select(p => new StocktakeSummaryRow(p, places.NameOf(p.PlaceId), currentAnswers[p.Id].On, StocktakeCard.For(p, places, currentAnswers[p.Id])))
                .OrderBy(r => r.Location, StringComparer.CurrentCultureIgnoreCase)
                .ThenBy(r => r.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase)];

        return new StocktakeSummary
        {
            TotalPlants = live.Count,
            HereCount = withAnswer.Count(p => currentAnswers[p.Id].Answer is StocktakeAnswer.Here),
            NotFoundCount = withAnswer.Count(p => currentAnswers[p.Id].Answer is StocktakeAnswer.NotFound),
            LabelLostCount = withAnswer.Count(p => currentAnswers[p.Id].Answer is StocktakeAnswer.LabelLost),
            UncheckedCount = live.Count - withAnswer.Count,
            NotFound = Marked(StocktakeAnswer.NotFound),
            LabelLost = Marked(StocktakeAnswer.LabelLost),
            NoPhoto = [.. live
                .Where(p => !photosOf.ContainsKey(p.Id))
                .Select(p => new StocktakeSummaryRow(p, places.NameOf(p.PlaceId), null, StocktakeCard.For(p, places, currentAnswers.GetValueOrDefault(p.Id))))
                .OrderBy(r => r.Location, StringComparer.CurrentCultureIgnoreCase)
                .ThenBy(r => r.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase)],
        };
    }

    /// <summary>Stocktake season is March and September.</summary>
    public static bool IsSeasonMonth(DateOnly day) => day.Month is 3 or 9;

    /// <summary>How many in-collection plants still need checking in the current stocktake.</summary>
    public static int RemainingForSeason(IEnumerable<Plant> plants, IEnumerable<StocktakeEntry> entries, DateOnly day)
    {
        var from = day.AddDays(-RecentDays);
        var checkedIds = entries
            .Where(e => !e.IsDeleted && e.Answer is not null && e.On >= from && e.On <= day)
            .Select(e => e.PlantId)
            .ToHashSet();
        return plants.Count(p => !p.IsDeleted && p.InCollection && !checkedIds.Contains(p.Id));
    }

    /// <summary>The first day after this stocktake's month: 1 April or 1 October.</summary>
    public static DateOnly NextSeason(DateOnly day) => new DateOnly(day.Year, day.Month, 1).AddMonths(1);
}
