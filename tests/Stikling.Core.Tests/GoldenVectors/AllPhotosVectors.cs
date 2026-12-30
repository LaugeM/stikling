using Stikling.Core.Models;
using Stikling.Core.Photos;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void AllPhotosFile()
    {
        DateTimeOffset At(int year, int month, int day, int hour = 12, int minute = 0) =>
            new(year, month, day, hour, minute, 0, TimeSpan.Zero);

        var cases = new List<Case>();
        void Add(string name, object[] places, object[] plants, object[] propagations, object[] photos,
            AllPhotosFilter? filter = null, int zoneHours = 0)
        {
            filter ??= new AllPhotosFilter();
            var readPlaces = new Places(Read<Place[]>(Json(places)));
            var readPlants = Read<Plant[]>(Json(plants));
            var readPropagations = Read<Propagation[]>(Json(propagations));
            var readPhotos = Read<Photo[]>(Json(photos));
            var tiles = AllPhotos.Tiles(readPhotos, readPlants, readPropagations, readPlaces, filter);
            var rooms = AllPhotos.RoomsWithPhotos(tiles, readPlants, readPropagations, readPlaces);
            var months = AllPhotos.Months(readPhotos, readPlants, readPropagations, readPlaces,
                new FixedTime(Now, TimeSpan.FromHours(zoneHours)), filter);
            var input = new
            {
                collection = new { places, plants, propagations, photos },
                filter = new { plantId = filter.PlantId, roomId = filter.RoomId, tag = filter.Tag },
                zoneHours,
            };
            var expected = new
            {
                filterEmpty = filter.IsEmpty,
                tiles = tiles.Select(t => new
                {
                    photo = t.Photo.Id,
                    kind = t.Kind,
                    subject = t.SubjectId,
                    name = t.Name,
                }).ToArray(),
                rooms = rooms.Select(r => r.Id).ToArray(),
                months = months.Select(m => new
                {
                    year = m.Year,
                    month = m.Month,
                    photos = m.Photos.Select(p => p.Photo.Id).ToArray(),
                }).ToArray(),
            };
            cases.Add(new Case(name, input, expected));
        }

        // Bathroom is the older room, so the rooms come in that order, not by id
        var places = new object[]
        {
            new { id = Id(20), name = "Kitchen", createdAt = At(2026, 1, 1) },
            new { id = Id(21), name = "Shelf", roomId = Id(20), createdAt = At(2026, 1, 2) },
            new { id = Id(22), name = "Bathroom", createdAt = At(2025, 12, 1) },
            new { id = Id(23), name = "Windowsill", roomId = Id(22), createdAt = At(2026, 1, 3) },
            new { id = Id(24), name = "Old room", createdAt = At(2025, 11, 1), deletedAt = Now },
            new { id = Id(25), name = "Gone spot", roomId = Id(20), createdAt = At(2026, 1, 4),
                deletedAt = Now, mergedIntoId = Id(21) }
        };
        var plants = new object[]
        {
            new { id = Id(1), nickname = "Alice", placeId = Id(21), tags = new[] { "Red", "for  swap" } },
            new { id = Id(2), genus = "Monstera", species = "deliciosa", cultivar = "Thai Constellation",
                placeId = Id(20) },
            new { id = Id(3), placeId = Id(22) },
            new { id = Id(4), nameQualifier = "Unknown", placeId = Id(23) },
            new { id = Id(5), nickname = "Ghost", placeId = Id(20), deletedAt = Now },
            new { id = Id(6), nickname = "Nook", placeId = Id(25) },
            new { id = Id(7), nickname = "Roam" }
        };
        var propagations = new object[]
        {
            new { id = Id(10), nickname = "Cutty", placeId = Id(20) },
            new { id = Id(11), placeId = Id(21) },
            new { id = Id(12), nickname = "Gone cutting", deletedAt = Now }
        };
        var photos = new object[]
        {
            new { id = Id(50), subjectId = Id(1), takenAt = At(2026, 2, 28, 23, 30) },
            new { id = Id(51), subjectId = Id(1), takenAt = At(2026, 3, 15, 9) },
            // The same instant as 51, so the order they were read in decides between them
            new { id = Id(52), subjectId = Id(1), takenAt = At(2026, 3, 15, 9) },
            new { id = Id(53), subjectId = Id(1), takenAt = At(2025, 12, 31, 23) },
            new { id = Id(54), subjectId = Id(2), takenAt = At(2026, 3, 10) },
            new { id = Id(55), subjectId = Id(3), takenAt = At(2026, 1, 5) },
            new { id = Id(56), subjectId = Id(4), takenAt = At(2026, 2, 14) },
            // Of a deleted plant, a reference, deleted, of a pot, of nothing and of a deleted cutting: all left out
            new { id = Id(57), subjectId = Id(5), takenAt = At(2026, 3, 1) },
            new { id = Id(58), subjectId = Id(1), takenAt = At(2026, 3, 2), isReference = true },
            new { id = Id(59), subjectId = Id(1), takenAt = At(2026, 3, 3), deletedAt = Now },
            new { id = Id(60), subjectType = "Pot", subjectId = Id(1), takenAt = At(2026, 3, 4) },
            new { id = Id(61), subjectId = Id(999), takenAt = At(2026, 3, 5) },
            new { id = Id(62), subjectType = "Propagation", subjectId = Id(10), takenAt = At(2026, 3, 20) },
            new { id = Id(63), subjectType = "Propagation", subjectId = Id(11), takenAt = At(2026, 2, 1) },
            new { id = Id(64), subjectType = "Propagation", subjectId = Id(12), takenAt = At(2026, 3, 6) },
            new { id = Id(65), subjectId = Id(6), takenAt = At(2026, 1, 20) },
            new { id = Id(66), subjectId = Id(7), takenAt = At(2026, 1, 21) }
        };

        Add("Every photo of the plants and cuttings, newest first", places, plants, propagations, photos);
        Add("One plant shows its own photos, not its cuttings'", places, plants, propagations, photos,
            new AllPhotosFilter(PlantId: Id(1)));
        Add("A room includes its spots and what was merged into them", places, plants, propagations, photos,
            new AllPhotosFilter(RoomId: Id(20)));
        Add("A tag matches however it is capitalised and leaves cuttings out", places, plants, propagations, photos,
            new AllPhotosFilter(Tag: "red"));
        Add("A tag with odd spacing is tidied before it is matched", places, plants, propagations, photos,
            new AllPhotosFilter(Tag: "  FOR   swap "));
        Add("A plant outside the picked room gives nothing", places, plants, propagations, photos,
            new AllPhotosFilter(PlantId: Id(1), RoomId: Id(22)));
        Add("A tag nobody has gives nothing", places, plants, propagations, photos,
            new AllPhotosFilter(Tag: "blue"));
        Add("A blank tag is no filter at all", places, plants, propagations, photos,
            new AllPhotosFilter(Tag: "   "));

        object[] oldPlants =
        [
            new { id = Id(80), nickname = "Fern", tags = new string?[] { null, "indoors" } },
            new { id = Id(81), nickname = "Mint", tags = (string[]?)null }
        ];
        object[] oldPhotos =
        [
            new { id = Id(82), subjectId = Id(80), takenAt = At(2026, 8, 1) },
            new { id = Id(83), subjectId = Id(81), takenAt = At(2026, 8, 2) }
        ];
        Add("A null in the old tags does not hide the plant's pictures.", [], oldPlants, [], oldPhotos);
        Add("The readable tag beside a null still finds the picture.", [], oldPlants, [], oldPhotos,
            new AllPhotosFilter(Tag: "indoors"));

        // The same two photos fall in different months depending on the zone
        var zonePlaces = new object[] { new { id = Id(30), name = "Room", createdAt = At(2026, 1, 1) } };
        var zonePlants = new object[] { new { id = Id(31), nickname = "Zone", placeId = Id(30) } };
        var zonePhotos = new object[]
        {
            new { id = Id(70), subjectId = Id(31), takenAt = At(2026, 2, 28, 23, 30) },
            new { id = Id(71), subjectId = Id(31), takenAt = At(2025, 12, 31, 23, 30) },
            new { id = Id(72), subjectId = Id(31), takenAt = At(2026, 1, 1, 0, 30) }
        };
        Add("The month a photo falls in follows the zone, at UTC", zonePlaces, zonePlants, [], zonePhotos,
            zoneHours: 0);
        Add("The month a photo falls in follows the zone, an hour ahead", zonePlaces, zonePlants, [], zonePhotos,
            zoneHours: 1);

        Check("all-photos.json",
            "AllPhotos tiles, rooms with photos and months for each filter, with the zone given in hours.", cases);
    }
}
