using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private sealed record RoomCase(string Name, JsonElement[] Places, JsonElement[] Plants,
        JsonElement[] Propagations, int[] Pages);

    // A record with only the fields the case needs; null fields are left out
    private static JsonElement Record(params (string Key, object? Value)[] fields)
    {
        var map = new Dictionary<string, object?>();
        foreach (var (key, value) in fields)
            if (value is not null)
                map[key] = value;
        return Json(map);
    }

    private static JsonElement PlaceRecord(int n, string name, int? room = null, int? mergedInto = null,
        bool deleted = false, DateOnly? leftOn = null, int created = 0) =>
        Record(("id", Id(n)), ("name", name), ("roomId", room is { } r ? Id(r) : null),
            ("mergedIntoId", mergedInto is { } m ? Id(m) : null), ("leftOn", leftOn),
            ("createdAt", Now.AddDays(-30 + created)), ("updatedAt", Now.AddDays(-30 + created)),
            ("deletedAt", deleted ? Now : null));

    private static JsonElement PlantRecord(int n, string nickname, int? place = null, string? status = null,
        bool livesElsewhere = false, bool deleted = false, int? pottedWith = null) =>
        Record(("id", Id(n)), ("nickname", nickname), ("placeId", place is { } p ? Id(p) : null),
            ("status", status), ("livesElsewhere", livesElsewhere ? true : null),
            ("pottedWithPlantId", pottedWith is { } w ? Id(w) : null),
            ("deletedAt", deleted ? Now : null));

    private static JsonElement PropagationRecord(int n, string nickname, int? place = null,
        string? stage = null, bool deleted = false) =>
        Record(("id", Id(n)), ("nickname", nickname), ("placeId", place is { } p ? Id(p) : null),
            ("stage", stage), ("deletedAt", deleted ? Now : null));

    private static IEnumerable<RoomCase> RoomCases()
    {
        yield return new("rooms with and without spots",
            [
                PlaceRecord(1, "Living room"),
                PlaceRecord(2, "Shelf", room: 1, created: 1),
                PlaceRecord(3, "Windowsill", room: 1, created: 2),
                PlaceRecord(4, "Bedroom", created: 3),
            ],
            [
                PlantRecord(10, "Fern", place: 1),
                PlantRecord(11, "Fig", place: 2),
                PlantRecord(12, "Palm", place: 4),
            ],
            [PropagationRecord(20, "Cutting one", place: 3)],
            [1, 2]);

        yield return new("an empty room and an empty spot",
            [
                PlaceRecord(5, "Hall"),
                PlaceRecord(6, "Empty room", created: 1),
                PlaceRecord(7, "Empty spot", room: 6, created: 2),
            ],
            [PlantRecord(13, "Fern", place: 5)],
            [],
            [6]);

        yield return new("a spot with an empty name",
            [
                PlaceRecord(8, "Study"),
                PlaceRecord(9, "", room: 8, created: 1),
            ],
            [PlantRecord(14, "Fern", place: 9)],
            [],
            [8, 9]);

        yield return new("a place merged into another",
            [
                PlaceRecord(15, "Kitchen"),
                PlaceRecord(16, "Old kitchen", mergedInto: 15, deleted: true, created: 1),
                PlaceRecord(17, "Counter", room: 16, created: 2),
            ],
            [
                PlantRecord(18, "Herb", place: 16),
                PlantRecord(19, "Basil", place: 17),
            ],
            [],
            [16, 15]);

        yield return new("a room left behind in a move",
            [
                PlaceRecord(21, "Old flat", leftOn: new DateOnly(2026, 10, 1)),
                PlaceRecord(22, "Box room", room: 21, leftOn: new DateOnly(2026, 10, 1), created: 1),
            ],
            [PlantRecord(23, "Fern", place: 21)],
            [],
            [21]);

        yield return new("a spot whose room was deleted",
            [
                PlaceRecord(24, "Gone room", deleted: true),
                PlaceRecord(25, "Orphan spot", room: 24, created: 1),
            ],
            [PlantRecord(26, "Fern", place: 25)],
            [],
            [25, 24]);

        yield return new("what is counted and what is not",
            [
                PlaceRecord(27, "Sun room"),
                PlaceRecord(28, "Bench", room: 27, created: 1),
            ],
            [
                PlantRecord(29, "Active fern", place: 27),
                PlantRecord(30, "Deleted fig", place: 27, deleted: true),
                PlantRecord(31, "Elsewhere palm", place: 27, livesElsewhere: true),
                PlantRecord(32, "Sold ivy", place: 27, status: "Sold"),
                PlantRecord(33, "Spot fern", place: 28),
            ],
            [
                PropagationRecord(34, "Active cutting", place: 27),
                PropagationRecord(35, "Finished cutting", place: 27, stage: "Done"),
                PropagationRecord(36, "Deleted cutting", place: 27, deleted: true),
            ],
            [27, 28]);

        yield return new("gone plants and finished cuttings on a spot",
            [
                PlaceRecord(43, "Office"),
                PlaceRecord(44, "Desk", room: 43, created: 1),
            ],
            [
                PlantRecord(45, "Active fern", place: 44),
                PlantRecord(46, "Dead fig", place: 44, status: "Died"),
                PlantRecord(47, "Given palm", place: 44, status: "GivenAway"),
                PlantRecord(48, "Potted in with the fern", place: 44, pottedWith: 45),
                PlantRecord(49, "Dead ivy", place: 43, status: "Died"),
            ],
            [
                PropagationRecord(50, "Rooting cutting", place: 44, stage: "Rooting"),
                PropagationRecord(51, "Finished cutting", place: 44, stage: "Done"),
                PropagationRecord(52, "Failed cutting", place: 43, stage: "Failed"),
            ],
            [43, 44]);

        yield return new("names that sort differently by case",
            [
                PlaceRecord(37, "apple room"),
                PlaceRecord(38, "Banana room", created: 1),
                PlaceRecord(39, "cherry", room: 37, created: 2),
                PlaceRecord(40, "Date shelf", room: 37, created: 3),
            ],
            [
                PlantRecord(41, "Fig", place: 37),
                PlantRecord(42, "apple", place: 37),
            ],
            [],
            [37]);
    }

    private static object RoomJson(Room room) => new
    {
        id = room.Id,
        name = room.Name,
        plants = room.Plants,
        propagations = room.Propagations,
        allPlants = room.AllPlants,
        allPropagations = room.AllPropagations,
        total = room.Total,
        leftOn = room.LeftOn,
        spots = room.Spots.Select(s => new
        {
            id = s.Id,
            name = s.Name,
            place = s.Place,
            plants = s.Plants,
            propagations = s.Propagations,
            total = s.Total,
        }).ToList(),
    };

    private static object PageJson(Guid asked, RoomPageView? view) =>
        view is null
            ? new { asked, gone = true }
            : new
            {
                asked,
                gone = false,
                id = view.Place.Id,
                name = view.Name,
                roomId = view.Room?.Id,
                roomIsOutdoors = view.RoomIsOutdoors,
                spots = view.Spots.Select(s => new
                {
                    id = s.Id,
                    name = s.Name,
                    plants = s.Plants,
                    propagations = s.Propagations,
                }).ToList(),
                plants = view.Plants.Select(p => new { id = p.Plant.Id, spotName = p.SpotName }).ToList(),
                propagations = view.Propagations.Select(p => new { id = p.Propagation.Id, spotName = p.SpotName }).ToList(),
            };

    [Fact]
    public async Task Rooms()
    {
        var cases = new List<Case>();
        foreach (var (name, placeRecords, plantRecords, propagationRecords, pages) in RoomCases())
        {
            var placeRepository = new FakePlaceRepository();
            var plantRepository = new FakePlantRepository();
            var propagationRepository = new FakePropagationRepository();
            foreach (var place in placeRecords.Select(Read<Place>))
                placeRepository.Places[place.Id] = place;
            foreach (var plant in plantRecords.Select(Read<Plant>))
                plantRepository.Plants[plant.Id] = plant;
            foreach (var propagation in propagationRecords.Select(Read<Propagation>))
                propagationRepository.Propagations[propagation.Id] = propagation;

            var places = await placeRepository.GetPlacesAsync();
            var list = Room.List(places, await plantRepository.GetAllAsync(), await propagationRepository.GetAllAsync());
            var service = new RoomService(placeRepository, plantRepository, propagationRepository);
            var home = await service.GetHomeAsync();
            var asked = pages.Select(Id).ToList();
            var views = new List<RoomPageView?>();
            foreach (var id in asked)
                views.Add(await service.GetPageAsync(id));

            cases.Add(new(name, new
            {
                collection = new { places = placeRecords, plants = plantRecords, propagations = propagationRecords },
                pages = asked,
            }, new
            {
                list = list.Select(RoomJson).ToList(),
                // What the web's Rooms page counts, which leaves out what has left and what is finished
                home = home.Rooms.OrderBy(r => r.Room.Id)
                    .Select(r => new { id = r.Room.Id, plants = r.Plants, propagations = r.Propagations })
                    .ToList(),
                inUse = Room.InUse(list).Select(RoomJson).ToList(),
                pages = asked.Zip(views).Select(p => PageJson(p.First, p.Second)).ToList(),
            }));
        }
        Check("rooms.json", "Room.List, Room.InUse, RoomService.GetHomeAsync and RoomService.GetPageAsync over a collection of places, plants and propagations.", cases);
    }
}
