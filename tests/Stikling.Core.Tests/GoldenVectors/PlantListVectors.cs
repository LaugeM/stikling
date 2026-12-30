using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void PlantListFile()
    {
        var collection = new
        {
            places = new object[]
            {
                new { id = Id(20), name = "Kitchen" },
                new { id = Id(21), name = "Shelf", roomId = Id(20) },
                new { id = Id(22), deletedAt = Now, mergedIntoId = Id(21) }
            },
            plants = new object[]
            {
                new { id = Id(1), nickname = "Alice", genus = "Hoya", cultivar = "Bella", tags = new[] { "red", "small" },
                    light = "Low", likesLight = "BrightIndirect", goodMonths = new Dictionary<string, int[]> { ["Cuttings"] = [2, 7] },
                    nameNote = "EPC 123", collectionNumber = "117a", placeId = Id(22), quarantinedSince = Today },
                new { id = Id(2), genus = "Monstera", species = "deliciosa", cultivar = "Thai Constellation",
                    favourite = true, placeId = Id(20), dormantSince = Today },
                new { id = Id(3), nickname = "Bob", status = "Sold" },
                new { id = Id(4), nickname = "Dot", pottedWithPlantId = Id(1) },
                new { id = Id(5), nickname = "Eve", livesElsewhere = true },
                new { id = Id(6), deletedAt = Now },
                new { id = Id(7), nickname = "Gill", status = "GivenAway" },
                new { id = Id(8), nickname = "Fern", status = "Died" },
                new { id = Id(9), nickname = "Clover" }
            },
            problems = new object[]
            {
                new { id = Id(30), subjectId = Id(1) },
                new { id = Id(31), subjectId = Id(2), closedOn = Today }
            }
        };
        var plants = Read<Plant[]>(Json(collection.plants));
        var places = new Places(Read<Place[]>(Json(collection.places)));
        var open = Read<Problem[]>(Json(collection.problems)).Where(p => p.IsOpen).Select(p => p.SubjectId).ToHashSet();
        var queries = new List<object>();
        var results = new List<Guid[]>();
        void Query(StatusFilter status = StatusFilter.Active, string? search = null, Guid? room = null,
            bool dormant = false, bool quarantine = false, bool problem = false, PlantStatus? goneAs = null)
        {
            queries.Add(new { status, search, room, dormant, quarantine, problem, goneAs });
            var filter = new PlantFilter(search, status, room is null ? null : places.IdsIn(room),
                Dormant: dormant, Quarantine: quarantine, OnlyIds: problem ? open : null, GoneAs: goneAs);
            results.Add(filter.Apply(plants).Select(p => p.Id).ToArray());
        }

        Query();
        Query(StatusFilter.All);
        Query(StatusFilter.Gone);
        Query(StatusFilter.Gone, goneAs: PlantStatus.GivenAway);
        Query(room: Id(20));
        Query(room: Id(20), quarantine: true, problem: true);
        Query(dormant: true);
        Query(search: "  RED  bella epc #117 ");
        Query(search: "thai monstera");
        Query(search: "117A");
        Query(search: "17a");
        Query(search: "hoya green");
        void Narrow(string[] tags, LightLevel? lightAt = null, GoodMonthKind? goodFor = null, LikesFilter? likes = null)
        {
            queries.Add(new { tags, lightAt, goodFor, likes });
            var filter = new PlantFilter(Tags: tags, LightAt: lightAt, GoodFor: goodFor, Month: 2, Likes: likes);
            results.Add(filter.Apply(plants).Select(p => p.Id).ToArray());
        }
        Narrow(["RED", "small"], LightLevel.Low, GoodMonthKind.Cuttings, LikesFilter.DarkerThanItLikes);
        Narrow(["red", "green"]);
        Narrow([], LightLevel.Medium);
        Narrow([], goodFor: GoodMonthKind.Pruning);
        var original = new Case("Collection with a merged spot", new { collection, queries }, results);
        var edgePlaces = new object[]
        {
            new { id = Id(20), name = "Kitchen" },
            new { id = Id(21), name = "Shelf", roomId = Id(20) },
            new { id = Id(23), name = "Old room", deletedAt = Now }
        };
        var edgePlants = new object[]
        {
            new { id = Id(40), nickname = "Æbleø", placeId = Id(21), quarantinedSince = Today, tags = new[] { "blå" } },
            new { id = Id(41), nickname = "Zebra", favourite = true },
            new { id = Id(42), nickname = "", genus = "Ficus", placeId = Id(23) },
            new { id = Id(43), tags = new[] { "blå" } },
            new { id = Id(44), nickname = "Pilea", status = "Sold", placeId = Id(20) },
            new { id = Id(45), nickname = "Lilje", status = "Died", placeId = Id(20) },
            new { id = Id(48), nickname = "Bla\u030Aregn" },
            new { id = Id(49), nickname = "\u01F0ana" },
            new { id = Id(46), nickname = "Kiwi", dormantSince = Today, quarantinedSince = Today, placeId = Id(20) }
        };
        var edgeProblems = new object[] { new { id = Id(47), subjectId = Id(40) } };
        var edgeCollection = new { places = edgePlaces, plants = edgePlants, problems = edgeProblems };
        plants = Read<Plant[]>(Json(edgePlants));
        places = new Places(Read<Place[]>(Json(edgePlaces)));
        open = Read<Problem[]>(Json(edgeProblems)).Where(p => p.IsOpen).Select(p => p.SubjectId).ToHashSet();
        queries = [];
        results = [];
        Query();
        Query(status: StatusFilter.All);
        Query(search: "  BLÅ   ÆBLEØ ");
        Query(search: "BLÅ");
        // An a followed by a ring is the same letter as å, in the search and in the name
        Query(search: "BLA\u030A");
        // This letter is only one character in lower case
        Query(search: "J\u030CANA");
        Query(search: "blåregn");
        Query(search: "bla");
        Query(search: "ficus");
        Query(search: "unnamed");
        Query(search: "blå zebra");
        Query(status: StatusFilter.All, goneAs: PlantStatus.Sold);
        var names = new Case("Danish searches, blank names and favourites", new { collection = edgeCollection, queries }, results);
        queries = [];
        results = [];
        Query(status: StatusFilter.All, room: Id(20));
        Query(status: StatusFilter.All, room: Id(23));
        Query(status: StatusFilter.All, room: Id(999));
        Query(room: Id(20), dormant: true, quarantine: true);
        Query(room: Id(20), quarantine: true, problem: true);
        Query(room: Id(20), dormant: true, problem: true);
        Query(status: StatusFilter.Gone, room: Id(20), goneAs: PlantStatus.Sold);
        var locations = new Case("A deleted room, no place and intersecting filters", new { collection = edgeCollection, queries }, results);
        Check("plant-list.json", "PlantFilter in name order, one list of ids per query.", [original, names, locations]);
    }

    [Fact]
    public void ColdNightFile()
    {
        var collection = new
        {
            places = new object[]
            {
                new { id = Id(20), name = "Garden", outdoors = true },
                new { id = Id(21), name = "Shelf", roomId = Id(20) },
                new { id = Id(22), name = "Hall" }
            },
            plants = new object[]
            {
                new { id = Id(1), nickname = "Aloe", lowestTemperature = 9, placeId = Id(21) },
                new { id = Id(2), nickname = "Rose", lowestTemperature = 5, placeId = Id(20) },
                new { id = Id(3), nickname = "Fig", lowestTemperature = 12, placeId = Id(22) },
                new { id = Id(4), nickname = "Mint", lowestTemperature = 6.5m },
                new { id = Id(5), nickname = "Lost", lowestTemperature = 11, status = "Sold" },
                new { id = Id(6), nickname = "Fern" },
                new { id = Id(7), nickname = "Basil", lowestTemperature = 10, placeId = Id(20) }
            }
        };
        var plants = Read<Plant[]>(Json(collection.plants));
        var places = new Places(Read<Place[]>(Json(collection.places)));
        var groups = ColdNight.Mind(plants, places, 5).Select(g => g.Plants.Select(p => p.Id).ToArray()).ToArray();
        Check("cold-night.json", "ColdNight.Mind and Unknown at five degrees Celsius.",
            [new Case("Outdoor spots, rooms and no room", collection, new { groups, unknown = ColdNight.Unknown(plants) })]);
    }
}
