using System.Text.Json;
using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Rooms;

/// <summary>What a rename touched, for the message afterwards.</summary>
/// <param name="Merged">True when the new name was already in use, so two places became one.</param>
public sealed record RoomRename(string Name, int Plants, int Propagations, bool Merged)
{
    public int Total => Plants + Propagations;
}

/// <summary>The room or spot a form's text came to.</summary>
/// <param name="New">The rooms and spots there were none of, the room first. They are not stored until <see cref="RoomService.AddAsync"/>.</param>
public sealed record PlaceChoice(Guid? PlaceId, IReadOnlyList<Place> New);

/// <summary>
/// Rooms and spots: finding or making the one a form typed in, and renaming. Renaming onto a
/// name that already exists merges the two, which is how duplicates like "Stue" and
/// "Living room" get sorted out.
/// </summary>
public sealed class RoomService(
    IPlaceRepository places, IPlantRepository plants, IPropagationRepository propagations, IPotRepository? pots = null)
{
    // A number too big to hold is read as infinity, which can't be written without this
    private static readonly JsonSerializerOptions MapJson = new(JsonSerializerDefaults.Web)
    {
        NumberHandling = JsonNumberHandling.AllowNamedFloatingPointLiterals
    };

    /// <summary>Every room in use, with the spots inside it, including the ones with nothing in them.</summary>
    public async Task<IReadOnlyList<Room>> GetAllAsync() =>
        Room.List(await places.GetPlacesAsync(), await plants.GetForLightHistoryAsync(), await propagations.GetForLightHistoryAsync());

    /// <summary>The rooms left behind in a move house, with their spots.</summary>
    public async Task<IReadOnlyList<Room>> GetBeforeMoveAsync() =>
        Room.List(await places.GetPlacesAsync(), await plants.GetForLightHistoryAsync(), await propagations.GetForLightHistoryAsync(), fromBeforeMove: true);

    public Task<Places> GetPlacesAsync() => places.GetPlacesAsync();

    /// <summary>
    /// The place written as "Living room" or "Living room / On top of the PC", made if it doesn't
    /// exist yet. Null when nothing was written.
    /// </summary>
    /// <param name="current">The place it is in now. When that is a place from before a move house and the text still names it, it stays there.</param>
    public async Task<Guid?> PlaceIdAsync(string? place, Guid? current = null)
    {
        var choice = await FindPlaceAsync(place, current);
        await AddAsync(choice);
        return choice.PlaceId;
    }

    /// <summary>
    /// The same as <see cref="PlaceIdAsync"/> without storing anything, for a form that may still be left. What there
    /// is none of yet comes in <see cref="PlaceChoice.New"/>.
    /// </summary>
    /// <param name="earlier">What this gave the last time, so the same names keep the ids they got.</param>
    public async Task<PlaceChoice> FindPlaceAsync(string? place, Guid? current = null, PlaceChoice? earlier = null)
    {
        var (roomName, spotName) = RoomName.Split(place);
        if (roomName is null)
            return new PlaceChoice(null, []);

        var all = await places.GetPlacesAsync();
        if (current is not null && all.IsFromBeforeMove(current) && all.Find(current) is { } kept
            && RoomName.Same(all.NameOf(kept.Id), place))
            return new PlaceChoice(kept.Id, []);

        var added = new List<Place>();
        Place Add(string name, Guid? roomId)
        {
            var made = earlier?.New.FirstOrDefault(p => p.RoomId == roomId && RoomName.Same(p.Name, name))
                ?? new Place { Name = name, RoomId = roomId };
            added.Add(made);
            return made;
        }

        var room = all.RoomNamed(roomName) ?? Add(roomName, null);
        var found = spotName is null ? room : all.SpotNamed(room.Id, spotName) ?? Add(spotName, room.Id);
        return new PlaceChoice(found.Id, added);
    }

    /// <summary>Stores the rooms and spots that <see cref="FindPlaceAsync"/> found no others for.</summary>
    public async Task AddAsync(PlaceChoice choice)
    {
        foreach (var place in choice.New)
            await AddAsync(place);
    }

    /// <summary>
    /// Adds a room, or a spot in the room with this id. When the name is already taken there, the
    /// one that was there is returned instead, with <c>Existed</c> set.
    /// </summary>
    /// <remarks>The room is found by id, so a spot goes where it was asked for even when two rooms share a name after a sync.</remarks>
    public async Task<(Place Place, bool Existed)> AddPlaceAsync(string? name, Guid? roomId = null)
    {
        // Validate turns down a room with a / in it, and a name that is nothing but slashes
        var added = new Place { Name = RoomName.Clean(name) ?? "", RoomId = roomId };
        if (added.Validate().FirstOrDefault() is { } error)
            throw new ArgumentException(error, nameof(name));

        var all = await places.GetPlacesAsync();
        Place? existing;
        if (roomId is { } id)
        {
            if (all.Find(id) is not { } room)
                throw new ArgumentException(Strings.Shared.RoomGone, nameof(roomId));
            added.RoomId = room.Id;
            existing = all.SpotNamed(room.Id, added.Name);
        }
        else
            existing = all.RoomNamed(added.Name);

        return existing is not null ? (existing, true) : (await AddAsync(added), false);
    }

    /// <summary>
    /// Renames a room or a spot. Only the place itself changes, so whatever is in it, and the
    /// spots inside a room, go along without being touched.
    /// </summary>
    public async Task<RoomRename> RenameAsync(Guid id, string? name)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        var renamed = new Place { Name = RoomName.Clean(name) ?? "", RoomId = place.RoomId };
        if (renamed.Validate().FirstOrDefault() is { } error)
            throw new ArgumentException(error, nameof(name));

        var plantCount = (await plants.GetAllAsync()).Count(p => all.IsIn(p.PlaceId, place.Id));
        var propagationCount = (await propagations.GetAllAsync()).Count(p => all.IsIn(p.PlaceId, place.Id));

        var existing = TwinOf(all, place, renamed);

        if (existing is null || existing.Id == place.Id)
        {
            place.Name = renamed.Name;
            await places.SaveAsync(place);
            return new RoomRename(place.Name, plantCount, propagationCount, Merged: false);
        }

        // A spot in both rooms becomes one spot too. The others follow the room they were in.
        if (!place.IsSpot)
        {
            foreach (var spot in all.SpotsIn(place.Id).ToList())
            {
                if (all.SpotNamed(existing.Id, spot.Name) is { } twin)
                    await MergeAsync(spot, twin);
            }
        }

        await MergeAsync(place, existing);
        return new RoomRename(existing.Name, plantCount, propagationCount, Merged: true);
    }

    /// <summary>
    /// The place a rename of this one to that name would merge into, or null when the name is free or
    /// is the place's own. The question before a rename, since putting two places together can't be
    /// undone. Null too when the place isn't there or the name can't be used.
    /// </summary>
    public async Task<Place?> MergesWithAsync(Guid id, string? name)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            return null;

        var renamed = new Place { Name = RoomName.Clean(name) ?? "", RoomId = place.RoomId };
        if (renamed.Validate().FirstOrDefault() is not null)
            return null;

        var existing = TwinOf(all, place, renamed);
        return existing is null || existing.Id == place.Id ? null : existing;
    }

    /// <summary>
    /// The other place that already has the name: a room with it, or a spot with it in the same room.
    /// A spot whose room was deleted on another device has no room to look for a twin in, so it has none.
    /// </summary>
    private static Place? TwinOf(Places all, Place place, Place renamed) =>
        !place.IsSpot ? all.RoomNamed(renamed.Name)
        : all.RoomOf(place.Id) is { } room ? all.SpotNamed(room.Id, renamed.Name)
        : null;

    /// <summary>Marks a room or spot as outdoors, or as indoors again.</summary>
    public async Task SetOutdoorsAsync(Guid id, bool on)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        if (place.Outdoors == on)
            return;
        place.Outdoors = on;
        await places.SaveAsync(place);
    }

    /// <summary>Marks an outdoors room or spot as frost free, or not.</summary>
    public async Task SetFrostFreeAsync(Guid id, bool on)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        if (place.FrostFree == on)
            return;
        place.FrostFree = on;
        await places.SaveAsync(place);
    }

    /// <summary>
    /// Removes a room or spot with nothing in it. A room goes together with its empty spots. Anything
    /// still in it, or in a spot of the room, makes this throw.
    /// </summary>
    /// <remarks>
    /// A plant another device moves into the place at the same time can end up pointing at a
    /// removed place. That shows as no location, the same as a place deleted on another device.
    /// A spot another device adds to a removed room at the same time shows as a room of its own
    /// (see <see cref="Places.Rooms"/>).
    /// </remarks>
    public async Task RemoveAsync(Guid id)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        var held = (await plants.GetAllAsync()).Count(p => !p.IsDeleted && all.IsIn(p.PlaceId, place.Id))
            + (await propagations.GetAllAsync()).Count(p => !p.IsDeleted && all.IsIn(p.PlaceId, place.Id));
        if (held > 0)
            throw new InvalidOperationException(F(Strings.Shared.PlaceNotEmpty, place.Name));

        if (!place.IsSpot)
        {
            foreach (var spot in all.SpotsIn(place.Id).ToList())
                await places.DeleteAsync(spot.Id);
        }

        await places.DeleteAsync(place.Id);
    }

    /// <summary>
    /// Saves the name or the note typed for a room or spot, or stops to ask when it was changed or deleted
    /// elsewhere. When it was merged into another one meanwhile, what was typed goes to that one. A name that
    /// another place has already is for <see cref="RenameAsync"/>, which puts the two together.
    /// </summary>
    /// <param name="edit">The place as the form opened it.</param>
    public Task<EditOutcome> SaveAsync(Place draft, RecordEdit<Place> edit)
    {
        Tidy(draft);
        if (!edit.HasTyped(draft) && !edit.IsAsking && !edit.IsBroughtBack)
            return Task.FromResult(EditOutcome.Done);
        return edit.SaveAsync(draft, ReadAsync, (_, record) => places.SaveAsync(record), p => p.Validate());
    }

    /// <summary>What saving does to a place by itself.</summary>
    public static void Tidy(Place place)
    {
        place.Name = RoomName.Clean(place.Name) ?? "";
        place.Notes = Clean(place.Notes);
    }

    // A merged place is followed to where it went
    private async Task<Place?> ReadAsync(Guid id) =>
        (await places.GetPlacesAsync()).Find(id) is { } live ? live : await places.GetWithDeletedAsync(id);

    /// <summary>Sets the directions the windows of a room or spot face. An empty list clears them. Throws when the place isn't there.</summary>
    public async Task SetWindowsAsync(Guid id, IEnumerable<WindowDirection> windows)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        var set = windows.Distinct().Order().ToList();
        var now = set.Count == 0 ? null : set;
        if ((place.Windows ?? []).Order().SequenceEqual(set))
            return;
        place.Windows = now;
        await places.SaveAsync(place);
    }

    /// <summary>Saves the three answers of the light check. A null answer clears it. Throws when the place isn't there.</summary>
    public async Task SetLightCheckAsync(Guid id, SunHours? sun, WindowDistance? distance, Shade? shade)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(id));

        if (place.SunHours == sun && place.FromWindow == distance && place.InTheWay == shade)
            return;
        place.SunHours = sun;
        place.FromWindow = distance;
        place.InTheWay = shade;
        await places.SaveAsync(place);
    }

    /// <summary>
    /// Sets the order plants and propagations are visited in when going round a room. Null goes back to
    /// the usual order. Only a room has one, so a spot throws.
    /// </summary>
    public async Task SetRoundOrderAsync(Guid roomId, IReadOnlyList<Guid>? order)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(roomId) is not { IsSpot: false } room)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(roomId));

        List<Guid>? kept = order is { Count: > 0 } ? [.. order.Distinct()] : null;
        if ((room.RoundOrder ?? []).SequenceEqual(kept ?? []))
            return;
        room.RoundOrder = kept;
        await places.SaveAsync(room);
    }

    /// <summary>
    /// What a room or spot's own page shows: the place, what stands in it (and, for a room, in its
    /// spots) and its spots. Null when the place isn't there. The id of a merged place gives the
    /// place it went into.
    /// </summary>
    public async Task<RoomPageView?> GetPageAsync(Guid id)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place)
            return null;

        // A spot whose room was removed on another device is shown as a room of its own
        var room = place.IsSpot ? all.Find(place.RoomId) : null;

        // Plants no longer in the collection and finished propagations aren't listed, the same as
        // in the Plants and Propagations lists
        string? SpotNameOf(Guid? placeId) =>
            room is null && all.Find(placeId) is { } at && at.Id != place.Id ? at.Name : null;

        var here = (await plants.GetAllAsync())
            .Where(p => !p.IsDeleted && p.InCollection && all.IsIn(p.PlaceId, place.Id))
            .Select(p => new RoomPagePlant(p, SpotNameOf(p.PlaceId)))
            .OrderBy(p => p.SpotName is not null).ThenBy(p => p.SpotName, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(p => p.Plant.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
        var cuttings = (await propagations.GetAllAsync())
            .Where(p => !p.IsDeleted && p.IsActive && all.IsIn(p.PlaceId, place.Id))
            .Select(p => new RoomPagePropagation(p, SpotNameOf(p.PlaceId)))
            .OrderBy(p => p.SpotName is not null).ThenBy(p => p.SpotName, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(p => p.Propagation.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

        var spots = room is not null ? []
            : all.SpotsIn(place.Id)
                .Select(s => new RoomSpot(s.Id, s.Name, all.NameOf(s.Id)!,
                    here.Count(p => all.Find(p.Plant.PlaceId)?.Id == s.Id),
                    cuttings.Count(p => all.Find(p.Propagation.PlaceId)?.Id == s.Id)))
                .OrderBy(s => s.Name, StringComparer.CurrentCultureIgnoreCase)
                .ToList();

        return new RoomPageView(place, all.NameOf(place.Id) ?? place.Name, room, room?.Outdoors == true, spots, here, cuttings);
    }

    /// <summary>
    /// What the map of a room needs. The id of a spot leads to its room, and the id of a merged place to
    /// where it went. Null when the place isn't there.
    /// </summary>
    public async Task<RoomMapData?> GetMapAsync(Guid id)
    {
        var all = await places.GetPlacesAsync();
        if (all.Find(id) is not { } place || all.RoomOf(id) is not { } room)
            return null;

        // The same plants as on the room's page, and the active cuttings too
        var herePlants = (await plants.GetAllAsync())
            .Where(p => !p.IsDeleted && p.InCollection && all.RoomOf(p.PlaceId)?.Id == room.Id)
            .ToList();
        var hereCuttings = (await propagations.GetAllAsync())
            .Where(p => !p.IsDeleted && p.IsActive && all.RoomOf(p.PlaceId)?.Id == room.Id)
            .ToList();
        var containers = pots is null ? new ContainerList([]) : await pots.GetContainersAsync();
        var items = herePlants.Select(MapItem.Of)
            .Concat(hereCuttings.Select(p => MapItem.Of(p, containers)))
            .ToList();
        // A spot whose room was removed on another device is a room of its own, so it's no spot here
        return new RoomMapData(room, place.Id == room.Id ? null : place, RoomMap.Build(room, all, items), all, items);
    }

    /// <summary>
    /// Saves how the room and its spots are drawn on its map, by their ids. Only the ones that changed are
    /// saved, and an id that isn't the room or a spot in it any more is skipped. Throws when the room isn't
    /// there, or was left behind in a move house.
    /// </summary>
    /// <param name="startedFrom">
    /// The maps as they were when arranging began. A place that wasn't changed here, but was on another
    /// device meanwhile, is left as it is stored.
    /// </param>
    public async Task SaveMapAsync(
        Guid roomId, IReadOnlyDictionary<Guid, PlaceMap> maps, IReadOnlyDictionary<Guid, MapAtStart>? startedFrom = null)
    {
        // Read fresh, so nothing else about a place goes back to how it was when arranging began
        var all = await places.GetPlacesAsync();
        if (all.RoomOf(roomId) is not { LeftOn: null } room)
            throw new ArgumentException(Strings.Shared.RoomGone, nameof(roomId));

        foreach (var (id, map) in maps)
        {
            if (all.Find(id) is not { } place || place.Id != id || all.RoomOf(id)?.Id != room.Id)
                continue;

            if (startedFrom?.GetValueOrDefault(id) is { } start && SameMap(start.Drawn, map)
                && !SameMap(start.Stored ?? new PlaceMap(), place.Map ?? new PlaceMap()))
                continue;

            var tidied = map.Copy();
            if (id == room.Id)
                RoomMap.TidyRoom(tidied);
            else
                RoomMap.Tidy(tidied);

            // This version never changes what a newer version added, so it is taken as stored now, also when
            // it reached this device after arranging began
            tidied.ExtensionData = place.Map?.ExtensionData is { Count: > 0 } stored ? new(stored) : null;

            // Where the room is in the home is arranged on the map of the home, not here
            PutInHome(tidied, place.Map);

            if (SameMap(place.Map ?? new PlaceMap(), tidied))
                continue;
            place.Map = tidied;
            await places.SaveAsync(place);
        }
    }

    /// <summary>What the map of the home needs.</summary>
    public async Task<HomeScene> GetHomeAsync() =>
        HomeMap.Build(
            await places.GetPlacesAsync(), await plants.GetAllAsync(), await propagations.GetAllAsync(),
            containers: pots is null ? null : await pots.GetContainersAsync());

    /// <summary>
    /// Saves where the rooms are on the map of the home. Only the ones that changed are saved, and a room
    /// that is gone, merged into another or left behind in a move house is skipped.
    /// </summary>
    /// <param name="started">Where the rooms were when arranging began. A room that wasn't moved here is only
    /// saved when it still has no place of its own, so a place another device gave it since is kept.</param>
    public async Task SaveHomeAsync(IReadOnlyList<HomePlace> home, IReadOnlyList<HomePlace>? started = null)
    {
        // Read fresh, so nothing else about a room goes back to how it was when arranging began
        var rooms = (await places.GetPlacesAsync()).CurrentRooms.ToDictionary(r => r.Id);
        var before = started?.ToDictionary(p => p.RoomId);
        foreach (var at in home)
        {
            if (!rooms.TryGetValue(at.RoomId, out var room))
                continue;
            if (before is not null && before.TryGetValue(at.RoomId, out var was) && was == at
                && room.Map is { HomeRow: not null, HomeColumn: not null })
                continue;

            var map = room.Map?.Copy() ?? new PlaceMap();
            (map.HomeRow, map.HomeColumn, map.HomeTurn) = (at.Row, at.Column, at.Turn);
            HomeMap.Tidy(map);

            if (room.Map is { } stored
                && (stored.HomeRow, stored.HomeColumn, stored.HomeTurn ?? 0) == (map.HomeRow, map.HomeColumn, map.HomeTurn ?? 0))
                continue;
            room.Map = map;
            await places.SaveAsync(room);
        }
    }

    /// <summary>Gives a map the place in the home that another one has. All of it, so it is never half of each.</summary>
    private static void PutInHome(PlaceMap map, PlaceMap? from) =>
        (map.HomeRow, map.HomeColumn, map.HomeTurn) = (from?.HomeRow, from?.HomeColumn, from?.HomeTurn);

    private async Task MergeAsync(Place from, Place into)
    {
        // The place that stays keeps its note and takes the other one's when it has none, or gets
        // both, so nothing a person wrote is lost
        var notes = (into.Notes, from.Notes) switch
        {
            (null or "", var other) => other,
            (var kept, null or "") => kept,
            // The same note on both, as after merging twice, is kept once
            var (kept, other) when kept.Trim() == other.Trim() => kept,
            var (kept, other) => kept + "\n\n" + other
        };
        var changed = notes != into.Notes;
        into.Notes = notes;

        // Windows and light check answers the place that stays has none of are taken from the other one
        if (into.Windows is not { Count: > 0 } && from.Windows is { Count: > 0 })
        {
            into.Windows = from.Windows;
            changed = true;
        }
        if (into.SunHours is null && into.FromWindow is null && into.InTheWay is null
            && (from.SunHours is not null || from.FromWindow is not null || from.InTheWay is not null))
        {
            (into.SunHours, into.FromWindow, into.InTheWay) = (from.SunHours, from.FromWindow, from.InTheWay);
            changed = true;
        }

        // The place that stays keeps its place in the home, and takes the other one's when it has none
        var home = into.Map is { HomeRow: not null, HomeColumn: not null } own ? own.Copy()
            : from.Map is { HomeRow: not null, HomeColumn: not null } ? from.Map.Copy()
            : null;

        // A map that doesn't say how the place is laid out gives way too, and only adds what else is on it
        if (from.Map is { } theirs && !RoomMap.IsArranged(into.Map, into.IsSpot)
            && (into.Map is null || RoomMap.IsArranged(theirs, from.IsSpot)))
        {
            var taken = theirs.Copy();
            taken.Height = into.Map?.Height ?? taken.Height;
            taken.X = into.Map?.X ?? taken.X;
            taken.Y = into.Map?.Y ?? taken.Y;
            foreach (var (key, value) in into.Map?.ExtensionData ?? [])
                (taken.ExtensionData ??= [])[key] = value;
            into.Map = taken;
            changed = true;
        }
        // Otherwise the place that stays keeps its map, and gets what a newer version added to the other one
        else if (from.Map?.ExtensionData is { Count: > 0 } added)
        {
            into.Map ??= new PlaceMap();
            foreach (var (key, value) in added)
                changed |= (into.Map.ExtensionData ??= []).TryAdd(key, value);
        }

        if (home is not null)
        {
            into.Map ??= new PlaceMap();
            changed |= (into.Map.HomeRow, into.Map.HomeColumn, into.Map.HomeTurn) != (home.HomeRow, home.HomeColumn, home.HomeTurn);
            PutInHome(into.Map, home);
        }

        if (changed)
            await places.SaveAsync(into);

        from.MergedIntoId = into.Id;
        await places.SaveAsync(from);
        await places.DeleteAsync(from.Id);
    }

    private static bool SameMap(PlaceMap a, PlaceMap b) =>
        JsonSerializer.Serialize(a, MapJson) == JsonSerializer.Serialize(b, MapJson);

    private async Task<Place> AddAsync(Place place)
    {
        await places.SaveAsync(place);
        return place;
    }
}
