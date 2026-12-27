using Strings = Stikling.Core.Resources;
using Stikling.Core.Edits;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Rooms;

/// <summary>A move of a plant or cutting to another place, as it was made, for taking it back.</summary>
/// <param name="Type">What was moved.</param>
/// <param name="Id">Its id.</param>
/// <param name="Name">Its name, for messages.</param>
/// <param name="From">Where it was. Null when it had no place.</param>
/// <param name="To">Where it went.</param>
/// <param name="EntryId">The history entry the move wrote, for taking it back. Null when there is none.</param>
/// <param name="CameInside">True when a plant moved in from outdoors.</param>
/// <param name="HistoryError">Why the history line failed after the save. Null when it didn't.</param>
public sealed record PlaceMove(
    SubjectType Type, Guid Id, string Name, Guid? From, Guid To, Guid? EntryId, bool CameInside, string? HistoryError);

/// <summary>
/// Moving a plant or a cutting by tapping where it goes, the same way as the Plants list's bulk
/// move, and taking the move back. The move is saved at once, with the usual history line.
/// </summary>
public sealed class PlaceMoves(
    IPlaceRepository places, IPlantRepository plants, IPropagationRepository propagations,
    ITimelineRepository timeline, PlantService plantService, PropagationService propagationService,
    GrowLightService lights)
{
    /// <summary>
    /// Moves it to the place, with the history line the app's other moves write. Null when it is
    /// already there, gone, or no longer in the collection. Throws when the place is gone, or in a
    /// room left behind in a move house.
    /// </summary>
    public async Task<PlaceMove?> MoveAsync(SubjectType type, Guid id, Guid to, Func<Enum, string> label)
    {
        var all = await places.GetPlacesAsync();

        if (type == SubjectType.Plant)
        {
            if (await plants.GetAsync(id) is not { IsDeleted: false, InCollection: true } plant)
                return null;
            var target = Target(to, all);
            if (all.Find(plant.PlaceId)?.Id == target.Id)
                return null;

            var before = plant.Copy();
            // Worked out before the move changes where it is
            var cameInside = !plant.InQuarantine && PlantService.CameInside(plant.PlaceId, target.Id, all);

            try
            {
                Guid? entryId = null;
                var lampLines = await lights.MoveLinesAsync();
                await RecordChanges.ChangeAsync(plant, plants.GetWithDeletedAsync, async (was, after) =>
                {
                    before = was;
                    entryId = await plantService.UpdateAsync(was, after, label, placeName: placeId => all.NameOf(placeId), lampLines: lampLines);
                }, p =>
                {
                    p.PlaceId = target.Id;
                    return true;
                });
                return new PlaceMove(SubjectType.Plant, id, before.DisplayName, before.PlaceId, target.Id, entryId, cameInside, null);
            }
            catch (PartlySavedException e)
            {
                return new PlaceMove(SubjectType.Plant, id, before.DisplayName, before.PlaceId, target.Id, null, cameInside, e.Message);
            }
        }

        if (await propagations.GetAsync(id) is not { IsDeleted: false, IsActive: true } propagation)
            return null;
        var toPlace = Target(to, all);
        if (all.Find(propagation.PlaceId)?.Id == toPlace.Id)
            return null;

        var was = propagation.Copy();

        try
        {
            Guid? entryId = null;
            var lampLines = await lights.MoveLinesAsync();
            await RecordChanges.ChangeAsync(propagation, propagations.GetWithDeletedAsync, async (before, after) =>
            {
                was = before;
                entryId = await propagationService.UpdateAsync(before, after, label, placeId => all.NameOf(placeId), lampLines);
            }, p =>
            {
                p.PlaceId = toPlace.Id;
                return true;
            });
            return new PlaceMove(SubjectType.Propagation, id, was.ListName, was.PlaceId, toPlace.Id, entryId, false, null);
        }
        catch (PartlySavedException e)
        {
            return new PlaceMove(SubjectType.Propagation, id, was.ListName, was.PlaceId, toPlace.Id, null, false, e.Message);
        }
    }

    /// <summary>
    /// Puts it back where the move took it from, without a second history line, and takes the
    /// move's line off the history. False when it has been moved again since, or the place it came
    /// from is gone or in a room left behind.
    /// </summary>
    public async Task<bool> UndoAsync(PlaceMove move)
    {
        var all = await places.GetPlacesAsync();

        if (move.Type == SubjectType.Plant)
        {
            if (await plants.GetAsync(move.Id) is not { IsDeleted: false } plant
                || all.Find(plant.PlaceId)?.Id != move.To
                || !CanGoBack(move.From, all))
                return false;
            // The place as it is now, in case it was merged into another since
            var back = all.Find(move.From)?.Id;
            await plants.ChangeAsync(plant, p =>
            {
                p.PlaceId = back;
                return true;
            });
        }
        else
        {
            if (await propagations.GetAsync(move.Id) is not { IsDeleted: false } propagation
                || all.Find(propagation.PlaceId)?.Id != move.To
                || !CanGoBack(move.From, all))
                return false;
            // The place as it is now, in case it was merged into another since
            var back = all.Find(move.From)?.Id;
            await propagations.ChangeAsync(propagation, p =>
            {
                p.PlaceId = back;
                return true;
            });
        }

        if (move.EntryId is { } entryId)
            await timeline.DeleteAsync(entryId);
        return true;
    }

    private static Place Target(Guid to, Places all)
    {
        if (all.Find(to) is not { } target)
            throw new InvalidOperationException(Strings.Shared.RoomGone);
        if (all.RoomOf(target.Id) is { LeftOn: not null })
            throw new InvalidOperationException(Strings.Moving.ErrPlaceFromBefore);
        return target;
    }

    private static bool CanGoBack(Guid? from, Places all) =>
        from is null
        || (all.Find(from) is { } place && all.RoomOf(place.Id) is not { LeftOn: not null });
}
