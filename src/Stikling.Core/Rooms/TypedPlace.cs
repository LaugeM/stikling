using Stikling.Core.Edits;

namespace Stikling.Core.Rooms;

/// <summary>
/// The room box of a form. Left as it was, the record keeps the place it had, also when that one was given another
/// name while the form was open. A new room or spot is only stored when the record is, so nothing is left behind
/// when the form stops to ask.
/// </summary>
/// <param name="text">What the box says when the form opens.</param>
/// <param name="placeId">The place the record has then.</param>
public sealed class TypedPlace(RoomService rooms, string? text, Guid? placeId)
{
    private PlaceChoice? choice;
    private string? typed;
    private Guid? typedId;
    private Guid? stored;

    /// <summary>The place for what the box says now, without storing anything.</summary>
    public async Task<Guid?> FindAsync(string? now)
    {
        if (placeId is not null && now == text)
            return placeId;
        choice = await rooms.FindPlaceAsync(now, placeId, choice);
        (typed, typedId, stored) = (now, choice.New.Count > 0 ? choice.PlaceId : null, null);
        return choice.PlaceId;
    }

    /// <summary>A question can be about a room that isn't stored yet.</summary>
    public void NameIn(RecordEdit? edit)
    {
        if (edit is not null && typedId is { } id)
            edit.NewNames[id] = typed!.Trim();
    }

    /// <summary>The place the record about to be written gets. A new one is stored now, unless sync brought one with the name.</summary>
    public async Task<Guid?> StoreAsync(Guid? id)
    {
        if (id is null || id != typedId)
            return id;
        // Also when the record is written again after a write that was turned down
        if (stored is null)
        {
            var found = await rooms.FindPlaceAsync(typed, placeId, choice);
            await rooms.AddAsync(found);
            stored = found.PlaceId;
        }
        return stored;
    }
}
