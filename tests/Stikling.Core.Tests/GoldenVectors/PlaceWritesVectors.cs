using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // Stores places the way IndexedDbEntityRepository does: a read gives copies, a save stamps the record and a
    // delete stamps it and keeps it
    private sealed class StampingPlaces(IEnumerable<Place> places, DateTimeOffset at) : IPlaceRepository
    {
        private readonly Dictionary<Guid, JsonElement> stored = places.ToDictionary(p => p.Id, p => Json(p));

        public List<Guid> Written { get; } = [];

        public JsonElement Record(Guid id) => stored[id];

        public Task<Places> GetPlacesAsync() => Task.FromResult(
            new Places(stored.Values.Select(Read<Place>).Where(p => !p.IsDeleted || p.MergedIntoId is not null)));

        public Task SaveAsync(Place place)
        {
            Assert.Empty(place.Validate());
            place.TouchUpdatedAt(at);
            Put(place);
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id)
        {
            var place = Read<Place>(stored[id]);
            if (place.IsDeleted)
                return Task.CompletedTask;
            place.TouchUpdatedAt(at);
            place.DeletedAt = place.UpdatedAt;
            Put(place);
            return Task.CompletedTask;
        }

        private void Put(Place place)
        {
            stored[place.Id] = Json(place);
            if (!Written.Contains(place.Id))
                Written.Add(place.Id);
        }
    }

    private static Place Home(int n, string name, int? room = null, int created = 0, Action<Place>? with = null)
    {
        var place = new Place
        {
            Id = Id(n),
            Name = name,
            RoomId = room is { } r ? Id(r) : null,
            CreatedAt = Now.AddDays(-30 + created),
            UpdatedAt = Now.AddDays(-30 + created)
        };
        with?.Invoke(place);
        return place;
    }

    [Fact]
    public async Task Rooms_and_spots_are_changed_and_removed_as_the_web_does()
    {
        var cases = new List<Case>();
        var newer = new Dictionary<string, JsonElement> { ["floor"] = Json("Wood") };

        async Task Run(string label, object action, IReadOnlyList<Place> places,
            Func<RoomService, Task> act, Plant[]? plants = null, Propagation[]? cuttings = null, Guid? twinOf = null,
            string? twinName = null)
        {
            var input = places.Select(p => Json(p)).ToArray();
            var repo = new StampingPlaces(places, Now);
            var plantRepo = new FakePlantRepository();
            foreach (var plant in plants ?? [])
                plantRepo.Plants[plant.Id] = plant;
            var cuttingRepo = new FakePropagationRepository();
            foreach (var cutting in cuttings ?? [])
                cuttingRepo.Propagations[cutting.Id] = cutting;
            var service = new RoomService(repo, plantRepo, cuttingRepo);

            var twin = twinOf is { } of ? (await service.MergesWithAsync(of, twinName))?.Id : null;
            string? refused = null;
            try
            {
                await act(service);
            }
            catch (ArgumentException e)
            {
                refused = e.ParamName is "name" ? "name" : "gone";
            }
            catch (InvalidOperationException)
            {
                refused = "notEmpty";
            }

            cases.Add(new(label, new
            {
                action,
                now = Now,
                places = input,
                plants = (plants ?? []).Select(p => Json(p)),
                propagations = (cuttings ?? []).Select(p => Json(p))
            }, new { refused, twin, writes = repo.Written.Select(repo.Record) }));
        }

        Task Rename(string label, int id, string name, params Place[] places) =>
            Run(label, new { kind = "rename", id = Id(id), name }, places,
                s => s.RenameAsync(Id(id), name), twinOf: Id(id), twinName: name);

        // Renaming
        await Rename("Rename a room.", 1, "  Study  ", Home(1, "Office"));
        await Rename("The same name is still saved.", 1, "Office", Home(1, "Office"));
        await Rename("Only the case changes.", 1, "OFFICE", Home(1, "Office"));
        await Rename("A room may not contain a slash.", 1, "One / two", Home(1, "Office"));
        await Rename("A spot may contain a slash.", 2, "Near/the lamp", Home(1, "Office"), Home(2, "Shelf", 1));
        await Rename("A blank name.", 1, " / ", Home(1, "Office"));
        await Rename("A place that is gone.", 9, "Study", Home(1, "Office"));
        await Rename("A left-behind room is no twin.", 1, "Old",
            Home(1, "Office"), Home(2, "Old", with: p => p.LeftOn = new DateOnly(2026, 2, 1)));
        await Rename("A record written with a clock a little ahead is stamped one tick later.", 1, "Study",
            Home(1, "Office", with: p => p.UpdatedAt = Now.AddMinutes(1)));
        await Rename("A record written with a clock far ahead takes the time now.", 1, "Study",
            Home(1, "Office", with: p => p.UpdatedAt = Now.AddDays(2)));

        // Merging
        await Rename("Merge two rooms and keep what the one that stays has not.", 1, "living ROOM",
            Home(1, "Stue", created: 1, with: p =>
            {
                p.Notes = "Draught";
                p.Windows = [WindowDirection.South];
                p.SunHours = SunHours.OverFour;
                p.FromWindow = WindowDistance.AtWindow;
                p.InTheWay = Shade.Some;
                p.Outdoors = true;
                p.FrostFree = true;
            }),
            Home(2, "Living room"), Home(3, "Shelf", 1, created: 2), Home(4, "Sill", 2, created: 3),
            Home(5, "Desk", 1, created: 4), Home(6, "desk", 2, created: 5, with: p => p.Notes = "Warm"));
        await Rename("Notes on both rooms are kept, one after the other.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Notes = "From the den"),
            Home(2, "Bedroom", with: p => p.Notes = "Already here"));
        await Rename("The same note on both is kept once.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Notes = " Same "),
            Home(2, "Bedroom", with: p => p.Notes = "Same"));
        await Rename("Windows and answers the one that stays has are kept.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p =>
            {
                p.Windows = [WindowDirection.North];
                p.SunHours = SunHours.None;
                p.FromWindow = WindowDistance.OverTwoMetres;
                p.InTheWay = Shade.Lots;
            }),
            Home(2, "Bedroom", with: p =>
            {
                p.Windows = [WindowDirection.East];
                p.SunHours = SunHours.UnderTwo;
            }));
        await Rename("Two spots with one name go into the same twin.", 1, "Bedroom",
            Home(1, "Den", created: 1), Home(2, "Bedroom"),
            Home(3, "Shelf", 2, created: 2), Home(4, "Shelf", 1, created: 3, with: p => p.Notes = "First"),
            Home(5, "shelf", 1, created: 4, with: p => p.Notes = "Second"));
        await Rename("Merge two spots.", 4, "Shelf",
            Home(1, "Bedroom"), Home(3, "Shelf", 1, created: 2),
            Home(4, "Ledge", 1, created: 3, with: p => p.Notes = "Low"));
        await Rename("The one that stays takes the whole map it lacks.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Map = new PlaceMap
                { Width = 3.5, Depth = 2, HomeRow = 1, HomeColumn = 2, HomeTurn = 1, ExtensionData = newer }),
            Home(2, "Bedroom"));
        await Rename("An arranged map stays and only gets what a newer version added.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Map = new PlaceMap { Width = 3, ExtensionData = newer }),
            Home(2, "Bedroom", with: p => p.Map = new PlaceMap { Width = 4.2, HomeRow = 0, HomeColumn = 0 }));
        await Rename("A map that is not arranged gives way, and keeps its own height and place in the home.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Map = new PlaceMap { Width = 3, Depth = 3, Height = 2.5 }),
            Home(2, "Bedroom", with: p => p.Map = new PlaceMap
                { Height = 2.8, HomeRow = 2, HomeColumn = 1, ExtensionData = new() { ["own"] = Json(1) } }));
        await Rename("A place in the home alone is taken.", 1, "Bedroom",
            Home(1, "Den", created: 1, with: p => p.Map = new PlaceMap { HomeRow = 1, HomeColumn = 3 }),
            Home(2, "Bedroom", with: p => p.Map = new PlaceMap { Width = 4 }));
        await Rename("A spot takes what the other spot is drawn as.", 4, "Shelf",
            Home(1, "Bedroom"), Home(3, "Shelf", 1, created: 2),
            Home(4, "Ledge", 1, created: 3, with: p => p.Map = new PlaceMap { Kind = SpotKind.WallShelf, Raised = 1.2 }));
        await Rename("Merging into a room that was merged before.", 1, "Bedroom",
            Home(1, "Den", created: 2), Home(2, "Bedroom", created: 1),
            Home(3, "Old bedroom", with: p => { p.MergedIntoId = Id(2); p.DeletedAt = Now.AddDays(-3); }),
            Home(4, "Sill", 3, created: 3));

        // Switches, note, windows and light check
        var room = Home(1, "Office");
        var full = Home(2, "Balcony", with: p =>
        {
            p.Outdoors = true;
            p.FrostFree = true;
            p.Notes = "Windy";
            p.Windows = [WindowDirection.West, WindowDirection.North];
            p.SunHours = SunHours.TwoToFour;
            p.FromWindow = WindowDistance.UnderOneMetre;
            p.InTheWay = Shade.Nothing;
        });
        foreach (var (name, place) in new[] { ("an empty room", room), ("a filled in room", full) })
        {
            var all = new[] { place };
            var id = place.Id;
            foreach (var on in new[] { true, false })
            {
                await Run($"Outdoors {on} on {name}.", new { kind = "outdoors", id, on }, all,
                    s => s.SetOutdoorsAsync(id, on));
                await Run($"Frost free {on} on {name}.", new { kind = "frostFree", id, on }, all,
                    s => s.SetFrostFreeAsync(id, on));
            }
            foreach (var (text, label) in new (string?, string)[]
                     { ("  By the window \n", "a note"), ("Windy", "the same note"), ("  ", "a blank note"), (null, "no note") })
                await Run($"Set {label} on {name}.", new { kind = "notes", id, text }, all,
                    s => s.SetNotesAsync(id, text));
            foreach (var (windows, label) in new (WindowDirection[], string)[]
                     {
                         ([WindowDirection.Roof, WindowDirection.South, WindowDirection.Roof], "new windows"),
                         ([WindowDirection.North, WindowDirection.West], "the same windows"),
                         ([], "no windows")
                     })
                await Run($"Set {label} on {name}.",
                    new { kind = "windows", id, windows = windows.Select(w => w.ToString()) }, all,
                    s => s.SetWindowsAsync(id, windows));
            foreach (var (sun, distance, shade, label) in new (SunHours?, WindowDistance?, Shade?, string)[]
                     {
                         (SunHours.None, WindowDistance.OneToTwoMetres, Shade.Lots, "new answers"),
                         (SunHours.TwoToFour, WindowDistance.UnderOneMetre, Shade.Nothing, "the same answers"),
                         (SunHours.OverFour, null, null, "one answer"),
                         (null, null, null, "no answers")
                     })
                await Run($"Set {label} on {name}.",
                    new { kind = "lightCheck", id, sun = sun?.ToString(), distance = distance?.ToString(), shade = shade?.ToString() },
                    all, s => s.SetLightCheckAsync(id, sun, distance, shade));
        }
        await Run("A switch on a place that is gone.", new { kind = "outdoors", id = Id(9), on = true }, [room],
            s => s.SetOutdoorsAsync(Id(9), true));
        await Run("A note on a merged id goes to where it went.", new { kind = "notes", id = Id(3), text = "Here" },
            [room, Home(3, "Old", with: p => { p.MergedIntoId = Id(1); p.DeletedAt = Now.AddDays(-3); })],
            s => s.SetNotesAsync(Id(3), "Here"));

        // Round order
        var ordered = Home(1, "Office", with: p => p.RoundOrder = [Id(11), Id(12)]);
        foreach (var (order, label, stored) in new (Guid[]?, string, Place)[]
                 {
                     ([Id(12), Id(11), Id(12)], "Set an order, with a repeat.", room),
                     ([Id(11), Id(12)], "The same order writes nothing.", ordered),
                     (null, "Go back to the usual order.", ordered),
                     ([], "An empty order is the usual order.", ordered),
                     (null, "No order to go back from.", room)
                 })
            await Run(label, new { kind = "order", id = Id(1), order }, [stored],
                s => s.SetRoundOrderAsync(Id(1), order));
        await Run("A spot has no order.", new { kind = "order", id = Id(2), order = new[] { Id(11) } },
            [room, Home(2, "Shelf", 1)], s => s.SetRoundOrderAsync(Id(2), [Id(11)]));

        // Removing
        var house = new[]
        {
            Home(1, "Office"), Home(2, "Shelf", 1, created: 1), Home(3, "Sill", 1, created: 2),
            Home(4, "Bedroom", created: 3)
        };
        Task Remove(string label, int id, Place[] places, Plant[]? plants = null, Propagation[]? cuttings = null) =>
            Run(label, new { kind = "remove", id = Id(id) }, places, s => s.RemoveAsync(Id(id)), plants, cuttings);
        Plant Plant(int n, int place, Action<Plant>? with = null)
        {
            var plant = new Plant { Id = Id(n), Nickname = "Fern", PlaceId = Id(place) };
            with?.Invoke(plant);
            return plant;
        }
        Propagation Cutting(int n, int place, PropagationStage stage = PropagationStage.Started) =>
            new() { Id = Id(n), Nickname = "Cutting", PlaceId = Id(place), Stage = stage };

        await Remove("Remove an empty spot.", 2, house);
        await Remove("Remove a room with its empty spots.", 1, house, plants: [Plant(11, 4)]);
        await Remove("A plant in the room refuses.", 1, house, plants: [Plant(11, 1)]);
        await Remove("A plant in a spot refuses the room.", 1, house, plants: [Plant(11, 3)]);
        await Remove("A plant that died still refuses.", 2, house,
            plants: [Plant(11, 2, p => p.Status = PlantStatus.Died)]);
        await Remove("A finished propagation still refuses.", 2, house, cuttings: [Cutting(12, 2, PropagationStage.Failed)]);
        await Remove("A deleted plant does not count.", 2, house, plants: [Plant(11, 2, p => p.DeletedAt = Now)]);
        await Remove("Remove a place that is gone.", 9, house);
        await Remove("A room that others were merged into goes with their spots.", 1,
        [
            Home(1, "Office"), Home(5, "Den", created: 1, with: p => { p.MergedIntoId = Id(1); p.DeletedAt = Now.AddDays(-3); }),
            Home(6, "Nook", 5, created: 2)
        ]);
        await Remove("A plant on a merged id counts.", 1,
        [
            Home(1, "Office"), Home(5, "Den", created: 1, with: p => { p.MergedIntoId = Id(1); p.DeletedAt = Now.AddDays(-3); })
        ], plants: [Plant(11, 5)]);

        Check("place-writes.json",
            "What RoomService writes when a room or spot is renamed, merged, changed or removed. " +
            "Writes are the whole stored records after it, in the order first written.", cases);
    }
}
