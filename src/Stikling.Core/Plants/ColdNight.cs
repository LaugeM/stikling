using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Plants;

public enum ColdNightGroupKind
{
    Outdoors,
    Room,
    NoPlace
}

/// <summary>The plants that mind a cold night in one place. <see cref="Room"/> is set for a room group only.</summary>
public sealed record ColdNightGroup(ColdNightGroupKind Kind, Place? Room, IReadOnlyList<Plant> Plants);

/// <summary>Which plants take less cold than a night will bring. Nothing is saved or fetched.</summary>
public static class ColdNight
{
    /// <summary>
    /// The plants in the collection whose lowest temperature is above the night's, grouped: outdoors
    /// first, then each room by name (a spot counts under its room), then the ones with no place. In a
    /// group the plant that takes the least cold comes first.
    /// </summary>
    public static IReadOnlyList<ColdNightGroup> Mind(IEnumerable<Plant> plants, Places places, decimal nightC)
    {
        var minding = plants
            .Where(p => !p.IsDeleted && p.InCollection && p.LowestTemperature > nightC)
            .ToList();

        List<Plant> Sorted(IEnumerable<Plant> list) => [.. list
            .OrderByDescending(p => p.LowestTemperature)
            .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];

        var groups = new List<ColdNightGroup>();
        var outdoors = minding.Where(p => places.IsOutdoors(p.PlaceId)).ToList();
        if (outdoors.Count > 0)
            groups.Add(new(ColdNightGroupKind.Outdoors, null, Sorted(outdoors)));

        var indoors = minding.Except(outdoors).ToList();
        var inRooms = indoors.Select(p => (Plant: p, Room: places.RoomOf(p.PlaceId))).ToList();

        foreach (var room in inRooms.Where(x => x.Room is not null)
                     .GroupBy(x => x.Room!.Id)
                     .Select(g => (Room: g.First().Room!, Plants: g.Select(x => x.Plant)))
                     .OrderBy(g => g.Room.Name, StringComparer.CurrentCultureIgnoreCase))
            groups.Add(new(ColdNightGroupKind.Room, room.Room, Sorted(room.Plants)));

        var none = inRooms.Where(x => x.Room is null).Select(x => x.Plant).ToList();
        if (none.Count > 0)
            groups.Add(new(ColdNightGroupKind.NoPlace, null, Sorted(none)));

        return groups;
    }

    /// <summary>How many plants in the collection have no lowest temperature, so they can't be checked.</summary>
    public static int Unknown(IEnumerable<Plant> plants) =>
        plants.Count(p => !p.IsDeleted && p.InCollection && p.LowestTemperature is null);

    /// <summary>Whether any plant in the collection has a lowest temperature.</summary>
    public static bool AnyKnown(IEnumerable<Plant> plants) =>
        plants.Any(p => !p.IsDeleted && p.InCollection && p.LowestTemperature is not null);
}
