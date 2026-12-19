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
                new { id = Id(1), nickname = "Alice", genus = "Hoya", cultivar = "Bella", tags = new[] { "red" },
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
        Check("plant-list.json", "PlantFilter in name order, one list of ids per query.",
            [new Case("Collection with a merged spot", new { collection, queries }, results)]);
    }
}
