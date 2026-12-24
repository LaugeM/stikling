using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Stocktake;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Stocktake_page_reference_examples()
    {
        var before = CultureInfo.CurrentCulture;
        var ui = CultureInfo.CurrentUICulture;
        var cases = new List<Case>();
        try
        {
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                cases.Add(await StocktakePageExample.Build(language));
            }
        }
        finally { CultureInfo.CurrentCulture = before; CultureInfo.CurrentUICulture = ui; }
        Check("stocktake-page.json", "Read the stocktake on a fixed day, in English and Danish.", cases);
    }

    private static class StocktakePageExample
    {
        public static async Task<Case> Build(string language)
        {
            var day = new DateOnly(2026, 12, 21);
            var fixedTime = new FixedTime(new DateTimeOffset(2026, 12, 21, 12, 0, 0, TimeSpan.Zero));
            var places = new List<JsonElement> {
                Json(new { id = Id(101), name = "Previous", leftOn = day }),
                Json(new { id = Id(102), name = "Kitchen" }),
                Json(new { id = Id(103), name = "Shelf", roomId = Id(102) }),
                Json(new { id = Id(104), name = "Old shelf", deletedAt = Now, mergedIntoId = Id(103) }),
                Json(new { id = Id(105), name = "Orphan", roomId = Id(980) })
            };
            string[] names = ["Ål","Aal","aA","a-b","a b","ab","Gross","Groß","Œuf","Oeuf","Æble","Aeble","Éa","Ea","Ta"];
            var plants = names.Select((n,i) => Json(new { id = Id(i+1), nickname = n, placeId = Id(102) })).ToList();
            plants.AddRange([
                Json(new { id = Id(21), nickname = "Old room", placeId = Id(101) }),
                Json(new { id = Id(22), nickname = "New shelf", placeId = Id(104) }),
                Json(new { id = Id(23), nickname = "Orphan", placeId = Id(105) }),
                Json(new { id = Id(24), nickname = "Nowhere", placeId = Id(981) }),
                Json(new { id = Id(25), nickname = "Away", livesElsewhere = true }),
                Json(new { id = Id(26), nickname = "In a pot", pottedWithPlantId = Id(1) }),
                Json(new { id = Id(27), nickname = "Deleted", deletedAt = Now }),
                Json(new { id = Id(28), nickname = "Future", status = 101 }),
                Json(new Dictionary<string, object> { ["id"] = Id(29), ["nickname"] = "Obsolete", ["NICKNAME"] = "Found", ["status"] = "aCtIvE", ["PLACEID"] = Id(103), ["collectionNumber"] = "123" })
            ]);
            JsonElement Entry(int id, int plant, int days, object answer, int time = 0, bool deleted = false) =>
                Json(new { id = Id(id), plantId = Id(plant), on = day.AddDays(days), answer, updatedAt = Now.AddHours(time),
                    deletedAt = deleted ? Now : (DateTimeOffset?)null });
            var entries = new[] {
                Entry(201, 1, -30, "LabelLost"), Entry(202, 2, -31, "Here"), Entry(203, 2, 1, "Here"),
                Entry(204, 3, 0, "NotFound"), Entry(205, 3, 0, "Here", -1), Entry(206, 3, 0, "LabelLost"),
                Entry(207, 4, 0, "Here", 0, true), Entry(208, 5, 0, "NotKnown"), Entry(209, 6, 0, "2"),
                Entry(210, 7, 0, 1), Entry(211, 24, 0, "NotFound"), Entry(212, 22, -1, "Here")
            };
            var photos = new[] { Json(new { id = Id(301), subjectType = "Plant", subjectId = Id(1) }),
                Json(new { id = Id(302), subjectType = "Plant", subjectId = Id(2), isReference = true }),
                Json(new { id = Id(303), subjectType = "Propagation", subjectId = Id(3) }),
                Json(new { id = Id(304), subjectType = "Plant", subjectId = Id(4), deletedAt = Now }) };
            var pr = new FakePlantRepository();
            var pl = new FakePlaceRepository();
            var ph = new FakePhotoRepository();
            var en = new FakeStocktakeRepository();
            foreach (var row in plants.Select(Read<Plant>)) pr.Plants[row.Id] = row;
            foreach (var row in places.Select(Read<Place>)) pl.Places[row.Id] = row;
            foreach (var row in photos.Select(Read<Photo>)) ph.Photos[row.Id] = row;
            foreach (var row in entries.Select(Read<StocktakeEntry>)) en.Entries[row.Id] = row;
            var view = await new StocktakeService(en, pr, ph, new RoomService(pl, pr, new FakePropagationRepository()), fixedTime).LoadAsync();
            object Rows(IEnumerable<StocktakeSummaryRow> rows) =>
                rows.Select(r => new { id = r.Plant.Id, location = r.Location, on = r.MarkedOn }).ToList();
            var s = view.Summary;
            return new Case(language, new { language, day, plants, places, photos, entries }, new {
                rooms = view.Rooms.Select(r => new { id = r.RoomId, name = r.RoomName, r.CheckedCount, r.IsDone,
                    rows = r.Plants.Select(p => new { id = p.Plant.Id, name = p.Plant.DisplayName, spot = p.SpotName, entry = p.CurrentAnswer?.Id }) }),
                counts = new[] { s.TotalPlants, s.HereCount, s.NotFoundCount, s.LabelLostCount, s.UncheckedCount },
                notFound = Rows(s.NotFound), labelLost = Rows(s.LabelLost), noPhoto = Rows(s.NoPhoto) });
        }
    }
}
