using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task The_moving_pages_read_the_rooms_and_subjects_of_this_household() => MovingHousePages.Samples();

    private static class MovingHousePages
    {
        public static async Task Samples()
        {
            var samples = new List<Case>();
            var original = CultureInfo.CurrentCulture;
            var originalUi = CultureInfo.CurrentUICulture;
            try
            {
                foreach (var culture in new[] { "en-US", "da-DK" })
                {
                    CultureInfo.CurrentUICulture = CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(culture);
                    var day = Today.AddDays(-8);
                    JsonElement Room(int n, string name, int? parent = null, int? merged = null, bool left = false)  => Json(new Dictionary<string, object?> {
                        ["id"] = Id(n), ["name"] = "Replaced", ["Name"] = name,
                        ["RoomId"] = parent.HasValue ? Id(parent.Value).ToString().ToUpperInvariant() : null,
                        ["mergedIntoId"] = merged.HasValue ? Id(merged.Value) : (Guid?)null, ["LeftOn"] = left ? day : (DateOnly?)null,
                        ["createdAt"] = Now.AddDays(-50 + n), ["deletedAt"] = merged.HasValue ? Now : (DateTimeOffset?)null
                    });
                    var places = new[] {
                        Room(4, "Hub", left: true), Room(5, "Shelf", 4), Room(2, "Ål"), Room(1, "Aal"),
                        Room(3, "Glass", 2), Room(6, "Alias", merged: 5), Room(7, "Bare"),
                        Room(8, "Missing parent", 99), Room(9, "Lounge", left: true), Room(10, "A-spot", 9),
                        Room(11, "Blad-bredde"), Room(12, "Bladbredde")
                    };
                    JsonElement Plant(int n, int? at, string label, int status = 0, bool elsewhere = false, int? with = null, bool deleted = false)
                        => Json(new { id = Id(n), nickname = label, PlaceId = at.HasValue ? Id(at.Value).ToString().ToUpperInvariant() : null,
                            status, livesElsewhere = elsewhere, pottedWithPlantId = with.HasValue ? Id(with.Value) : (Guid?)null,
                            deletedAt = deleted ? Now : (DateTimeOffset?)null, pricePaid = "2.50" });
                    JsonElement Prop(int n, int at, string label, int stage = 0)
                        => Json(new { id = Id(n), Nickname = label, placeId = Id(at).ToString().ToUpperInvariant(), Stage = stage });
                    var plants = new[] {
                        Plant(31, 3, "Look"), Plant(32, 2, "Gone", 1), Plant(33, 2, "Child", with: 31),
                        Plant(34, 2, "Elsewhere", elsewhere: true), Plant(35, 2, "Deleted", deleted: true),
                        Plant(36, 6, "Bladbredde"), Plant(37, 5, "Blad-bredde"), Plant(38, 5, "Elsewhere", elsewhere: true),
                        Plant(39, 4, "Child", with: 36), Plant(40, 4, "Future", 100), Plant(41, 10, "Fern"), Plant(42, null, "Free")
                    };
                    var props = new[] { Prop(50, 3, "Done", 3), Prop(51, 2, "Root"), Prop(52, 4, "Aal"),
                        Prop(53, 5, "Ål"), Prop(54, 4, "Failed", 4), Prop(55, 10, "", 100) };
                    // Exact incoming numeric lexemes matter here; do not construct them through a CLR decimal.
                    const string precise = "2.50000000000000000000000000000001";
                    JsonElement EdgePlant(string key, string jsonValue)
                    {
                        using var raw = JsonDocument.Parse(jsonValue);
                        return Json(new Dictionary<string, object?> {
                            ["id"] = Id(80), ["nickname"] = "Live specimen", ["placeId"] = Id(4),
                            ["status"] = 0, [key] = raw.RootElement.Clone()
                        });
                    }
                    foreach (var variant in new[] { "empty", "all", "reverse", "former only", "current only",
                        "precise price number", "precise price string", "extension status", "real status", "overflow price" })
                    {
                        var rooms = variant switch {
                            "empty" => [], "former only" => places.Where(r => new[] { 4, 5, 6, 9, 10 }.Any(n => Id(n) == r.GetProperty("id").GetGuid())).ToArray(),
                            "current only" => new[] { places[2] }, "reverse" => places.Reverse().ToArray(), _ => places
                        };
                        var p = variant == "empty" ? [] : variant == "reverse" ? plants.Reverse().ToArray() : plants;
                        var b = variant == "empty" ? [] : variant == "reverse" ? props.Reverse().ToArray() : props;
                        var edge = variant switch {
                            "precise price number" => EdgePlant("pricePaid", precise),
                            "precise price string" => EdgePlant("PricePaid", "\"" + precise + "\""),
                            "extension status" => EdgePlant("\u017ftatus", "1"),
                            "real status" => EdgePlant("Status", "1"),
                            "overflow price" => EdgePlant("pricePaid", "79228162514264337593543950336"),
                            _ => (JsonElement?)null
                        };
                        if (edge.HasValue)
                        {
                            rooms = [places[0], places[2]];
                            p = [edge.Value];
                            b = [];
                        }
                        if (variant == "overflow price")
                        {
                            Assert.Throws<JsonException>(() => Read<Plant>(p[0]));
                            samples.Add(new Case($"{culture}: {variant}", new { culture, rooms, plants = p, propagations = b }, new { refused = true }));
                            continue;
                        }
                        var pr = new FakePlantRepository();
                        var br = new FakePropagationRepository();
                        var rr = new FakePlaceRepository();
                        foreach (var row in p.Select(Read<Plant>)) pr.Plants[row.Id] = row;
                        foreach (var row in b.Select(Read<Propagation>)) br.Propagations[row.Id] = row;
                        foreach (var row in rooms.Select(Read<Place>)) rr.Places[row.Id] = row;
                        var service = new RoomService(rr, pr, br);
                        var current = await service.GetAllAsync();
                        var defaults = MovingService.Defaults(current);
                        var all = await service.GetPlacesAsync();
                        var left = MovingService.StillToPlace(await pr.GetAllAsync(), await br.GetAllAsync(), all);
                        object Row(string kind, Guid id, string name, Guid? at) => new {
                            kind, id, name, spot = all.Find(at) is { IsSpot: true } s ? s.Name : null
                        };
                        samples.Add(new Case($"{culture}: {variant}", new { culture, rooms, plants = p, propagations = b }, new {
                            current = current.Zip(defaults, (r, d) => new { r.Id, r.Name, plants = r.AllPlants, propagations = r.AllPropagations, move = d.Move.ToString() }).ToArray(),
                            groups = left.Select(g => new { id = g.Room.Id, name = g.Room.Name,
                                rows = g.Plants.Select(s => Row("Plant", s.Id, s.DisplayName, s.PlaceId))
                                    .Concat(g.Propagations.Select(s => Row("Propagation", s.Id, s.DisplayName, s.PlaceId))).ToArray() }).ToArray()
                        }));
                    }
                }
            }
            finally
            {
                CultureInfo.CurrentCulture = original;
                CultureInfo.CurrentUICulture = originalUi;
            }

            Check("moving-house-pages.json", "RoomService.GetAllAsync, MovingService.Defaults and StillToPlace for the two moving pages, in Danish and English.", samples);
        }
    }
}
