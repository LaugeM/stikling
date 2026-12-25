using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

/// <summary>
/// Every room and spot, for turning the place something points at into a name and for telling
/// whether it's in a room. Places merged into another are kept, and following one leads to the
/// place it went into.
/// </summary>
public sealed class Places
{
    private readonly Dictionary<Guid, Place> byId;

    public Places(IEnumerable<Place> places)
    {
        byId = [];
        foreach (var place in places)
            byId[place.Id] = place;
    }

    public static Places None { get; } = new([]);

    /// <summary>Every room that isn't deleted, oldest first, so the first of two with the same name stays first.</summary>
    /// <remarks>
    /// A spot whose room was removed on another device counts as a room of its own, so it still
    /// shows up and can be renamed or removed. A deleted room is stripped to its id on the server,
    /// so its name can't be brought back.
    /// </remarks>
    public IEnumerable<Place> Rooms => Live.Where(p => !p.IsSpot || Find(p.RoomId) is null);

    /// <summary>The rooms still in use: every room except the ones left behind in a move house.</summary>
    public IEnumerable<Place> CurrentRooms => Rooms.Where(r => r.LeftOn is null);

    /// <summary>The rooms left behind in a move house, oldest first.</summary>
    public IEnumerable<Place> RoomsFromBeforeMove => Rooms.Where(r => r.LeftOn is not null);

    /// <summary>
    /// True when the place is a room left behind in a move house, or a spot in one. False for no
    /// place and an unknown one.
    /// </summary>
    public bool IsFromBeforeMove(Guid? id) =>
        Find(id) is { } place && (place.LeftOn is not null || (place.IsSpot && Find(place.RoomId)?.LeftOn is not null));

    /// <summary>The spots inside a room, including the ones that came with a room merged into it.</summary>
    public IEnumerable<Place> SpotsIn(Guid roomId) =>
        Live.Where(p => p.IsSpot && Find(p.RoomId)?.Id == roomId);

    // The places nothing else stands in for, which includes the one kept from a merge loop
    private IEnumerable<Place> Live =>
        byId.Values.Where(p => Find(p.Id) == p).OrderBy(p => p.CreatedAt).ThenBy(p => p.Id);

    /// <summary>
    /// The place with this id, or the one it was merged into. Null for no id, an unknown one,
    /// and a place that was deleted without being merged.
    /// </summary>
    /// <remarks>
    /// Two devices can merge the same two places in opposite directions, so after a sync each is
    /// deleted and points at the other. The oldest place in such a loop is the one kept, which
    /// every device works out the same way.
    /// </remarks>
    public Place? Find(Guid? id)
    {
        if (id is not { } current || !byId.TryGetValue(current, out var place))
            return null;
        if (!place.IsDeleted)
            return place;

        var path = new List<Place> { place };
        id = place.MergedIntoId;
        while (id is { } next)
        {
            if (!byId.TryGetValue(next, out place))
                return null;
            if (!place.IsDeleted)
                return place;

            var seen = path.IndexOf(place);
            if (seen >= 0)
                return path[seen..].OrderBy(p => p.CreatedAt).ThenBy(p => p.Id).First();

            path.Add(place);
            id = place.MergedIntoId;
        }
        return null;
    }

    /// <summary>The room a place is in: the place itself for a room, the room around it for a spot.</summary>
    public Place? RoomOf(Guid? id) =>
        Find(id) is not { } place ? null
        : place.IsSpot && Find(place.RoomId) is { } room ? room
        : place;

    /// <summary>"Living room", or "Living room / On top of the PC" for a spot. Null when there's no place.</summary>
    public string? NameOf(Guid? id) =>
        Find(id) is not { } place ? null
        : place.IsSpot ? RoomName.Combine(Find(place.RoomId)?.Name, place.Name)
        : place.Name;

    /// <summary>
    /// True when the place, or the room around it, is marked as outdoors. False for no place and
    /// an unknown one.
    /// </summary>
    public bool IsOutdoors(Guid? id) =>
        Find(id) is { } place && (place.Outdoors || (place.IsSpot && Find(place.RoomId)?.Outdoors == true));

    /// <summary>True when the place, or the room around it, is marked as frost free.</summary>
    public bool IsFrostFree(Guid? id) =>
        Find(id) is { } place && (place.FrostFree || (place.IsSpot && Find(place.RoomId)?.FrostFree == true));

    /// <summary>The outdoors rooms and spots that aren't frost free.</summary>
    public IEnumerable<Place> InFrost => Live.Where(p => IsOutdoors(p.Id) && !IsFrostFree(p.Id));

    /// <summary>True when the place is the given one, or a spot inside it.</summary>
    public bool IsIn(Guid? placeId, Guid? scopeId)
    {
        if (Find(placeId) is not { } place || Find(scopeId) is not { } scope)
            return false;

        return place.Id == scope.Id || (place.IsSpot && Find(place.RoomId)?.Id == scope.Id);
    }

    /// <summary>
    /// Every id that counts as being in the place: the place, the spots inside it when it's a room,
    /// and whatever was merged into those.
    /// </summary>
    public IReadOnlySet<Guid> IdsIn(Guid? id) => byId.Keys.Where(k => IsIn(k, id)).ToHashSet();

    /// <summary>
    /// The names a place still in use goes by or went by, and the place each leads to, for reading a name written
    /// down earlier. The names as they are now come first, then the names of what was merged. A place that was
    /// deleted without being merged has none.
    /// </summary>
    public IEnumerable<(string Name, Guid PlaceId)> NamesEverUsed()
    {
        var ordered = byId.Values.Where(p => Find(p.Id) is not null).OrderBy(p => p.CreatedAt).ThenBy(p => p.Id).ToList();

        var current = ordered
            .Where(p => Find(p.Id) == p)
            .Select(p => (Name: NameOf(p.Id), PlaceId: p.Id));

        var earlier = ordered
            .Select(p => (
                Name: p.IsSpot ? RoomName.Combine(byId.GetValueOrDefault(p.RoomId!.Value)?.Name, p.Name) : RoomName.Clean(p.Name),
                PlaceId: Find(p.Id)!.Id));

        foreach (var (name, id) in current.Concat(earlier))
            if (name is not null)
                yield return (name, id);
    }

    /// <summary>A room by its name, ignoring case and spacing. The oldest wins if two share it.</summary>
    /// <remarks>Rooms left behind in a move house never match, so a new room with the name is made instead.</remarks>
    public Place? RoomNamed(string? name) => CurrentRooms.FirstOrDefault(r => RoomName.Same(r.Name, name));

    /// <summary>A spot inside the room by its name.</summary>
    public Place? SpotNamed(Guid roomId, string? name) => SpotsIn(roomId).FirstOrDefault(s => RoomName.Same(s.Name, name));

    /// <summary>A place written out as "Living room" or "Living room / On top of the PC", if it exists.</summary>
    public Place? Named(string? place)
    {
        var (roomName, spotName) = RoomName.Split(place);
        if (RoomNamed(roomName) is not { } room)
            return null;
        return spotName is null ? room : SpotNamed(room.Id, spotName);
    }
}
