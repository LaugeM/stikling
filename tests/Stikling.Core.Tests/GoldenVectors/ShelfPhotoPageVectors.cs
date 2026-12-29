using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Shelves;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Shelf_photo_pages_follow_the_service_after_merges_and_restores()
    {
        var before = CultureInfo.CurrentCulture;
        var ui = CultureInfo.CurrentUICulture;
        var cases = new List<Case>();
        try
        {
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var restored in new[] { false, true })
                    cases.Add(await ShelfPhotoPageExample.Build(language, restored));
            }
        }
        finally { CultureInfo.CurrentCulture = before; CultureInfo.CurrentUICulture = ui; }
        Check("shelf-photo-pages.json", "Read the shelf photo groups, visible marks and ranked picks in English and Danish.", cases);
    }

    [Fact]
    public void Shelf_photo_subject_media_are_read_by_the_web_serializer()
    {
        var cases = new List<Case>();
        foreach (var kind in new[] { "plants", "propagations" })
        {
            // The real reader decides which strings (including Unicode spacing and combinations) are legal.
            object?[] media = ["0", "٠", "０", "2٠", "Soil", 0, "2147483647", -23, "-2147483648", "2147483648", null,
                "OrchidBark, Other", "\u0085Soil\u0085", "\u0085+1\u0085", "\u001c99\u001c",
                "Soil, OrchidBark", " +21 ", "\u001cSoil\u001c", "0\u0000",
                "soil", "ORCHIDBARK, othER", "\u0085Other\u0085,\u0085OrchidBark\u0085", "Other,", "Soil, ", ", Soil",
                "Soil,,Other", "", "+", " ", "+00000000001", "-00000", "1, Soil", "Soil, 1", "99, 2", "\u00a0Other\u00a0",
                "\u001fOrchidBark\u001f", "Soıl", "Soİl", "ſoil", "Soil\u0000", "Leca, Leca", "Soil,\tWater", true, 1.5,
                "-2147483649", "1e2", "1.0", "00042", "\u200bSoil\u200b", "\u2000+99\u205f", "soil \t,  pon", "\u001c+1",
                "Other, OrchidBark, Leca", "＋1", "-٠", "0.5", "+2147483647", "2147483648, Soil"];
            foreach (var value in media)
            {
                var row = Json(new { id = Id(2), nickname = "Example", medium = value });
                var accepted = true;
                try
                {
                    if (kind == "plants") _ = Read<Plant>(row);
                    else _ = Read<Propagation>(row);
                }
                catch (JsonException) { accepted = false; }
                cases.Add(new Case($"{kind}/{cases.Count + 1}", new { kind, row }, accepted));
            }
        }
        Check("shelf-photo-subject-media.json", "Read the cultivation medium of a live shelf subject before offering or marking it.", cases);
    }

    private static class ShelfPhotoPageExample
    {
        public static async Task<Case> Build(string language, bool restored)
        {
            var places = Rows(new { id = Id(2), name = "Lounge" }, new { id = Id(3), name = "East", roomId = Id(2) },
                new { id = Id(4), name = "Old name", mergedIntoId = Id(3), deletedAt = Now }, new { id = Id(5), name = "Garden" },
                new { id = Id(6), name = "Old room", leftOn = Today });
            var plants = Rows(new { id = Id(30), nickname = " Fern ", placeId = Id(2) },
                new { id = Id(31), nickname = "Aal", genus = "Hoya", species = "carnosa", collectionNumber = "A-12", placeId = Id(4) },
                new { id = Id(32), nickname = "Oak", placeId = Id(5) },
                new { id = Id(33), nickname = "Sold", status = "sold" },
                new { id = Id(34), nickname = "Lost", deletedAt = restored ? (DateTimeOffset?)null : Now },
                new { id = Id(35), nickname = "Away", livesElsewhere = true },
                new { id = Id(36), nickname = "Shared pot", pottedWithPlantId = Id(31) },
                new { id = Id(39), nickname = "Ål", placeId = Id(3) });
            var propagations = Rows(new { id = Id(40), genus = "hoya", species = "carnosa", type = "Seed", nameNote = "east", placeId = Id(2) },
                new { id = Id(41), nickname = "Old batch", stage = "Done" }, new { id = Id(42), nickname = "Small", placeId = Id(3) });
            object Photo(int id, int place, int hours, string type = "Place") =>
                new { id = Id(id), subjectType = type, subjectId = Id(place), takenAt = Now.AddHours(hours), width = 300, height = 400 };
            var photos = Rows(Photo(50, 4, 0), Photo(51, 3, -1), Photo(52, 4, -2), Photo(53, 2, 0), Photo(54, 7, 0),
                Photo(55, 8, 0), Photo(56, 31, 0, "Plant"), new { id = Id(57), deletedAt = Now });
            object Mark(int id, int photo, int subject, string type = "Plant", int ticks = 0, bool deleted = false) =>
                new { id = Id(id), photoId = Id(photo), subjectType = type, subjectId = Id(subject), x = "0.375", y = ".625",
                    createdAt = Now.AddTicks(ticks), deletedAt = deleted ? (DateTimeOffset?)Now : null };
            var marks = Rows(Mark(72, 50, 30, ticks: 2), Mark(70, 50, 30), Mark(71, 50, 33),
                Mark(73, 50, 34), Mark(74, 50, 41, "Propagation"), Mark(75, 50, 30, "Propagation"),
                Mark(76, 50, 31, deleted: true), Mark(77, 51, 32), Mark(78, 52, 40, "Propagation"),
                Mark(79, 56, 31), Mark(80, 999, 31));
            var pl = new FakePlaceRepository(); var pr = new FakePlantRepository();
            var ca = new FakePropagationRepository(); var ph = new FakePhotoRepository(); var md = new FakePhotoMarkRepository();
            foreach (var r in places.Select(Read<Place>)) pl.Places[r.Id] = r;
            foreach (var r in plants.Select(Read<Plant>)) pr.Plants[r.Id] = r;
            foreach (var r in propagations.Select(Read<Propagation>)) ca.Propagations[r.Id] = r;
            foreach (var r in photos.Select(Read<Photo>)) ph.Photos[r.Id] = r;
            foreach (var r in marks.Select(Read<PhotoMark>)) md.Marks[r.Id] = r;
            var service = new ShelfService(md, ph, pr, ca, pl);
            var groups = await service.GetGroupsAsync();
            var details = new List<object>();
            string[] queries = ["", "hoya  east", "A-12", "å", "aal", "a", "missing"];
            foreach (var id in new[] { 50, 53, 54, 56, 57, 999 })
            {
                var view = await service.GetPhotoAsync(Id(id));
                if (view is null) { details.Add(new { id = Id(id), gone = true }); continue; }
                var picks = new List<object>();
                foreach (var q in queries)
                {
                    var items = await service.PickListAsync(view, q);
                    picks.Add(new { q, items = items.Select(i => new { id = i.Subject.Id, kind = i.SubjectType.ToString(), i.Name }) });
                }
                details.Add(new { id = Id(id), place = view.Place?.Id, name = view.PlaceName,
                    marks = view.Marks.Select(m => new { id = m.Mark.Id, subject = m.Subject.Id, m.Name, m.Faded, m.Mark.X, m.Mark.Y }), picks });
            }
            return new Case($"{language} after restore: {restored}", new { language, plants, places, photos, photoMarks = marks, propagations },
                new { groups = groups.Select(g => new { place = g.Place?.Id, g.Name, tiles = g.Tiles.Select(t => new { id = t.Photo.Id, count = t.Marks }) }), details });
        }
    }
}
