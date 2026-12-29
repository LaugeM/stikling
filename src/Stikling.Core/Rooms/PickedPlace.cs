namespace Stikling.Core.Rooms;

/// <summary>A choice of existing room/spot chips, or the text the person actually typed.
/// Names describe chips but never stand in for their ids.</summary>
public readonly record struct PickedPlace(string? Text, Guid? RoomId = null, Guid? SpotId = null)
{
    public static PickedPlace At(Places places, Guid? id) =>
        places.Find(id) is not { } place ? default
        : new(places.NameOf(place.Id), places.RoomOf(place.Id)?.Id, place.IsSpot ? place.Id : null);

    public async Task<Guid?> ResolveAsync(RoomService rooms)
    {
        if (RoomId is null && SpotId is null)
            return await rooms.PlaceIdAsync(Text);
        var places = await rooms.GetPlacesAsync();
        if (SpotId is { } spotId)
            return places.Find(spotId)?.Id;
        if (places.Find(RoomId) is not { } room)
            return null;
        return RoomName.SpotOf(Text) is not { } typedSpot
            ? room.Id : (await rooms.AddPlaceAsync(typedSpot, room.Id)).Place.Id;
    }
}
